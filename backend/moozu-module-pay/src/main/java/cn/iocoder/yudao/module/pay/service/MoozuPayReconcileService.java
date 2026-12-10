package cn.iocoder.yudao.module.pay.service;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;

import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.MerchantCredential;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.StatementLine;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import cn.iocoder.yudao.module.pay.dal.mysql.*;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvLedgerDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.reconcile.ReconcileCheck;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.MERCHANT_CHANNEL_INVALID;

/**
 * 收银对账：
 * <ol>
 *     <li>接入交易每日对账（{@link ReconcileCheck}）：支付单已支付必须已入账且金额、方式一致；团购已核销必须已入账；
 *     退款累计 = 可退余额行记录且不超过原收款；储值退款有对应的 REFUND 流水；结账中退款有对应的负数收款行</li>
 *     <li>通道 / 平台对账单差异报表：通道有本地无（掉单未补）、本地有通道无、金额不符；退款、撤销核销同样比对</li>
 * </ol>
 */
@Service
public class MoozuPayReconcileService implements ReconcileCheck {

    @Resource
    private MoozuPayOrderMapper moozuPayOrderMapper;
    @Resource
    private MoozuPayGrouponMapper moozuPayGrouponMapper;
    @Resource
    private MoozuPayRefundMapper moozuPayRefundMapper;
    @Resource
    private MoozuPayRefundableMapper moozuPayRefundableMapper;
    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;
    @Resource
    private MoozuPayChannelRegistry moozuPayChannelRegistry;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private BillService billService;
    @Resource
    private StoredValueService storedValueService;

    // ==================== 接入交易每日对账 ====================

    @Override
    public void check(LocalDate businessDate, List<String> mismatches) {
        for (MoozuPayOrderDO o : moozuPayOrderMapper.selectListByBusinessDate(businessDate)) {
            if (!"SUCCESS".equals(o.getStatus())) {
                continue;
            }
            switch (o.getApplyStatus()) {
                case "PENDING" -> mismatches.add("支付单 " + o.getOrderNo() + " 通道已收款未入账（待补单）");
                case "APPLIED" -> checkPayment(mismatches, "支付单 " + o.getOrderNo(), o.getBillPaymentId(), o.getChannel(),
                        o.getAmount());
                case "REJECTED" -> {
                    if (o.getAutoRefundNo() == null) {
                        mismatches.add("支付单 " + o.getOrderNo() + " 无法入账且没有自动退款");
                    }
                }
                default -> mismatches.add("支付单 " + o.getOrderNo() + " 入账状态异常：" + o.getApplyStatus());
            }
        }
        for (MoozuPayGrouponDO g : moozuPayGrouponMapper.selectListByBusinessDate(businessDate)) {
            if ("REDEEMING".equals(g.getStatus())) {
                mismatches.add("团购券 " + g.getCouponCode() + " 核销未完成（待补单）");
            } else if ("REDEEMED".equals(g.getStatus()) || "REVOKED".equals(g.getStatus())) {
                checkPayment(mismatches, "团购券 " + g.getCouponCode(), g.getBillPaymentId(),
                        MoozuPayMethods.grouponMethod(g.getPlatform()), g.getAmount());
            }
        }
        Set<Long> payments = new LinkedHashSet<>();
        for (MoozuPayRefundDO r : moozuPayRefundMapper.selectListByBusinessDate(businessDate)) {
            payments.add(r.getPaymentId());
            if ("PROCESSING".equals(r.getStatus())) {
                mismatches.add("退款 " + r.getRefundNo() + " 仍在处理中");
            }
            if (!"SUCCESS".equals(r.getStatus())) {
                continue;
            }
            if (MoozuPayMethods.STORED_VALUE.equals(r.getMethod())) {
                SvLedgerDO l = storedValueService.getLedgerByIdempotencyKey("refund:" + r.getRefundNo());
                if (l == null || l.getPrincipalDelta() != r.getPrincipalAmount().longValue()
                        || l.getBonusDelta() != r.getBonusAmount().longValue()) {
                    mismatches.add("储值退款 " + r.getRefundNo() + " 与储值流水不符");
                }
            }
            if ("REVERSAL".equals(r.getRefundMode())) {
                BillPaymentDO rev = r.getReversalPaymentId() == null ? null : billService.getPayment(r.getReversalPaymentId());
                if (rev == null || rev.getAmount() != -r.getAmount()) {
                    mismatches.add("退款 " + r.getRefundNo() + " 缺少对应的撤销收款行");
                }
            }
        }
        for (Long paymentId : payments) {
            MoozuPayRefundableDO ra = moozuPayRefundableMapper.selectByPaymentId(paymentId);
            long sum = moozuPayRefundMapper.selectListByPaymentId(paymentId).stream()
                    .filter(r -> !"FAILED".equals(r.getStatus())).mapToLong(MoozuPayRefundDO::getAmount).sum();
            if (ra == null || ra.getRefundedAmount() != sum || sum > ra.getPaidAmount()) {
                mismatches.add(String.format("收款 %d 退款累计 %d 与可退余额记录 %s 不符", paymentId, sum,
                        ra == null ? "无" : ra.getRefundedAmount() + "/" + ra.getPaidAmount()));
            }
        }
    }

