package cn.iocoder.yudao.module.pay.service;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.pay.api.PayBizHandler;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayNotifyLogDO;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayOrderDO;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayProfitShareDO;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayNotifyLogMapper;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayOrderMapper;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayProfitShareMapper;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.enums.TradeErrorCodes;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;

/**
 * 支付单：下单（主扫 / 被扫）→ 回调 / 主动查询 / 被扫结果 → 条件更新 PAYING→SUCCESS（并发只有一个赢家）→
 * 入账（BillService.payExternal，幂等键 payorder:<单号>，重复调用只入账一次）→ APPLIED。
 *
 * 入账与"标记成功"是两步：标记成功后进程崩溃，单子停在 SUCCESS + PENDING，之后任何一次回调 / 查询 / 补单都会重试入账（幂等）。
 * 账单无法入账（已取消结账、超付）时原路全额自动退款，标记 REJECTED 并写审计。
 */
@Slf4j
@Service
public class MoozuPayOrderService {

    public static final String MODE_NATIVE = "NATIVE";
    public static final String MODE_MICROPAY = "MICROPAY";
    /** 小程序 / 公众号内付款（顾客侧 app-api 调用，Q3） */
    public static final String MODE_JSAPI = "JSAPI";
    /** 支付单业务类型：账单（默认） */
    public static final String BIZ_BILL = "BILL";

    @Resource
    private MoozuPayOrderMapper moozuPayOrderMapper;
    @Resource
    private MoozuPayNotifyLogMapper moozuPayNotifyLogMapper;
    @Resource
    private MoozuPayProfitShareMapper moozuPayProfitShareMapper;
    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;
    @Resource
    private MoozuPayChannelRegistry moozuPayChannelRegistry;
    @Resource
    private MoozuPayAuditService moozuPayAuditService;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private MoozuPayProperties moozuPayProperties;
    @Resource
    private BillService billService;
    @Resource
    private TransactionTemplate transactionTemplate;
    /** 业务收款（没有账单，如预订定金），按 biz_type 找处理方 */
    @Resource
    private ObjectProvider<PayBizHandler> moozuPayBizHandlers;
    @Resource
    private ObjectProvider<MoozuJobLock> moozuPayJobLock;

    /** 回调处理结果（写回调日志） */
    public record NotifyOutcome(String result, String ack) {
    }

    // ==================== 下单 ====================

