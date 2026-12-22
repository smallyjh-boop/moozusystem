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

import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import org.springframework.beans.factory.annotation.Value;

import java.time.*;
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
    private MoozuPayOrderService moozuPayOrderService;
    @Resource
    private MoozuPayChannelRegistry moozuPayChannelRegistry;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private BillService billService;
    @Resource
    private StoredValueService storedValueService;
    /** 通道 / 平台对账单的自然日时区（E4） */
    @Value("${moozu.pay.statement-timezone:Asia/Shanghai}")
    private String statementTimezone;

    // ==================== 接入交易每日对账 ====================

    @Override
    public void check(LocalDate businessDate, List<String> mismatches) {
        for (MoozuPayOrderDO o : moozuPayOrderMapper.selectListByBusinessDate(businessDate)) {
            if (!"SUCCESS".equals(o.getStatus())) {
                continue;
            }
            if (!MoozuPayOrderService.BIZ_BILL.equals(o.getBizType()) && "APPLIED".equals(o.getApplyStatus())) {
                String diff = moozuPayOrderService.reconcileBiz(o); // 业务收款（预订定金）没有账单收款行，由业务方核对
                if (diff != null) {
                    mismatches.add("支付单 " + o.getOrderNo() + " " + diff);
                }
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

    /**
     * @param statementDates   拉取的通道 / 平台对账单自然日（通道账单按自然日出，本地按营业日；跨零点时为相邻两天，E4）
     * @param crossDayExcluded 通道账单里属于相邻营业日（跨零点）而不计入本营业日的行数
     */
    public record StatementReport(String channel, LocalDate businessDate, String subMchId, int platformLines,
                                  long platformAmount, int localLines, long localAmount, List<Diff> diffs,
                                  List<LocalDate> statementDates, int crossDayExcluded) {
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

    /**
     * 营业日 = 自然日区间（E4）：门店营业日 [营业日 切换时间, 次日 切换时间)（门店时区）换算到通道账单时区
     * （moozu.pay.statement-timezone，默认 Asia/Shanghai，微信 / 支付宝 / 美团 / 抖音账单都按北京时间自然日）覆盖的自然日，
     * 通常是营业日当天和次日两天。
     */
    List<LocalDate> statementDates(LocalDate businessDate) {
        StoreDO store = moozuPayStoreContext.store();
        ZoneId storeZone = store == null || store.getTimezone() == null || store.getTimezone().isBlank()
                ? ZoneOffset.UTC : ZoneId.of(store.getTimezone());
        LocalTime cutover = store == null || store.getBusinessDayCutover() == null ? LocalTime.MIDNIGHT : store.getBusinessDayCutover();
        return statementDates(businessDate, storeZone, cutover, ZoneId.of(statementTimezone));
    }

    static List<LocalDate> statementDates(LocalDate businessDate, ZoneId storeZone, LocalTime cutover, ZoneId statementZone) {
        ZonedDateTime start = businessDate.atTime(cutover).atZone(storeZone);
        ZonedDateTime end = businessDate.plusDays(1).atTime(cutover).atZone(storeZone);
        LocalDate from = start.withZoneSameInstant(statementZone).toLocalDate();
        LocalDate to = end.minusNanos(1).withZoneSameInstant(statementZone).toLocalDate();
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            dates.add(d);
        }
        return dates;
    }

    private StatementReport payDiff(String channel, LocalDate date) {
        MerchantCredential m = moozuPayMerchantService.resolve(channel, moozuPayStoreContext.storeId());
        // 本地：本营业日、本通道、本子商户已支付的单；退款 = 这些单的成功退款 + 无法入账的自动退款。
        // 品牌默认子商户可能被多家门店共用：通道账单按子商户出，所以本地也要取本品牌所有门店的单据（按子商户过滤）
        Map<String, Long> localPay = new TreeMap<>();
        Map<String, Long> localRefund = new TreeMap<>();
        Map<String, LocalDate> orderDates = new HashMap<>();
        ZoneId statementZone = ZoneId.of(statementTimezone);
        Set<LocalDate> dates = new TreeSet<>(statementDates(date));
        List<MoozuPayOrderDO> brandOrders = StoreUtils.executeIgnore(() -> moozuPayOrderMapper.selectListByBusinessDate(date));
        for (MoozuPayOrderDO o : brandOrders) {
            orderDates.put(o.getOrderNo(), o.getBusinessDate());
            if (!o.getChannel().equals(channel) || !o.getSubMchId().equals(m.subMchId()) || !"SUCCESS".equals(o.getStatus())) {
                continue;
            }
            localPay.put(o.getOrderNo(), o.getAmount());
            if (o.getAutoRefundNo() != null) {
                // 业务收款（预订定金）退款处理中的还没到通道账单；退款可能在之后几天，把退款当天的账单也拉进来
                if (!"PROCESSING".equals(o.getRefundStatus())) {
                    localRefund.put(o.getAutoRefundNo(), o.getAmount());
                }
                if (o.getRefundedAtUtc() != null && dates.size() < 40) {
                    dates.add(o.getRefundedAtUtc().atZone(ZoneOffset.UTC).withZoneSameInstant(statementZone).toLocalDate());
                }
            }
            if (o.getBillPaymentId() != null) {
                for (MoozuPayRefundDO r : StoreUtils.executeIgnore(() -> moozuPayRefundMapper.selectListByPaymentId(o.getBillPaymentId()))) {
                    if ("SUCCESS".equals(r.getStatus())) {
                        localRefund.put(r.getRefundNo(), r.getAmount());
                        if (r.getRefundedAtUtc() != null && dates.size() < 40) {
                            // 退款可能在之后几天才发生：把退款当天的通道账单也拉进来，避免误报"本地有通道无"
                            dates.add(r.getRefundedAtUtc().atZone(ZoneOffset.UTC).withZoneSameInstant(statementZone).toLocalDate());
                        }
                    }
                }
            }
        }
        // 拉取覆盖本营业日的相邻自然日账单并合并（同一单号 / 退款号只算一次）
        Map<String, StatementLine> payLines = new LinkedHashMap<>();
        Map<String, StatementLine> refundLines = new LinkedHashMap<>();
        for (LocalDate d : dates) {
            for (StatementLine l : moozuPayChannelRegistry.payClient(channel).statement(m, d)) {
                if ("PAY".equals(l.type())) {
                    payLines.putIfAbsent(l.refNo(), l);
                } else if ("REFUND".equals(l.type())) {
                    refundLines.putIfAbsent(l.subNo(), l);
                }
            }
        }
        // 归属：订单号是本地其他营业日的单（跨零点）→ 属于相邻营业日，不计入本日；本地查不到的仍列为"通道有本地无"
        int excluded = 0;
        Map<String, Long> platPay = new TreeMap<>();
        Map<String, Long> platRefund = new TreeMap<>();
        Map<String, String> subNos = new HashMap<>();
        for (StatementLine l : payLines.values()) {
            if (otherBusinessDate(orderDates, l.refNo(), date)) {
                excluded++;
                continue;
            }
            platPay.put(l.refNo(), l.amount());
            subNos.put(l.refNo(), l.subNo());
        }
        for (StatementLine l : refundLines.values()) {
            if (otherBusinessDate(orderDates, l.refNo(), date)) {
                excluded++;
                continue;
            }
            platRefund.put(l.subNo(), l.amount());
        }
        List<Diff> diffs = new ArrayList<>();
        compare(diffs, "PAY", platPay, localPay, subNos);
        compare(diffs, "REFUND", platRefund, localRefund, Map.of());
        return new StatementReport(channel, date, m.subMchId(), platPay.size() + platRefund.size(),
                platPay.values().stream().mapToLong(Long::longValue).sum() - platRefund.values().stream().mapToLong(Long::longValue).sum(),
                localPay.size() + localRefund.size(),
                localPay.values().stream().mapToLong(Long::longValue).sum() - localRefund.values().stream().mapToLong(Long::longValue).sum(),
                diffs, List.copyOf(dates), excluded);
    }

    /** 商户订单号属于本地另一个营业日的支付单（本品牌任一门店）；查不到返回 false */
    private boolean otherBusinessDate(Map<String, LocalDate> orderDates, String orderNo, LocalDate date) {
        if (!orderDates.containsKey(orderNo)) {
            MoozuPayOrderDO o = StoreUtils.executeIgnore(() -> moozuPayOrderMapper.selectByOrderNo(orderNo));
            orderDates.put(orderNo, o == null ? null : o.getBusinessDate());
        }
        LocalDate d = orderDates.get(orderNo);
        return d != null && !d.equals(date);
    }

    private StatementReport grouponDiff(String platform, LocalDate date) {
        MerchantCredential m = moozuPayMerchantService.resolve(platform, moozuPayStoreContext.storeId());
        List<LocalDate> dates = statementDates(date);
        // 平台有效核销 = 核销 − 撤销（按核销流水号）；本地有效 = 已核销已入账的。平台账单按自然日：拉相邻两天合并（E4）
        Map<String, Long> platVerify = new TreeMap<>();
        Map<String, String> codeByVerify = new HashMap<>();
        Set<String> platCancelled = new HashSet<>();
        Set<String> seen = new HashSet<>();
        for (LocalDate d : dates) {
            for (StatementLine l : moozuPayChannelRegistry.grouponClient(platform).statement(m, d)) {
                if (!seen.add(l.type() + "|" + l.subNo())) {
                    continue;
                }
                if ("VERIFY".equals(l.type())) {
                    platVerify.put(l.subNo(), l.amount());
                    codeByVerify.put(l.subNo(), l.refNo());
                } else if ("CANCEL".equals(l.type())) {
                    platCancelled.add(l.subNo());
                }
            }
        }
        platCancelled.forEach(platVerify::remove);
        Map<String, Long> local = new TreeMap<>();
        Map<String, LocalDate> verifyDates = new HashMap<>();
        // 同支付通道：共用的品牌默认子商户要比对本品牌所有门店的核销
        for (MoozuPayGrouponDO g : StoreUtils.executeIgnore(() -> moozuPayGrouponMapper.selectListByBusinessDateAndPlatform(date, platform))) {
            if (g.getPlatformVerifyId() != null) {
                verifyDates.put(g.getPlatformVerifyId(), g.getBusinessDate());
            }
            if ("REDEEMED".equals(g.getStatus()) && g.getSubMchId().equals(m.subMchId())) {
                local.put(g.getPlatformVerifyId(), g.getAmount());
                codeByVerify.putIfAbsent(g.getPlatformVerifyId(), g.getCouponCode());
            }
        }
        // 跨零点：核销流水属于本地另一营业日的，不计入本日
        int excluded = 0;
        for (String verifyId : new ArrayList<>(platVerify.keySet())) {
            if (!verifyDates.containsKey(verifyId)) {
                MoozuPayGrouponDO g = StoreUtils.executeIgnore(() -> moozuPayGrouponMapper.selectByPlatformVerifyId(platform, verifyId));
                verifyDates.put(verifyId, g == null ? null : g.getBusinessDate());
            }
            LocalDate d = verifyDates.get(verifyId);
            if (d != null && !d.equals(date)) {
                platVerify.remove(verifyId);
                excluded++;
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
        return new StatementReport(platform, date, m.subMchId(), platVerify.size(),
                platVerify.values().stream().mapToLong(Long::longValue).sum(), local.size(),
                local.values().stream().mapToLong(Long::longValue).sum(), diffs, dates, excluded);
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