    private void checkPayment(List<String> mismatches, String label, Long paymentId, String method, long amount) {
        BillPaymentDO p = paymentId == null ? null : billService.getPayment(paymentId);
        if (p == null || !method.equals(p.getMethod()) || p.getAmount() != amount) {
            mismatches.add(label + " 与账单收款记录不符");
        }
    }

    // ==================== 通道 / 平台对账单 ====================

    /**
     * @param type PLATFORM_ONLY 通道 / 平台有、本地没有 / LOCAL_ONLY 本地有、通道没有 / AMOUNT_MISMATCH 金额不符
     */
    public record Diff(String type, String kind, String refNo, String subNo, Long platformAmount, Long localAmount) {
    }

    public record StatementReport(String channel, LocalDate businessDate, String subMchId, int platformLines,
                                  long platformAmount, int localLines, long localAmount, List<Diff> diffs) {
        public boolean isBalanced() {
            return diffs.isEmpty();
        }
    }

    public StatementReport statementDiff(String channel, LocalDate date) {
        if (MoozuPayMethods.PAY_CHANNELS.contains(channel)) {
            return payDiff(channel, date);
        }
        if (MoozuPayMethods.GROUPON_PLATFORMS.contains(channel)) {
            return grouponDiff(channel, date);
        }
        throw exception(MERCHANT_CHANNEL_INVALID, channel);
    }

    private StatementReport payDiff(String channel, LocalDate date) {
        MerchantCredential m = moozuPayMerchantService.resolve(channel, moozuPayStoreContext.storeId());
        List<StatementLine> lines = moozuPayChannelRegistry.payClient(channel).statement(m, date);
        // 本地：本营业日、本通道、本子商户已支付的单；退款 = 这些单的成功退款 + 无法入账的自动退款。
        // 品牌默认子商户可能被多家门店共用：通道账单按子商户出，所以本地也要取本品牌所有门店的单据（按子商户过滤）
        Map<String, Long> localPay = new TreeMap<>();
        Map<String, Long> localRefund = new TreeMap<>();
        List<MoozuPayOrderDO> brandOrders = StoreUtils.executeIgnore(() -> moozuPayOrderMapper.selectListByBusinessDate(date));
        for (MoozuPayOrderDO o : brandOrders) {
            if (!o.getChannel().equals(channel) || !o.getSubMchId().equals(m.subMchId()) || !"SUCCESS".equals(o.getStatus())) {
                continue;
            }
            localPay.put(o.getOrderNo(), o.getAmount());
            if (o.getAutoRefundNo() != null) {
                localRefund.put(o.getAutoRefundNo(), o.getAmount());
            }
            if (o.getBillPaymentId() != null) {
                for (MoozuPayRefundDO r : StoreUtils.executeIgnore(() -> moozuPayRefundMapper.selectListByPaymentId(o.getBillPaymentId()))) {
                    if ("SUCCESS".equals(r.getStatus())) {
                        localRefund.put(r.getRefundNo(), r.getAmount());
                    }
                }
            }
        }
        Map<String, Long> platPay = new TreeMap<>();
        Map<String, Long> platRefund = new TreeMap<>();
        Map<String, String> subNos = new HashMap<>();
        for (StatementLine l : lines) {
            if ("PAY".equals(l.type())) {
                platPay.put(l.refNo(), l.amount());
                subNos.put(l.refNo(), l.subNo());
            } else if ("REFUND".equals(l.type())) {
                platRefund.put(l.subNo(), l.amount());
            }
        }
        List<Diff> diffs = new ArrayList<>();
        compare(diffs, "PAY", platPay, localPay, subNos);
        compare(diffs, "REFUND", platRefund, localRefund, Map.of());
        return new StatementReport(channel, date, m.subMchId(), lines.size(),
                platPay.values().stream().mapToLong(Long::longValue).sum() - platRefund.values().stream().mapToLong(Long::longValue).sum(),
                localPay.size() + localRefund.size(),
                localPay.values().stream().mapToLong(Long::longValue).sum() - localRefund.values().stream().mapToLong(Long::longValue).sum(),
                diffs);
    }