    public MoozuPayOrderDO create(Long billId, String channel, String payMode, long amount, String authCode,
                                  String idempotencyKey) {
        MoozuPayOrderDO existing = moozuPayOrderMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return sameRequest(existing, billId, channel, payMode, amount);
        }
        if (!MODE_NATIVE.equals(payMode) && !MODE_MICROPAY.equals(payMode)) {
            throw exception(PAY_MODE_INVALID, payMode);
        }
        if (MODE_MICROPAY.equals(payMode) && StrUtil.isBlank(authCode)) {
            throw exception(PAY_AUTH_CODE_REQUIRED);
        }
        MoozuPayChannelClient client = moozuPayChannelRegistry.payClient(channel);
        NewOrder created = insertOrder(billId, channel, payMode, amount, idempotencyKey);
        if (!created.fresh()) {
            return created.order();
        }
        MoozuPayOrderDO order = created.order();
        MerchantCredential merchant = created.merchant();
        CreateResult result;
        try {
            result = client.create(merchant, new CreateRequest(order.getOrderNo(), payMode, amount, order.getCurrency(),
                    "账单 " + billId, authCode, notifyUrl(channel), order.getBusinessDate()));
        } catch (RuntimeException e) {
            // 通道超时 / 异常：不能当失败（可能已扣款），保持支付中，由查询补单
            log.warn("[pay] 下单通道异常，保持支付中待查询 order={}", order.getOrderNo(), e);
            return moozuPayOrderMapper.selectById(order.getId());
        }
        if ("SUCCESS".equals(result.status())) {
            onPaid(order, result.channelTradeNo());
        } else if ("FAILED".equals(result.status())) {
            moozuPayOrderMapper.markFailed(order.getId(), StrUtil.maxLength(result.failReason(), 200));
        } else if (result.codeUrl() != null) {
            MoozuPayOrderDO patch = new MoozuPayOrderDO();
            patch.setId(order.getId());
            patch.setCodeUrl(result.codeUrl());
            patch.setChannelTradeNo(result.channelTradeNo());
            moozuPayOrderMapper.updateById(patch);
        }
        return moozuPayOrderMapper.selectById(order.getId());
    }

    private record NewOrder(MoozuPayOrderDO order, MerchantCredential merchant, boolean fresh) {
    }

    /** 校验（账单结账中、金额不超过待付 − 支付中）并插入支付中的支付单；幂等键并发撞上时返回先到的那张（fresh = false） */
    private NewOrder insertOrder(Long billId, String channel, String payMode, long amount, String idempotencyKey) {
        if (!MoozuPayMethods.PAY_CHANNELS.contains(channel)) {
            throw exception(MERCHANT_CHANNEL_INVALID, channel);
        }
        BillDO bill = requireSettling(billId);
        long remaining = bill.getAmountDue() - bill.getPaidAmount();
        long paying = moozuPayOrderMapper.selectListByBillId(billId).stream()
                .filter(o -> "PAYING".equals(o.getStatus())).mapToLong(MoozuPayOrderDO::getAmount).sum();
        if (amount <= 0 || amount > remaining - paying) {
            throw exception(PAY_AMOUNT_EXCEEDS, remaining, paying);
        }
        MoozuPayOrderDO order = new MoozuPayOrderDO();
        order.setBizType(BIZ_BILL);
        order.setBillId(billId);
        order.setCurrency(bill.getCurrency());
        return insertPaying(order, channel, payMode, amount, idempotencyKey);
    }

    /** 插入支付中的支付单（业务归属、币种由调用方填好） */
    private NewOrder insertPaying(MoozuPayOrderDO order, String channel, String payMode, long amount, String idempotencyKey) {
        MerchantCredential merchant = moozuPayMerchantService.resolve(channel, moozuPayStoreContext.storeId());
        order.setOrderNo("MP" + IdUtil.getSnowflakeNextIdStr());
        order.setChannel(channel);
        order.setPayMode(payMode);
        order.setAmount(amount);
        order.setStatus("PAYING");
        order.setApplyStatus("NONE");
        order.setSubMchId(merchant.subMchId());
        order.setBusinessDate(moozuPayStoreContext.businessDate());
        order.setNotifyCount(0);
        order.setOperatorUserId(moozuPayStoreContext.operatorId());
        order.setIdempotencyKey(idempotencyKey);
        order.setCreatedAtUtc(moozuPayStoreContext.nowUtc());
        try {
            moozuPayOrderMapper.insert(order);
        } catch (DuplicateKeyException e) {
            MoozuPayOrderDO winner = moozuPayOrderMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return new NewOrder(sameRequest(winner, order.getBillId(), channel, payMode, amount), merchant, false);
            }
            throw e;
        }
        return new NewOrder(order, merchant, true);
    }

    /** JSAPI 下单结果：payParams 为 wx.requestPayment 参数（订单已不是支付中时为空） */
    public record JsapiOrder(MoozuPayOrderDO order, Map<String, String> payParams) {
    }

    /**
     * 小程序内付款（顾客侧 app-api 调用，已在账单所属门店上下文）：与主扫同一张支付单表、同一套回调 / 查询 / 入账 /
     * 无法入账自动退款 / 退款 / 交班 / 对账。同一幂等键重复调用返回同一张单（仍在支付中则重新取调起参数，通道侧按单号幂等）。
     */
    public JsapiOrder createJsapi(Long billId, String channel, long amount, String payerAppId, String payerOpenId,
                                  String idempotencyKey) {
        return jsapi(channel, payerAppId, payerOpenId, idempotencyKey, "账单 " + billId,
                () -> insertOrder(billId, channel, MODE_JSAPI, amount, idempotencyKey));
    }

    /**
     * 业务收款（没有账单，如预订定金）的小程序内付款：金额、币种由业务方按服务端记录给出。同一业务同时只有一张支付中的单：
     * 已有支付中的直接复用（重新取调起参数），否则新建；并发由幂等键唯一索引兜底。
     */
    public JsapiOrder createBizJsapi(String bizType, Long bizId, String title, long amount, String currency, String channel,
                                     String payerAppId, String payerOpenId) {
        if (amount <= 0) {
            throw exception(PAY_AMOUNT_EXCEEDS, 0, 0);
        }
        List<MoozuPayOrderDO> orders = moozuPayOrderMapper.selectListByBiz(bizType, bizId);
        MoozuPayOrderDO paying = orders.stream().filter(o -> "PAYING".equals(o.getStatus())).findFirst().orElse(null);
        String key = paying != null ? paying.getIdempotencyKey() : bizType + ":" + bizId + ":" + orders.size();
        return jsapi(channel, payerAppId, payerOpenId, key, title, () -> {
            MoozuPayOrderDO order = new MoozuPayOrderDO();
            order.setBizType(bizType);
            order.setBizId(bizId);
            order.setCurrency(currency);
            return insertPaying(order, channel, MODE_JSAPI, amount, key);
        });
    }

    private JsapiOrder jsapi(String channel, String payerAppId, String payerOpenId, String idempotencyKey, String title,
                             Supplier<NewOrder> creator) {
        MoozuPayChannelClient client = moozuPayChannelRegistry.payClient(channel);
        MoozuPayOrderDO order = moozuPayOrderMapper.selectByIdempotencyKey(idempotencyKey);
        MerchantCredential merchant;
        if (order == null) {
            NewOrder created = creator.get();
            order = created.order();
            merchant = created.merchant();
        } else {
            merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(), order.getStoreId(), order.getSubMchId());
        }
        if (!MODE_JSAPI.equals(order.getPayMode()) || !"PAYING".equals(order.getStatus())) {
            return new JsapiOrder(order, null);
        }
        JsapiResult result;
        try {
            result = client.createJsapi(merchant, new CreateRequest(order.getOrderNo(), MODE_JSAPI, order.getAmount(),
                    order.getCurrency(), title, null, notifyUrl(order.getChannel()),
                    order.getBusinessDate()), payerAppId, payerOpenId);
        } catch (ServiceException e) {
            if (PAY_MODE_INVALID.getCode().equals(e.getCode())) {
                moozuPayOrderMapper.markFailed(order.getId(), "通道不支持 JSAPI");
                throw e;
            }
            log.warn("[pay] JSAPI 下单通道异常，保持支付中待查询 order={}", order.getOrderNo(), e);
            return new JsapiOrder(moozuPayOrderMapper.selectById(order.getId()), null);
        }
        if ("FAILED".equals(result.status())) {
            moozuPayOrderMapper.markFailed(order.getId(), StrUtil.maxLength(result.failReason(), 200));
            return new JsapiOrder(moozuPayOrderMapper.selectById(order.getId()), null);
        }
        if (result.channelTradeNo() != null && order.getChannelTradeNo() == null) {
            MoozuPayOrderDO patch = new MoozuPayOrderDO();
            patch.setId(order.getId());
            patch.setChannelTradeNo(result.channelTradeNo());
            moozuPayOrderMapper.updateById(patch);
        }
        return new JsapiOrder(moozuPayOrderMapper.selectById(order.getId()), result.payParams());
    }

    /** 退款结果通知地址（真实微信通道用） */
    public String refundNotifyUrl(String channel) {
        String base = moozuPayProperties.getWechat().getRefundNotifyBaseUrl();
        return StrUtil.blankToDefault(base, moozuPayProperties.getNotifyBaseUrl()) + "/admin-api/pay/notify/" + channel + "/"
                + TenantContextHolder.getRequiredTenantId() + "/" + moozuPayStoreContext.storeId() + "/refund";
    }

    private String notifyUrl(String channel) {
        return moozuPayProperties.getNotifyBaseUrl() + "/admin-api/pay/notify/" + channel + "/"
                + TenantContextHolder.getRequiredTenantId() + "/" + moozuPayStoreContext.storeId();
    }

    private BillDO requireSettling(Long billId) {
        BillDO bill = billService.getBill(billId);
        if (bill == null || !"SETTLING".equals(bill.getStatus())) {
            throw exception(PAY_BILL_NOT_SETTLING);
        }
        return bill;
    }

    // ==================== 回调 ====================

    /**
     * 处理通道回调（已在订单所属租户、门店上下文中）：定位订单 → 用下单时的子商户验签 → 成功则入账。
     * 重复、乱序（先查询补单后回调）都只入账一次；每次回调写日志。验签失败抛异常（通道会重试）。
     */
    public NotifyOutcome handleNotify(String channel, Map<String, String> headers, String body) {
        MoozuPayChannelClient client = moozuPayChannelRegistry.payClient(channel);
        String orderNo = client.peekOrderNo(body);
        if (orderNo == null) {
            // 真实微信回调订单号在密文里：用本租户该通道的子商户凭据解密定位（之后仍按订单的子商户验签）
            orderNo = client.peekOrderNo(body, moozuPayMerchantService.credentials(channel));
        }
        MoozuPayOrderDO order = orderNo == null ? null : moozuPayOrderMapper.selectByOrderNo(orderNo);
        if (order == null || !order.getChannel().equals(channel)) {
            logNotify(channel, orderNo, body, false, "UNKNOWN_ORDER");
            return new NotifyOutcome("UNKNOWN_ORDER", client.notifyAck());
        }
        NotifyResult notify;
        try {
            MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(channel, order.getStoreId(),
                    order.getSubMchId());
            notify = client.verifyNotify(merchant, headers, body);
        } catch (ServiceException e) {
            logNotify(channel, orderNo, body, false, "BAD_SIGN");
            throw e;
        }
        moozuPayOrderMapper.incNotifyCount(order.getId());
        String result;
        if (notify.amount() != order.getAmount()) {
            result = "AMOUNT_MISMATCH";
            log.error("[pay] 回调金额与订单不符 order={} notify={} local={}", orderNo, notify.amount(), order.getAmount());
        } else if ("SUCCESS".equals(notify.status())) {
            result = onPaid(order, notify.channelTradeNo());
        } else {
            result = "IGNORED_" + notify.status();
        }
        logNotify(channel, orderNo, body, true, result);
        return new NotifyOutcome(result, client.notifyAck());
    }

    private void logNotify(String channel, String orderNo, String body, boolean verified, String result) {
        MoozuPayNotifyLogDO l = new MoozuPayNotifyLogDO();
        l.setChannel(channel);
        l.setOrderNo(StrUtil.maxLength(orderNo, 30));
        l.setBodySha256(DigestUtil.sha256Hex(body == null ? "" : body));
        l.setVerified(verified);
        l.setResult(result);
        l.setReceivedAtUtc(moozuPayStoreContext.nowUtc());
        moozuPayNotifyLogMapper.insert(l);
    }

    // ==================== 成功 → 入账 ====================

    /**
     * 通道确认已支付（回调 / 查询 / 被扫结果）：PAYING→SUCCESS 条件更新只成功一次；之后（或别的线程已标记）只要还待入账就入账。
     *
     * @return APPLIED 本次入账 / DUPLICATE 已入账过 / REJECTED 无法入账已退款 / PENDING 入账失败待重试
     */
    public String onPaid(MoozuPayOrderDO order, String channelTradeNo) {
        boolean won = moozuPayOrderMapper.markSuccess(order.getId(), channelTradeNo, moozuPayStoreContext.nowUtc()) == 1;
        if (!won && moozuPayOrderMapper.reopenPaid(order.getId(), channelTradeNo, moozuPayStoreContext.nowUtc()) == 1) {
            // 本地已关闭 / 失败，但通道说已支付（关单与付款竞态）：按已支付处理，能入账就入账，不能就原路退款
            log.warn("[pay] 订单 {} 本地已关闭 / 失败但通道已支付，重新入账", order.getOrderNo());
            won = true;
        }
        MoozuPayOrderDO now = moozuPayOrderMapper.selectById(order.getId());
        if (!"SUCCESS".equals(now.getStatus())) {
            log.error("[pay] 订单 {} 本地状态 {} 但通道已支付", now.getOrderNo(), now.getStatus());
            return "IGNORED_" + now.getStatus();
        }
        if (!"PENDING".equals(now.getApplyStatus())) {
            return "DUPLICATE";
        }
        String r = apply(now);
        return won || !"APPLIED".equals(r) ? r : "DUPLICATE";
    }

    /** 入账（幂等）：同一订单任意多次、并发调用只写一笔账单收款 */
    public String apply(MoozuPayOrderDO order) {
        if (!BIZ_BILL.equals(order.getBizType()) && order.getBizType() != null) {
            // 同一支付单的入账 / 拒收退款串行：避免一边判定拒收退款、另一边恰好又占上房入账
            MoozuJobLock lock = moozuPayJobLock.getIfAvailable();
            return lock == null ? applyBiz(order) : lock.callExclusive("pay:biz:" + order.getOrderNo(),
                    Duration.ofSeconds(10), Duration.ofSeconds(60), () -> applyBiz(order));
        }
        String operator = order.getOperatorUserId() == null ? null : String.valueOf(order.getOperatorUserId());
        BillPaymentDO payment;
        try {
            payment = billService.payExternal(order.getBillId(), order.getChannel(), order.getAmount(), operator,
                    "payorder:" + order.getOrderNo());
        } catch (ServiceException e) {
            return rejectAndRefund(order, e.getMessage());
        }
        moozuPayOrderMapper.markApplied(order.getId(), payment.getId());
        return "APPLIED";
    }

    /**
     * 业务收款入账：业务方记到账；业务方拒收（ServiceException）则原路全额退款。
     * 一旦决定拒收先落退款单号：退款结果不明重试时只继续退款，绝不会又去入账（避免钱退了、业务却记成已收）。
     */
    private String applyBiz(MoozuPayOrderDO order) {
        MoozuPayOrderDO latest = moozuPayOrderMapper.selectById(order.getId());
        if (!"PENDING".equals(latest.getApplyStatus())) {
            return "DUPLICATE";
        }
        if (latest.getAutoRefundNo() != null && latest.getRefundStatus() == null) {
            return rejectAndRefund(latest, "业务已拒收，继续退款");
        }
        PayBizHandler handler = bizHandler(latest.getBizType());
        try {
            handler.onPaid(latest.getBizId(), latest.getOrderNo(), latest.getChannel(), latest.getAmount());
        } catch (ServiceException e) {
            if (moozuPayOrderMapper.markBizRejecting(latest.getId(), "AR" + latest.getOrderNo().substring(2)) != 1) {
                return "PENDING"; // 并发：别的线程在处理
            }
            return rejectAndRefund(latest, e.getMessage());
        }
        moozuPayOrderMapper.markApplied(latest.getId(), null);
        return "APPLIED";
    }

    private PayBizHandler bizHandler(String bizType) {
        return moozuPayBizHandlers.orderedStream().filter(h -> h.bizType().equals(bizType)).findFirst()
                .orElseThrow(() -> new IllegalStateException("没有登记收款业务 " + bizType));
    }

    /** 业务对账（每日对账调用） */
    String reconcileBiz(MoozuPayOrderDO order) {
        return bizHandler(order.getBizType()).reconcile(order.getBizId(), order.getOrderNo(), order.getAmount(),
                order.getRefundStatus());
    }

    // ==================== 业务收款：整笔退款 ====================

    /** 第一步（可在业务事务内）：登记整笔退款，只会成功一次；已登记过返回 false */
    public boolean beginBizRefund(String orderNo, String reason) {
        MoozuPayOrderDO order = requireOrder(orderNo);
        return moozuPayOrderMapper.markBizRefunding(order.getId(), "DR" + orderNo.substring(2),
                StrUtil.maxLength(reason, 250)) == 1;
    }

    /** 第二步（业务事务提交后）：调通道退款（退款单号固定，重复调用幂等）；结果不明 / 失败保持处理中，由 {@link #syncBiz} 重试 */
    public void runBizRefund(String orderNo) {
        MoozuPayOrderDO order = requireOrder(orderNo);
        if (!"PROCESSING".equals(order.getRefundStatus())) {
            return;
        }
        try {
            MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(), order.getStoreId(),
                    order.getSubMchId());
            MoozuPayChannelClient client = moozuPayChannelRegistry.payClient(order.getChannel());
            RefundResult r = client.queryRefund(merchant, orderNo, order.getAutoRefundNo());
            if ("FAILED".equals(r.status())) { // 通道没有这笔退款：发起
                r = client.refund(merchant, new RefundRequest(orderNo, order.getAutoRefundNo(), order.getAmount(),
                        order.getAmount(), order.getRefundReason(), refundNotifyUrl(order.getChannel())));
            }
            if ("SUCCESS".equals(r.status())) {
                bizRefunded(order);
            } else if ("FAILED".equals(r.status())) {
                log.error("[pay] 业务收款 {} 退款失败，待重试：{}", orderNo, r.failReason());
            }
        } catch (RuntimeException e) {
            log.warn("[pay] 业务收款 {} 退款异常，待重试", orderNo, e);
        }
    }

    void bizRefunded(MoozuPayOrderDO order) {
        if (moozuPayOrderMapper.markBizRefunded(order.getId(), moozuPayStoreContext.nowUtc()) == 1) {
            moozuPayAuditService.record(MoozuPayAuditService.AUTO_REFUND, "PAY_ORDER", order.getId(), order.getAmount(),
                    order.getRefundReason(), null, Map.of("refundNo", order.getAutoRefundNo(), "bizType", order.getBizType()),
                    order.getOperatorUserId());
        }
    }

    /**
     * 本店某业务待处理支付单逐个收尾（定时任务调用）：已支付待入账 → 入账 / 退款；退款处理中 → 查询 / 重试；
     * 支付中 → stillPayable 返回 false 的向通道关单（通道已支付则按成功入账），否则主动查询一次。
     */
    public int syncBiz(String bizType, Predicate<MoozuPayOrderDO> stillPayable) {
        int n = 0;
        for (MoozuPayOrderDO o : moozuPayOrderMapper.selectListBizUnfinished(bizType)) {
            try {
                if ("PROCESSING".equals(o.getRefundStatus())) {
                    runBizRefund(o.getOrderNo());
                }
                if ("PAYING".equals(o.getStatus()) && !stillPayable.test(o)) {
                    close(o.getOrderNo());
                } else if ("PAYING".equals(o.getStatus()) || "PENDING".equals(o.getApplyStatus())) {
                    sync(o.getOrderNo());
                }
                n++;
            } catch (RuntimeException e) {
                log.warn("[pay] 业务收款收尾失败 order={}", o.getOrderNo(), e);
            }
        }
        return n;
    }

    public List<MoozuPayOrderDO> listByBiz(String bizType, Long bizId) {
        return moozuPayOrderMapper.selectListByBiz(bizType, bizId);
    }

    /** 账单无法入账：原路全额退款（退款单号固定，重试幂等），成功或处理中才标记 REJECTED */
    private String rejectAndRefund(MoozuPayOrderDO order, String reason) {
        String refundNo = "AR" + order.getOrderNo().substring(2);
        try {
            MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(), order.getStoreId(),
                    order.getSubMchId());
            RefundResult r = moozuPayChannelRegistry.payClient(order.getChannel()).refund(merchant,
                    new RefundRequest(order.getOrderNo(), refundNo, order.getAmount(), order.getAmount(), "无法入账自动退款",
                            refundNotifyUrl(order.getChannel())));
            if ("FAILED".equals(r.status())) {
                log.error("[pay] 订单 {} 无法入账且自动退款失败：{}", order.getOrderNo(), r.failReason());
                return "PENDING";
            }
        } catch (RuntimeException e) {
            log.error("[pay] 订单 {} 无法入账，自动退款异常，待补单重试", order.getOrderNo(), e);
            return "PENDING";
        }
        if (moozuPayOrderMapper.markRejected(order.getId(), StrUtil.maxLength("无法入账：" + reason, 200), refundNo) == 1) {
            moozuPayAuditService.record(MoozuPayAuditService.AUTO_REFUND, "PAY_ORDER", order.getId(), order.getAmount(),
                    "无法入账，原路全额退款：" + reason, null, Map.of("refundNo", refundNo), order.getOperatorUserId());
        }
        return "REJECTED";
    }

    // ==================== 查询补单 / 关单 ====================

    /** 主动查询（掉单补单）：通道已支付 → 入账；通道已关闭 / 失败 → 本地同步；已支付待入账 → 重试入账 */
    public MoozuPayOrderDO sync(String orderNo) {
        MoozuPayOrderDO order = requireOrder(orderNo);
        if ("SUCCESS".equals(order.getStatus())) {
            if ("PENDING".equals(order.getApplyStatus())) {
                apply(order);
            }
            return moozuPayOrderMapper.selectById(order.getId());
        }
        if (!"PAYING".equals(order.getStatus())) {
            return order;
        }
        MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(), order.getStoreId(),
                order.getSubMchId());
        QueryResult q = moozuPayChannelRegistry.payClient(order.getChannel()).query(merchant, orderNo);
        moozuPayOrderMapper.touchSync(order.getId(), moozuPayStoreContext.nowUtc());
        switch (q.status()) {
            case "SUCCESS" -> onPaid(order, q.channelTradeNo());
            case "CLOSED" -> moozuPayOrderMapper.markClosed(order.getId());
            case "FAILED" -> moozuPayOrderMapper.markFailed(order.getId(), "通道查询：支付失败");
            default -> {
                // PAYING / NOT_FOUND：继续等
            }
        }
        return moozuPayOrderMapper.selectById(order.getId());
    }

    /** 本店所有待补单的支付单逐个查询（收银台轮询 / 定时任务调用） */
    public int syncPending() {
        int n = 0;
        for (MoozuPayOrderDO o : moozuPayOrderMapper.selectListPending()) {
            try {
                sync(o.getOrderNo());
                n++;
            } catch (RuntimeException e) {
                log.warn("[pay] 补单查询失败 order={}", o.getOrderNo(), e);
            }
        }
        return n;
    }

    /** 关单（顾客放弃）：通道已支付则按成功入账 */
    public MoozuPayOrderDO close(String orderNo) {
        MoozuPayOrderDO order = requireOrder(orderNo);
        if (!"PAYING".equals(order.getStatus())) {
            throw exception(PAY_ORDER_NOT_CLOSABLE);
        }
        MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(), order.getStoreId(),
                order.getSubMchId());
        if (moozuPayChannelRegistry.payClient(order.getChannel()).close(merchant, orderNo)) {
            moozuPayOrderMapper.markClosed(order.getId());
        } else {
            sync(orderNo);
        }
        return moozuPayOrderMapper.selectById(order.getId());
    }

    // ==================== 分账 ====================

    public List<MoozuPayProfitShareDO> profitShare(String orderNo, List<ProfitShareReceiver> receivers) {
        MoozuPayOrderDO order = requireOrder(orderNo);
        if (!"APPLIED".equals(order.getApplyStatus()) || !BIZ_BILL.equals(order.getBizType())) {
            throw exception(PROFIT_SHARE_NOT_ALLOWED); // 定金等业务收款可能整笔退回，不分账
        }
        long already = moozuPayProfitShareMapper.selectListByOrderId(order.getId()).stream()
                .filter(s -> "SUCCESS".equals(s.getStatus())).mapToLong(MoozuPayProfitShareDO::getAmount).sum();
        long max = order.getAmount() * moozuPayProperties.getProfitShareMaxBps() / 10000;
        long total = receivers.stream().mapToLong(ProfitShareReceiver::amount).sum();
        if (receivers.isEmpty() || receivers.stream().anyMatch(r -> r.amount() <= 0) || already + total > max) {
            throw exception(PROFIT_SHARE_EXCEEDS, max - already);
        }
        MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(order.getChannel(), order.getStoreId(),
                order.getSubMchId());
        String shareNo = "PS" + IdUtil.getSnowflakeNextIdStr();
        moozuPayChannelRegistry.payClient(order.getChannel()).profitShare(merchant, orderNo, shareNo, receivers);
        List<MoozuPayProfitShareDO> rows = new ArrayList<>();
        transactionTemplate.executeWithoutResult(s -> {
            for (ProfitShareReceiver r : receivers) {
                MoozuPayProfitShareDO row = new MoozuPayProfitShareDO();
                row.setPayOrderId(order.getId());
                row.setShareNo(shareNo);
                row.setReceiver(r.account());
                row.setAmount(r.amount());
                row.setStatus("SUCCESS");
                row.setDescription(r.description());
                row.setCreatedAtUtc(moozuPayStoreContext.nowUtc());
                moozuPayProfitShareMapper.insert(row);
                rows.add(row);
            }
        });
        return rows;
    }

    /** 退款前回退该订单的全部分账（分账后退款） */
    public void returnProfitShares(MoozuPayOrderDO order, MerchantCredential merchant) {
        MoozuPayChannelClient client = moozuPayChannelRegistry.payClient(order.getChannel());
        Map<String, Long> byShareNo = new LinkedHashMap<>();
        List<MoozuPayProfitShareDO> active = moozuPayProfitShareMapper.selectListByOrderId(order.getId()).stream()
                .filter(s -> "SUCCESS".equals(s.getStatus())).toList();
        active.forEach(s -> byShareNo.merge(s.getShareNo(), s.getAmount(), Long::sum));
        byShareNo.forEach((no, amt) -> client.profitShareReturn(merchant, order.getOrderNo(), no, amt));
        active.forEach(s -> moozuPayProfitShareMapper.markReturned(s.getId(), moozuPayStoreContext.nowUtc()));
    }

    // ==================== 查询 ====================

    public MoozuPayOrderDO requireOrder(String orderNo) {
        MoozuPayOrderDO order = moozuPayOrderMapper.selectByOrderNo(orderNo);
        if (order == null) {
            throw exception(PAY_ORDER_NOT_EXISTS);
        }
        return order;
    }

    /** 订单的通道引用（调试接口用，不暴露实体） */
    public record OrderRef(String orderNo, String channel, String subMchId) {
    }

    public OrderRef ref(String orderNo) {
        MoozuPayOrderDO o = requireOrder(orderNo);
        return new OrderRef(o.getOrderNo(), o.getChannel(), o.getSubMchId());
    }

    /** 本店按营业日分页（可选状态、通道） */
    public cn.iocoder.yudao.framework.common.pojo.PageResult<MoozuPayOrderDO> page(java.time.LocalDate businessDate, String status,
            String channel, cn.iocoder.yudao.framework.common.pojo.PageParam page) {
        return moozuPayOrderMapper.selectPageByBusinessDate(page, businessDate, status, channel);
    }

    public List<MoozuPayOrderDO> listByBill(Long billId) {
        return moozuPayOrderMapper.selectListByBillId(billId);
    }

    public List<MoozuPayNotifyLogDO> notifyLogs(String orderNo) {
        return moozuPayNotifyLogMapper.selectListByOrderNo(orderNo);
    }

    public List<MoozuPayProfitShareDO> profitShares(Long orderId) {
        return moozuPayProfitShareMapper.selectListByOrderId(orderId);
    }

    /** 幂等重放必须是同一张账单、同一通道、同一方式、同一金额 */
    private static MoozuPayOrderDO sameRequest(MoozuPayOrderDO found, Long billId, String channel, String payMode, long amount) {
        if (!Objects.equals(found.getBillId(), billId) || !found.getChannel().equals(channel)
                || !found.getPayMode().equals(payMode) || found.getAmount() != amount) {
            throw exception(TradeErrorCodes.IDEMPOTENCY_CONFLICT);
        }
        return found;
    }

}
