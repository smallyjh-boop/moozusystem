package cn.iocoder.yudao.module.pay.service;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import cn.iocoder.yudao.module.pay.dal.mysql.*;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvLedgerDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import cn.iocoder.yudao.module.trade.enums.TradeErrorCodes;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;

/**
 * 退款（原路退回，只追加）：
 * <ul>
 *     <li>可退额度：每笔收款一行 moozu_pay_refundable，退款先条件累加 refunded_amount ≤ paid_amount，并发超退只会失败；
 *     通道退款失败时释放额度</li>
 *     <li>结账中的账单（REVERSAL）：账单已收减回 + 追加负数收款行（BillService.reversePayment），顾客可改用别的方式付；
 *     已结账的账单（POST_SETTLE）：账单不动，退款单本身就是冲销记录</li>
 *     <li>现金：直接记退款（交班应有现金减少）；储值：按原消费流水的本金 / 赠送金比例退回账本（流水 REFUND，同一事务）；
 *     微信 / 支付宝：先回退分账，再调通道退款（处理中的由补单查询收尾）；团购：只能整张撤销，调平台撤销核销</li>
 * </ul>
 */
@Slf4j
@Service
public class MoozuPayRefundService {

    public static final String MODE_REVERSAL = "REVERSAL";
    public static final String MODE_POST_SETTLE = "POST_SETTLE";

    @Resource
    private MoozuPayRefundMapper moozuPayRefundMapper;
    @Resource
    private MoozuPayRefundableMapper moozuPayRefundableMapper;
    @Resource
    private MoozuPayOrderMapper moozuPayOrderMapper;
    @Resource
    private MoozuPayGrouponMapper moozuPayGrouponMapper;
    @Resource
    private MoozuPayOrderService moozuPayOrderService;
    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;
    @Resource
    private MoozuPayChannelRegistry moozuPayChannelRegistry;
    @Resource
    private MoozuPayAuditService moozuPayAuditService;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private BillService billService;
    @Resource
    private StoredValueService storedValueService;
    @Resource
    private TransactionTemplate transactionTemplate;