    private StatementReport grouponDiff(String platform, LocalDate date) {
        MerchantCredential m = moozuPayMerchantService.resolve(platform, moozuPayStoreContext.storeId());
        List<StatementLine> lines = moozuPayChannelRegistry.grouponClient(platform).statement(m, date);
        // 平台有效核销 = 核销 − 撤销（按核销流水号）；本地有效 = 已核销已入账的
        Map<String, Long> platVerify = new TreeMap<>();
        Map<String, String> codeByVerify = new HashMap<>();
        Set<String> platCancelled = new HashSet<>();
        for (StatementLine l : lines) {
            if ("VERIFY".equals(l.type())) {
                platVerify.put(l.subNo(), l.amount());
                codeByVerify.put(l.subNo(), l.refNo());
            } else if ("CANCEL".equals(l.type())) {
                platCancelled.add(l.subNo());
            }
        }
        platCancelled.forEach(platVerify::remove);
        Map<String, Long> local = new TreeMap<>();
        // 同支付通道：共用的品牌默认子商户要比对本品牌所有门店的核销
        for (MoozuPayGrouponDO g : StoreUtils.executeIgnore(() -> moozuPayGrouponMapper.selectListByBusinessDateAndPlatform(date, platform))) {
            if ("REDEEMED".equals(g.getStatus()) && g.getSubMchId().equals(m.subMchId())) {
                local.put(g.getPlatformVerifyId(), g.getAmount());
                codeByVerify.putIfAbsent(g.getPlatformVerifyId(), g.getCouponCode());
            }
        }
        List<Diff> diffs = new ArrayList<>();
        Set<String> keys = new TreeSet<>(platVerify.keySet());
        keys.addAll(local.keySet());
        for (String verifyId : keys) {
            Long p = platVerify.get(verifyId);
            Long l = local.get(verifyId);
            String type = p == null ? "LOCAL_ONLY" : l == null ? "PLATFORM_ONLY" : p.equals(l) ? null : "AMOUNT_MISMATCH";
            if (type != null) {
                diffs.add(new Diff(type, "VERIFY", codeByVerify.get(verifyId), verifyId, p, l));
            }
        }
        return new StatementReport(platform, date, m.subMchId(), lines.size(),
                platVerify.values().stream().mapToLong(Long::longValue).sum(), local.size(),
                local.values().stream().mapToLong(Long::longValue).sum(), diffs);
    }

    private static void compare(List<Diff> diffs, String kind, Map<String, Long> plat, Map<String, Long> local,
                                Map<String, String> subNos) {
        Set<String> keys = new TreeSet<>(plat.keySet());
        keys.addAll(local.keySet());
        for (String k : keys) {
            Long p = plat.get(k);
            Long l = local.get(k);
            String type = p == null ? "LOCAL_ONLY" : l == null ? "PLATFORM_ONLY" : p.equals(l) ? null : "AMOUNT_MISMATCH";
            if (type != null) {
                diffs.add(new Diff(type, kind, k, subNos.get(k), p, l));
            }
        }
    }

}