    /**
     * 退一笔收款（部分或全额）。amount 为空 = 退该笔剩余可退的全部。
     */
    public MoozuPayRefundDO refundPayment(Long billId, Long paymentId, Long amount, String reason, String idempotencyKey) {
        if (StrUtil.isBlank(reason)) {
            throw exception(REFUND_REASON_REQUIRED);
        }
        MoozuPayRefundDO existing = moozuPayRefundMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return sameRequest(existing, billId, paymentId, amount);
        }
        BillDO bill = billService.getBill(billId);
        if (bill == null || (!"SETTLING".equals(bill.getStatus()) && !"PAID".equals(bill.getStatus()))) {
            throw exception(REFUND_BILL_STATUS);
        }
        BillPaymentDO payment = billService.getPayment(paymentId);
        if (payment == null || !payment.getBillId().equals(billId) || payment.getAmount() <= 0
                || !"SUCCESS".equals(payment.getStatus())) {
            throw exception(REFUND_PAYMENT_INVALID);
        }
        String method = payment.getMethod();
        boolean groupon = MoozuPayMethods.grouponPlatform(method) != null;
        if (!MoozuPayMethods.CASH.equals(method) && !MoozuPayMethods.STORED_VALUE.equals(method)
                && !MoozuPayMethods.PAY_CHANNELS.contains(method) && !groupon) {
            throw exception(REFUND_METHOD_UNSUPPORTED, method);
        }
        MoozuPayRefundableDO refundable = ensureRefundable(payment);
        long left = refundable.getPaidAmount() - refundable.getRefundedAmount();
        long amt = amount == null ? left : amount;
        if (left <= 0 || amt <= 0) {
            throw exception(REFUND_NOTHING);
        }
        if (amt > left) {
            throw exception(REFUND_EXCEEDS, left);
        }
        if (groupon && amt != payment.getAmount()) {
            throw exception(REFUND_GROUPON_PARTIAL);
        }
        String mode = "SETTLING".equals(bill.getStatus()) ? MODE_REVERSAL : MODE_POST_SETTLE;
        MoozuPayRefundDO refund = new MoozuPayRefundDO();
        refund.setRefundNo("RF" + IdUtil.getSnowflakeNextIdStr());
        refund.setBillId(billId);
        refund.setPaymentId(paymentId);
        refund.setMethod(method);
        refund.setAmount(amt);
        refund.setPrincipalAmount(0L);
        refund.setBonusAmount(0L);
        refund.setRefundMode(mode);
        refund.setStatus("PROCESSING");
        refund.setReason(StrUtil.maxLength(reason, 250));
        refund.setBusinessDate(moozuPayStoreContext.businessDate());
        refund.setOperatorUserId(moozuPayStoreContext.operatorId());
        refund.setIdempotencyKey(idempotencyKey);
        refund.setCreatedAtUtc(moozuPayStoreContext.nowUtc());
        boolean local = MoozuPayMethods.CASH.equals(method) || MoozuPayMethods.STORED_VALUE.equals(method);
        try {
            transactionTemplate.executeWithoutResult(s -> {
                if (moozuPayRefundableMapper.addRefunded(paymentId, amt) != 1) {
                    MoozuPayRefundableDO now = moozuPayRefundableMapper.selectByPaymentId(paymentId);
                    throw exception(REFUND_EXCEEDS, now.getPaidAmount() - now.getRefundedAmount());
                }
                if (local) {
                    // 现金 / 储值：本地即完成
                    if (MoozuPayMethods.STORED_VALUE.equals(method)) {
                        long[] split = svSplit(payment, amt);
                        refund.setPrincipalAmount(split[0]);
                        refund.setBonusAmount(split[1]);
                    }
                    moozuPayRefundMapper.insert(refund);
                    if (MoozuPayMethods.STORED_VALUE.equals(method)) {
                        storedValueService.refundInTransaction(payment.getSvAccountId(), refund.getPrincipalAmount(),
                                refund.getBonusAmount(), "refund:" + refund.getRefundNo(), "REFUND", refund.getId());
                    }
                    completeInTx(refund, null);
                } else {
                    moozuPayRefundMapper.insert(refund);
                }
                moozuPayAuditService.record(groupon ? MoozuPayAuditService.GROUPON_REVOKE : MoozuPayAuditService.REFUND,
                        "REFUND", refund.getId(), amt, reason,
                        Map.of("paymentId", paymentId, "method", method, "paid", refundable.getPaidAmount(),
                                "refundedBefore", refundable.getRefundedAmount()),
                        Map.of("refundNo", refund.getRefundNo(), "mode", mode, "amount", amt),
                        moozuPayStoreContext.operatorId());
            });
        } catch (DuplicateKeyException e) {
            MoozuPayRefundDO winner = moozuPayRefundMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return sameRequest(winner, billId, paymentId, amount);
            }
            throw e;
        }
        if (!local) {
            callChannel(refund, payment);
        }
        return moozuPayRefundMapper.selectById(refund.getId());
    }

    /**
     * 整单退款：amount 为空 = 全额（所有收款剩余可退部分）；否则按收款从新到旧分摊。每笔收款一条退款记录，
     * 幂等键 = 请求幂等键 + ":" + 收款编号。
     */
    public List<MoozuPayRefundDO> refundBill(Long billId, Long amount, String reason, String idempotencyKey) {
        if (StrUtil.isBlank(reason)) {
            throw exception(REFUND_REASON_REQUIRED);
        }
        List<BillPaymentDO> payments = new ArrayList<>(billService.getPayments(billId).stream()
                .filter(p -> p.getAmount() > 0 && "SUCCESS".equals(p.getStatus())).toList());
        payments.sort(Comparator.comparing(BillPaymentDO::getPaidAtUtc).thenComparing(BillPaymentDO::getId).reversed());
        long need = amount == null ? Long.MAX_VALUE : amount;
        List<MoozuPayRefundDO> out = new ArrayList<>();
        for (BillPaymentDO p : payments) {
            if (need <= 0) {
                break;
            }
            String key = idempotencyKey + ":" + p.getId();
            MoozuPayRefundDO done = moozuPayRefundMapper.selectByIdempotencyKey(key);
            if (done != null) {
                out.add(done);
                need -= done.getAmount();
                continue;
            }
            MoozuPayRefundableDO r = ensureRefundable(p);
            long left = r.getPaidAmount() - r.getRefundedAmount();
            if (left <= 0) {
                continue;
            }
            boolean groupon = MoozuPayMethods.grouponPlatform(p.getMethod()) != null;
            if (groupon && (left != p.getAmount() || need < left)) {
                continue; // 团购券只能整张撤销：剩余要退的不够一张券就跳过
            }
            long take = Math.min(left, need);
            out.add(refundPayment(billId, p.getId(), take, reason, key));
            need -= take;
        }
        if (out.isEmpty()) {
            throw exception(REFUND_NOTHING);
        }
        return out;
    }

    // ==================== 通道 / 平台 ====================

    private void callChannel(MoozuPayRefundDO refund, BillPaymentDO payment) {
        String platform = MoozuPayMethods.grouponPlatform(refund.getMethod());
        if (platform != null) {
            MoozuPayGrouponDO g = moozuPayGrouponMapper.selectByBillPaymentId(payment.getId());
            try {
                if (g == null) {
                    throw exception(GROUPON_NOT_EXISTS);
                }
                MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(platform, g.getStoreId(), g.getSubMchId());
                moozuPayChannelRegistry.grouponClient(platform).cancel(merchant, g.getCouponCode(), g.getPlatformVerifyId());
            } catch (ServiceException e) {
                fail(refund, e.getMessage());
                throw e;
            }
            complete(refund, g.getPlatformVerifyId());
            moozuPayGrouponMapper.markRevoked(g.getId(), moozuPayStoreContext.nowUtc());
            return;
        }
        MoozuPayOrderDO order = moozuPayOrderMapper.selectOne(MoozuPayOrderDO::getBillPaymentId, payment.getId());
        if (order == null) {
            fail(refund, "找不到原支付单");
            throw exception(REFUND_CHANNEL_FAILED, "找不到原支付单");
        }
        RefundResult r;
        try {
            MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(), order.getStoreId(),
                    order.getSubMchId());
            moozuPayOrderService.returnProfitShares(order, merchant);
            r = moozuPayChannelRegistry.payClient(order.getChannel()).refund(merchant, new RefundRequest(
                    order.getOrderNo(), refund.getRefundNo(), refund.getAmount(), order.getAmount(), refund.getReason(),
                    moozuPayOrderService.refundNotifyUrl(order.getChannel())));
        } catch (RuntimeException e) {
            log.warn("[pay] 通道退款异常，保持处理中待查询 refund={}", refund.getRefundNo(), e);
            return;
        }
        if ("SUCCESS".equals(r.status())) {
            complete(refund, r.channelRefundId());
        } else if ("FAILED".equals(r.status())) {
            fail(refund, r.failReason());
            throw exception(REFUND_CHANNEL_FAILED, r.failReason());
        }
    }

    /**
     * 退款结果通知（真实微信通道，已在订单所属租户、门店上下文）：密文定位订单 → 按下单子商户验签解密 → 处理中的退款单收尾。
     * 重复通知幂等（只处理 PROCESSING）；只认 SUCCESS，其余状态交给补单查询。验签失败抛异常（通道重试）。
     *
     * @return 处理结果（UNKNOWN_ORDER / UNKNOWN_REFUND / COMPLETED / DUPLICATE / IGNORED_状态）
     */
    public String handleRefundNotify(String channel, Map<String, String> headers, String body) {
        var client = moozuPayChannelRegistry.payClient(channel);
        String orderNo = client.peekOrderNo(body, moozuPayMerchantService.credentials(channel));
        MoozuPayOrderDO order = orderNo == null ? null : moozuPayOrderMapper.selectByOrderNo(orderNo);
        if (order == null || !order.getChannel().equals(channel)) {
            return "UNKNOWN_ORDER";
        }
        MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(channel, order.getStoreId(), order.getSubMchId());
        RefundNotifyResult n = client.verifyRefundNotify(merchant, headers, body);
        if (!orderNo.equals(n.orderNo())) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        MoozuPayRefundDO refund = moozuPayRefundMapper.selectByRefundNo(n.refundNo());
        if (refund == null) {
            if ("PROCESSING".equals(order.getRefundStatus()) && n.refundNo().equals(order.getAutoRefundNo())
                    && "SUCCESS".equals(n.status())) {
                moozuPayOrderService.bizRefunded(order); // 业务收款（预订定金）整笔退款
                return "COMPLETED";
            }
            // 自动退款（AR 单号）记在订单上，没有退款单：只记日志，由对账核对
            log.info("[pay] 退款通知 refund={} status={}（无退款单）", n.refundNo(), n.status());
            return "UNKNOWN_REFUND";
        }
        if (!"SUCCESS".equals(n.status())) {
            return "IGNORED_" + n.status();
        }
        if (!"PROCESSING".equals(refund.getStatus())) {
            return "DUPLICATE";
        }
        complete(refund, n.channelRefundId());
        return "COMPLETED";
    }

    /** 处理中的通道退款：查询收尾 */
    public int syncProcessing() {
        int n = 0;
        for (MoozuPayRefundDO refund : moozuPayRefundMapper.selectListByStatus("PROCESSING")) {
            if (!MoozuPayMethods.PAY_CHANNELS.contains(refund.getMethod())) {
                continue;
            }
            try {
                BillPaymentDO payment = billService.getPayment(refund.getPaymentId());
                MoozuPayOrderDO order = moozuPayOrderMapper.selectOne(MoozuPayOrderDO::getBillPaymentId, payment.getId());
                MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(),
                        order.getStoreId(), order.getSubMchId());
                RefundResult r = moozuPayChannelRegistry.payClient(order.getChannel())
                        .queryRefund(merchant, order.getOrderNo(), refund.getRefundNo());
                if ("SUCCESS".equals(r.status())) {
                    complete(refund, r.channelRefundId());
                } else if ("FAILED".equals(r.status())) {
                    // 查询说没有这笔退款：重新发起一次（退款单号幂等）
                    callChannel(refund, payment);
                }
                n++;
            } catch (RuntimeException e) {
                log.warn("[pay] 退款查询失败 refund={}", refund.getRefundNo(), e);
            }
        }
        return n;
    }

    private void complete(MoozuPayRefundDO refund, String channelRefundId) {
        transactionTemplate.executeWithoutResult(s -> completeInTx(refund, channelRefundId));
    }

    /** 标记成功；结账中的账单同时撤销收款（账单已结清则改为已结账退款） */
    private void completeInTx(MoozuPayRefundDO refund, String channelRefundId) {
        String mode = refund.getRefundMode();
        Long reversalId = null;
        if (MODE_REVERSAL.equals(mode)) {
            String operator = refund.getOperatorUserId() == null ? null : String.valueOf(refund.getOperatorUserId());
            BillPaymentDO reversal = billService.reversePayment(refund.getPaymentId(), refund.getAmount(), operator,
                    "reverse:" + refund.getRefundNo());
            if (reversal == null) {
                mode = MODE_POST_SETTLE;
            } else {
                reversalId = reversal.getId();
            }
        }
        moozuPayRefundMapper.markSuccess(refund.getId(), channelRefundId, reversalId, mode, moozuPayStoreContext.nowUtc());
    }

    private void fail(MoozuPayRefundDO refund, String reason) {
        transactionTemplate.executeWithoutResult(s -> {
            if (moozuPayRefundMapper.markFailed(refund.getId(), StrUtil.maxLength(reason, 250)) == 1) {
                moozuPayRefundableMapper.releaseRefunded(refund.getPaymentId(), refund.getAmount());
            }
        });
    }

    // ==================== 内部 ====================

    private MoozuPayRefundableDO ensureRefundable(BillPaymentDO payment) {
        MoozuPayRefundableDO r = moozuPayRefundableMapper.selectByPaymentId(payment.getId());
        if (r != null) {
            return r;
        }
        r = new MoozuPayRefundableDO();
        r.setPaymentId(payment.getId());
        r.setBillId(payment.getBillId());
        r.setMethod(payment.getMethod());
        r.setPaidAmount(payment.getAmount());
        r.setRefundedAmount(0L);
        try {
            moozuPayRefundableMapper.insert(r);
            return r;
        } catch (DuplicateKeyException e) {
            return moozuPayRefundableMapper.selectByPaymentId(payment.getId());
        }
    }

    /**
     * 储值退款拆分：按原消费流水的本金 / 赠送金比例（赠送金向下取整，与默认消费拆分一致），不超过该笔剩余可退的本金 / 赠送金；
     * 退完剩余全部时精确退回原拆分。
     */
    long[] svSplit(BillPaymentDO payment, long amt) {
        SvLedgerDO consume = storedValueService.getLedgerByIdempotencyKey("pay:" + payment.getIdempotencyKey());
        long origP = consume == null ? payment.getAmount() : -consume.getPrincipalDelta();
        long origB = consume == null ? 0 : -consume.getBonusDelta();
        long refP = 0;
        long refB = 0;
        for (MoozuPayRefundDO r : moozuPayRefundMapper.selectListByPaymentId(payment.getId())) {
            if (!"FAILED".equals(r.getStatus())) {
                refP += r.getPrincipalAmount();
                refB += r.getBonusAmount();
            }
        }
        return split(origP, origB, refP, refB, amt);
    }

    static long[] split(long origP, long origB, long refP, long refB, long amt) {
        long remP = origP - refP;
        long remB = origB - refB;
        if (amt >= remP + remB) {
            return new long[]{remP, remB};
        }
        long total = origP + origB;
        long b = total == 0 ? 0 : java.math.BigInteger.valueOf(amt).multiply(java.math.BigInteger.valueOf(origB))
                .divide(java.math.BigInteger.valueOf(total)).longValue();
        b = Math.min(b, remB);
        long p = amt - b;
        if (p > remP) {
            p = remP;
            b = amt - p;
        }
        return new long[]{p, b};
    }

    // ==================== 查询 ====================

    public List<MoozuPayRefundDO> listByBill(Long billId) {
        return moozuPayRefundMapper.selectListByBillId(billId);
    }

    /** 本店按营业日分页（可选状态、收款方式） */
    public cn.iocoder.yudao.framework.common.pojo.PageResult<MoozuPayRefundDO> page(java.time.LocalDate businessDate,
            String status, String method, cn.iocoder.yudao.framework.common.pojo.PageParam page) {
        return moozuPayRefundMapper.selectPageByBusinessDate(page, businessDate, status, method);
    }

    /**
     * 账单每笔收款的可退余额：按收款记录即时计算（只读，不建行）。
     * 已退过款的收款以可退余额行为准（退款时条件累加，防超退语义不变）；从未退过款的收款没有余额行，
     * 按"实收 = 收款金额、已退 = 0"返回（id 为空）。只列可原路退的正数成功收款（现金、储值、微信 / 支付宝、团购）。
     */
    public List<MoozuPayRefundableDO> refundableByBill(Long billId) {
        Map<Long, MoozuPayRefundableDO> rows = new LinkedHashMap<>();
        for (MoozuPayRefundableDO r : moozuPayRefundableMapper.selectListByBillId(billId)) {
            rows.put(r.getPaymentId(), r);
        }
        List<MoozuPayRefundableDO> out = new ArrayList<>();
        List<BillPaymentDO> payments = new ArrayList<>(billService.getPayments(billId));
        payments.sort(Comparator.comparing(BillPaymentDO::getPaidAtUtc, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(BillPaymentDO::getId));
        for (BillPaymentDO p : payments) {
            if (p.getAmount() == null || p.getAmount() <= 0 || !"SUCCESS".equals(p.getStatus())
                    || !refundableMethod(p.getMethod())) {
                continue;
            }
            MoozuPayRefundableDO r = rows.remove(p.getId());
            if (r == null) {
                r = new MoozuPayRefundableDO();
                r.setPaymentId(p.getId());
                r.setBillId(p.getBillId());
                r.setMethod(p.getMethod());
                r.setPaidAmount(p.getAmount());
                r.setRefundedAmount(0L);
                r.setStoreId(p.getStoreId());
            }
            out.add(r);
        }
        out.addAll(rows.values()); // 理论上没有：余额行都对应一笔收款
        return out;
    }

    /** 能原路退款的收款方式（与 refundPayment 的校验一致） */
    static boolean refundableMethod(String method) {
        return MoozuPayMethods.CASH.equals(method) || MoozuPayMethods.STORED_VALUE.equals(method)
                || MoozuPayMethods.PAY_CHANNELS.contains(method) || MoozuPayMethods.grouponPlatform(method) != null;
    }

    /** 幂等重放必须是同一笔收款的退款；amount 为空（退全部剩余）时不比金额 */
    private static MoozuPayRefundDO sameRequest(MoozuPayRefundDO found, Long billId, Long paymentId, Long amount) {
        if (!found.getBillId().equals(billId) || !found.getPaymentId().equals(paymentId)
                || (amount != null && !amount.equals(found.getAmount()))) {
            throw exception(TradeErrorCodes.IDEMPOTENCY_CONFLICT);
        }
        return found;
    }

}
