package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.member.api.BrandMemberTradeApi;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.rule.RoomPricingService;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import cn.iocoder.yudao.module.trade.event.RoomSessionEventPublisher;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.fee.RoomFeeCalculator;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.SV_NOT_SESSION_MEMBER;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 账单：明细只追加；结账时冻结应收；收款条件原子累加防超付；储值扣款与收款同一事务。门店级。
 */
@Slf4j
@Service
public class BillService {

    public static final String TYPE_ROOM_FEE = "ROOM_FEE";
    public static final String TYPE_PRODUCT = "PRODUCT";
    public static final String TYPE_SERVICE = "SERVICE";
    public static final String TYPE_ADJUST = "ADJUST";
    public static final String TYPE_VOID = "VOID";
    public static final String TYPE_DISCOUNT = "DISCOUNT";
    public static final String TYPE_MIN_CHARGE = "MIN_CHARGE";

    /** 明细关联对象（ref_type）：包房服务商品（ref_id = 商品编号）、钟房服务项目（ref_id = 项目编号）；次卡按它匹配适用项 */
    public static final String REF_SVC_PRODUCT = "SVC_PRODUCT";
    public static final String REF_CLOCK_ITEM = "CLOCK_ITEM";
    private static final Set<String> MANUAL_TYPES = Set.of(TYPE_PRODUCT, TYPE_SERVICE, TYPE_ADJUST);
    /** 结账时系统生成的明细，取消结账时全部冲销 */
    private static final Set<String> SETTLE_TYPES = Set.of(TYPE_ROOM_FEE, TYPE_DISCOUNT, TYPE_MIN_CHARGE);
    /** 计入规则引擎"商品金额"（参与折扣和低消）的明细 */
    private static final Set<String> GOODS_TYPES = Set.of(TYPE_PRODUCT, TYPE_SERVICE);

    public static final String PAY_CASH = "CASH";
    public static final String PAY_STORED_VALUE = "STORED_VALUE";

    @Resource
    private BillMapper billMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private BillPaymentMapper paymentMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomFeeCalculator feeCalculator;
    @Resource
    private RoomPricingService roomPricingService;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private StoredValueService storedValueService;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private RoomSessionEventPublisher eventPublisher;
    @Resource
    private TradeClock clock;
    @Resource
    private org.springframework.beans.factory.ObjectProvider<SessionCloseGuard> closeGuards;
    @Resource
    private BrandMemberTradeApi memberApi;
    /** 扩展点：敏感操作（折扣、赠送、冲销等）经理授权，由防飞单模块实现 */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard> tradeSensitiveOperationGuards;
    /** 扩展收款方式（支付通道、团购等模块登记），见 {@link #payExternal} */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<PaymentMethodProvider> paymentMethodProviders;
    @Resource
    private org.springframework.beans.factory.ObjectProvider<ExternalPaymentMethod> externalMethods;
    /** 扩展点：账单结清（积分、营销归因等） */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<BillPaidListener> paidListeners;
    /** 扩展点：权益抵扣明细被冲销时归还（次卡、券、积分），见 BillBenefitService */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<BillBenefitHandler> benefitHandlers;

    /** 扩展点：开始 / 取消结账（预订定金自动抵扣） */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<BillSettleHook> settleHooks;

    // ==================== 明细 ====================

    /** 加明细（幂等）。ADJUST 可为负数（折扣），其余单价必须 ≥ 0 */
    public BillItemDO addItem(Long sessionId, String itemType, String name, int quantity, long unitPrice,
                              String idempotencyKey) {
        return addItem(sessionId, itemType, name, quantity, unitPrice, null, null, idempotencyKey);
    }

    /**
     * 加明细（幂等），带关联对象（如 SVC_PRODUCT + 商品编号、CLOCK_ITEM + 服务项目编号），金额规则同上。
     * 关联对象只用于识别明细是什么（次卡按编号匹配适用项、报表），不影响金额。
     */
    public BillItemDO addItem(Long sessionId, String itemType, String name, int quantity, long unitPrice,
                              String refType, Long refId, String idempotencyKey) {
        if (!MANUAL_TYPES.contains(itemType)) {
            throw exception(ITEM_TYPE_INVALID, itemType);
        }
        if (quantity <= 0 || (unitPrice < 0 && !TYPE_ADJUST.equals(itemType))) {
            throw exception(AMOUNT_INVALID);
        }
        BillItemDO existing = itemMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        BillDO bill = validateBillBySession(sessionId);
        try {
            return transactionTemplate.execute(status -> {
                if (billMapper.nextItemSeqIfOpen(bill.getId()) != 1) {
                    throw exception(BILL_NOT_OPEN);
                }
                guardItemChange(new cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.ItemChange(
                        false, sessionId, bill.getId(), itemType, name, quantity, unitPrice,
                        Math.multiplyExact(unitPrice, (long) quantity), null));
                BillItemDO item = newItem(bill.getId(), itemType, name, quantity, unitPrice, null, idempotencyKey);
                item.setRefType(refType);
                item.setRefId(refId);
                itemMapper.insert(item);
                return item;
            });
        } catch (DuplicateKeyException e) {
            return itemMapper.selectByIdempotencyKey(idempotencyKey);
        }
    }

    /** 冲销（退单）：写一条负数行；每条明细只能冲销一次 */
    public BillItemDO voidItem(Long itemId, String idempotencyKey) {
        BillItemDO existing = itemMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        BillItemDO item = itemMapper.selectById(itemId);
        if (item == null) {
            throw exception(ITEM_NOT_EXISTS);
        }
        if (!MANUAL_TYPES.contains(item.getItemType())) {
            throw exception(ITEM_TYPE_INVALID, item.getItemType());
        }
        try {
            return transactionTemplate.execute(status -> {
                if (billMapper.nextItemSeqIfOpen(item.getBillId()) != 1) {
                    throw exception(BILL_NOT_OPEN);
                }
                if (itemMapper.selectByReversesItemId(item.getId()) == null) {
                    guardItemChange(new cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.ItemChange(
                            true, billMapper.selectById(item.getBillId()).getSessionId(), item.getBillId(),
                            item.getItemType(), item.getName(), item.getQuantity(), item.getUnitPrice(), item.getAmount(),
                            item.getId()));
                }
                return insertItem(item.getBillId(), TYPE_VOID, "冲销：" + item.getName(), -item.getQuantity(),
                        item.getUnitPrice(), item.getId(), idempotencyKey);
            });
        } catch (DuplicateKeyException e) {
            BillItemDO byKey = itemMapper.selectByIdempotencyKey(idempotencyKey);
            if (byKey != null) {
                return byKey;
            }
            throw exception(ITEM_ALREADY_VOIDED);
        }
    }

    // ==================== 结账 ====================

    /** 开始结账：锁账单（之后禁止改动）→ 追加房费 → 冻结应收。应收为 0 时直接结清 */
    public BillDO startSettle(Long sessionId) {
        BillDO bill = validateBillBySession(sessionId);
        LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
        transactionTemplate.executeWithoutResult(status -> {
            if (billMapper.lockForSettle(bill.getId(), nowUtc) != 1
                    || sessionMapper.updateStatus(sessionId, RoomSessionService.OPEN, RoomSessionService.SETTLING) != 1) {
                throw exception(BILL_NOT_OPEN);
            }
            List<Long> sessionIds = sessionGroup(sessionId);
            // 扩展点：如钟房模块"有未下钟的技师不能结账"（已持有账单行锁，与派钟 / 下钟互斥）
            closeGuards.orderedStream().forEach(g -> g.beforeClose(sessionIds, SessionCloseGuard.Action.SETTLE));
            long settleMark = nowUtc.toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
            String keyPrefix = "settle:" + bill.getId() + ":" + settleMark + ":";
            List<RoomOccupancyDO> segments = occupancyMapper.selectListBySessions(sessionIds);
            StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
            if (store.getRoomPricingRuleId() != null) {
                // 规则引擎计价：时段、日期类型、赠送、折扣、低消；账单存规则版本和计价过程
                long goods = goodsAmount(billGroupIds(sessionIds));
                // 会员身份（未绑定 / 停用 / 不在会员通用范围内按散客），等级折扣由规则表达式 discountBps 决定
                RoomSessionDO session = sessionMapper.selectById(sessionId);
                BrandMemberTradeApi.MemberPricing member = memberApi.pricing(session.getMemberId(), store.getId());
                RoomPricingService.Result priced = roomPricingService.price(store, sessionId, segments, nowUtc, goods, member);
                int n = 0;
                for (RoomPricingService.Line line : priced.getRoomLines()) {
                    billMapper.nextItemSeq(bill.getId());
                    insertItem(bill.getId(), TYPE_ROOM_FEE, line.getName(), 1, line.getAmount(), null, keyPrefix + "fee" + n++);
                }
                if (priced.getDiscountAmount() > 0) {
                    billMapper.nextItemSeq(bill.getId());
                    insertItem(bill.getId(), TYPE_DISCOUNT, "折扣", 1, -priced.getDiscountAmount(), null, keyPrefix + "discount");
                }
                if (priced.getMinChargeTopUp() > 0) {
                    billMapper.nextItemSeq(bill.getId());
                    insertItem(bill.getId(), TYPE_MIN_CHARGE, "低消补足", 1, priced.getMinChargeTopUp(), null, keyPrefix + "min");
                }
                billMapper.setPricing(bill.getId(), priced.getRuleId(), priced.getRuleVersion(), priced.getDetailJson());
            } else {
                for (RoomOccupancyDO seg : segments) {
                    LocalDateTime end = seg.getEndAtUtc() != null ? seg.getEndAtUtc() : nowUtc;
                    long fee = feeCalculator.fee(seg.getRoomType(), seg.getStartAtUtc(), end);
                    long minutes = RoomFeeCalculator.minutes(seg.getStartAtUtc(), end);
                    billMapper.nextItemSeq(bill.getId());
                    insertItem(bill.getId(), TYPE_ROOM_FEE,
                            "房费（" + seg.getRoomType() + "，" + minutes + " 分钟）", 1, fee, null,
                            keyPrefix + seg.getId());
                }
            }
            long due = sumItems(billGroupIds(sessionIds));
            if (due < 0) {
                throw exception(AMOUNT_INVALID);
            }
            billMapper.setAmountDue(bill.getId(), due);
            if (due == 0 && billMapper.markPaidIfFull(bill.getId(), nowUtc) == 1) {
                closeSessions(sessionId, nowUtc);
                recordMemberVisit(bill.getId(), nowUtc);
            }
        });
        BillDO settling = billMapper.selectById(bill.getId());
        return applyAutoPayments(settling);
    }

    /** 结账中的账单记上自动收款（预订定金）；失败只记日志，返回最新账单 */
    BillDO applyAutoPayments(BillDO bill) {
        if (!"SETTLING".equals(bill.getStatus()) || settleHooks == null) {
            return bill;
        }
        for (BillSettleHook hook : settleHooks.orderedStream().toList()) {
            try {
                hook.afterSettleStarted(bill, sessionGroup(bill.getSessionId()));
            } catch (RuntimeException e) {
                log.warn("[trade] 账单 {} 自动抵扣定金等扩展处理失败（可人工处理）", bill.getId(), e);
            }
        }
        return billMapper.selectById(bill.getId());
    }

    /** 事务内：锁账单行，撤回自动记上的收款；有其他收款时不动（后续检查照旧拒绝） */
    void undoAutoPayments(BillDO bill) {
        if (settleHooks != null && billMapper.lockRow(bill.getId()) != null) {
            settleHooks.orderedStream().forEach(h -> h.beforeUnpaidChange(bill));
        }
    }

    /** 取消结账：未收款时回到消费中；本次追加的房费写冲销行 */
    public void cancelSettle(Long billId) {
        BillDO bill = billMapper.selectById(billId);
        if (bill == null) {
            throw exception(BILL_NOT_EXISTS);
        }
        transactionTemplate.executeWithoutResult(status -> {
            undoAutoPayments(bill);
            if (billMapper.cancelSettle(billId) != 1) {
                throw exception(billMapper.selectById(billId).getPaidAmount() > 0 ? BILL_HAS_PAYMENT : BILL_NOT_SETTLING);
            }
            sessionMapper.updateStatus(bill.getSessionId(), RoomSessionService.SETTLING, RoomSessionService.OPEN);
            Set<Long> voided = itemMapper.selectListByBillIds(List.of(billId)).stream()
                    .map(BillItemDO::getReversesItemId).filter(Objects::nonNull).collect(Collectors.toSet());
            for (BillItemDO item : itemMapper.selectListByBillIds(List.of(billId))) {
                boolean benefit = BillBenefitService.isBenefit(item.getItemType());
                if ((SETTLE_TYPES.contains(item.getItemType()) || benefit) && !voided.contains(item.getId())) {
                    billMapper.nextItemSeq(billId);
                    insertItem(billId, TYPE_VOID, "取消结账冲销：" + item.getName(), -1, item.getUnitPrice(),
                            item.getId(), "void-settle:" + item.getId());
                    if (benefit) {
                        // 次卡 / 券 / 积分抵扣随取消结账冲销并归还（扩展点实现幂等）
                        benefitHandlers.orderedStream().filter(h -> h.benefitType().equals(item.getItemType()))
                                .forEach(h -> h.release(item));
                    }
                }
            }
        });
    }

    /**
     * 收款（幂等）。多人 AA 并发付款时，超出未付金额的请求失败；储值扣款与收款同一事务，任一失败全部回滚。
     */
    public BillPaymentDO pay(Long billId, String method, long amount, Long svAccountId, String idempotencyKey) {
        return pay(billId, method, amount, svAccountId, false, idempotencyKey);
    }

    /**
     * 收款。储值支付时校验：账户在本店可用（会员通用范围）；会话绑定了会员时账户必须属于该会员，
     * 否则必须明确 proxyPay（代付），收款记录储值所属会员与代付标记。会话未绑定会员时按持卡消费处理。
     */
    public BillPaymentDO pay(Long billId, String method, long amount, Long svAccountId, boolean proxyPay,
                             String idempotencyKey) {
        if (!PAY_CASH.equals(method) && !PAY_STORED_VALUE.equals(method)) {
            throw exception(PAY_METHOD_INVALID, method);
        }
        return doPay(billId, method, amount, svAccountId, proxyPay, idempotencyKey, null, null);
    }

    /**
     * 带事务内回调的扩展收款（企业挂账、定金抵扣等，见 {@link ExternalPaymentMethod}；款项已到账、无需回调的支付通道 / 团购
     * 用 {@link #payExternal}）：与现金 / 储值同一套防超付、幂等、结清逻辑，
     * 扩展方在同一事务内扣减自己的额度，失败则整体回滚。
     */
    public BillPaymentDO payWithExtension(Long billId, String method, long amount, Object payload, String idempotencyKey) {
        ExternalPaymentMethod ext = externalMethods.orderedStream().filter(m -> m.method().equals(method))
                .findFirst().orElse(null);
        if (ext == null || PAY_CASH.equals(method) || PAY_STORED_VALUE.equals(method)) {
            throw exception(PAY_METHOD_INVALID, method);
        }
        return doPay(billId, method, amount, null, false, idempotencyKey, ext, payload);
    }

    private BillPaymentDO doPay(Long billId, String method, long amount, Long svAccountId, boolean proxyPay,
                                String idempotencyKey, ExternalPaymentMethod ext, Object payload) {
        if (amount <= 0) {
            throw exception(AMOUNT_INVALID);
        }
        BillPaymentDO existing = paymentMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return sameRequest(existing, billId, method, amount, svAccountId);
        }
        BillDO bill = billMapper.selectById(billId);
        if (bill == null) {
            throw exception(BILL_NOT_EXISTS);
        }
        LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
        try {
            return transactionTemplate.execute(status -> {
                if (billMapper.addPaid(billId, amount) != 1) {
                    throw exception(BILL_OVERPAY);
                }
                Long svMemberId = null;
                boolean proxy = false;
                if (PAY_STORED_VALUE.equals(method)) {
                    SvAccountDO account = svAccountId == null ? null : storedValueService.getAccountById(svAccountId);
                    if (account == null) {
                        throw exception(SV_ACCOUNT_NOT_EXISTS);
                    }
                    svMemberId = account.getMemberId();
                    memberApi.checkStoredValueUsable(svMemberId, StoreContextHolder.getRequiredStoreId());
                    Long sessionMemberId = sessionMapper.selectById(bill.getSessionId()).getMemberId();
                    if (sessionMemberId != null && !sessionMemberId.equals(svMemberId)) {
                        if (!proxyPay) {
                            throw exception(SV_NOT_SESSION_MEMBER);
                        }
                        proxy = true;
                    }
                    storedValueService.consumeInTransaction(svAccountId, amount, "pay:" + idempotencyKey,
                            "BILL", billId);
                }
                BillPaymentDO payment = new BillPaymentDO();
                payment.setBillId(billId);
                payment.setMethod(method);
                payment.setAmount(amount);
                payment.setStatus("SUCCESS");
                payment.setSvAccountId(svAccountId);
                payment.setBusinessDate(bill.getBusinessDate());
                payment.setIdempotencyKey(idempotencyKey);
                payment.setPaidAtUtc(nowUtc);
                payment.setOrigin(TradeOrigin.get());
                payment.setSvMemberId(svMemberId);
                payment.setProxyPay(proxy);
                paymentMapper.insert(payment);
                if (ext != null) {
                    ext.onPay(billMapper.selectById(billId), payment, payload);
                }
                if (billMapper.markPaidIfFull(billId, nowUtc) == 1) {
                    closeSessions(bill.getSessionId(), nowUtc);
                    recordMemberVisit(billId, nowUtc);
                }
                return payment;
            });
        } catch (DuplicateKeyException e) {
            BillPaymentDO winner = paymentMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return sameRequest(winner, billId, method, amount, svAccountId);
            }
            throw exception(IDEMPOTENCY_CONFLICT);
        } catch (ServiceException e) {
            // 同一幂等键并发重放：先到的那笔已收款并结清 → 后到的会撞到"超付/不在结账中"。
            // 此时按幂等键重读，返回原来那笔收款，而不是报错（客户端重试必须得到同一结果）
            BillPaymentDO winner = paymentMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return sameRequest(winner, billId, method, amount, svAccountId);
            }
            throw e;
        }
    }

    // ==================== 扩展收款（支付通道、团购、挂账等，经 PaymentMethodProvider 登记） ====================

    /**
     * 扩展收款（幂等，同一幂等键只入账一次）：方式必须由某个 {@link PaymentMethodProvider} 登记，现金、储值不走这里。
     * 与 {@link #pay} 同样的防超付（条件原子累加）、结清关台、到店统计。
     *
     * 调用方负责确认款项已到（通道回调验签 / 主动查询成功、平台核销成功）；不得在外层事务内调用（本方法自己开事务，
     * 撞幂等键时重读）。operator 为经办人用户编号，写入收款记录的 creator（交班按它汇总；通道回调线程没有登录用户）。
     */
    public BillPaymentDO payExternal(Long billId, String method, long amount, String operator, String idempotencyKey) {
        if (PAY_CASH.equals(method) || PAY_STORED_VALUE.equals(method)
                || paymentMethodProviders.orderedStream().noneMatch(p -> p.methods().contains(method))) {
            throw exception(PAY_METHOD_INVALID, method);
        }
        if (amount <= 0) {
            throw exception(AMOUNT_INVALID);
        }
        BillPaymentDO existing = paymentMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return sameRequest(existing, billId, method, amount, null);
        }
        BillDO bill = billMapper.selectById(billId);
        if (bill == null) {
            throw exception(BILL_NOT_EXISTS);
        }
        LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
        try {
            return transactionTemplate.execute(status -> {
                if (billMapper.addPaid(billId, amount) != 1) {
                    throw exception(BILL_OVERPAY);
                }
                BillPaymentDO payment = new BillPaymentDO();
                payment.setBillId(billId);
                payment.setMethod(method);
                payment.setAmount(amount);
                payment.setStatus("SUCCESS");
                payment.setBusinessDate(bill.getBusinessDate());
                payment.setIdempotencyKey(idempotencyKey);
                payment.setPaidAtUtc(nowUtc);
                payment.setOrigin(TradeOrigin.get());
                payment.setProxyPay(false);
                payment.setCreator(operator);
                paymentMapper.insert(payment);
                if (billMapper.markPaidIfFull(billId, nowUtc) == 1) {
                    closeSessions(bill.getSessionId(), nowUtc);
                    recordMemberVisit(billId, nowUtc);
                }
                return payment;
            });
        } catch (DuplicateKeyException e) {
            BillPaymentDO winner = paymentMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return sameRequest(winner, billId, method, amount, null);
            }
            throw exception(IDEMPOTENCY_CONFLICT);
        } catch (ServiceException e) {
            // 同一幂等键并发重放（如通道回调与主动查询同时到达）：先到的已入账 → 后到的撞超付，按幂等键返回原收款
            BillPaymentDO winner = paymentMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return sameRequest(winner, billId, method, amount, null);
            }
            throw e;
        }
    }

    /**
     * 撤销收款（账单仍在结账中、未结清）：已收减回，并追加一条同方式的负数收款行（状态 SUCCESS，原收款行不改，
     * 对账"支付合计 = 已收"仍成立）。同一幂等键只撤销一次。可在调用方事务内调用；资金侧的退回（储值退回账本、
     * 通道退款、团购撤销核销）由调用方负责。
     *
     * @return 负数收款行；账单已不在结账中或已收不足时返回 null（调用方改按已结账退款处理）
     */
    public BillPaymentDO reversePayment(Long paymentId, long amount, String operator, String idempotencyKey) {
        BillPaymentDO existing = paymentMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        BillPaymentDO original = paymentMapper.selectById(paymentId);
        if (original == null || original.getAmount() <= 0 || amount <= 0 || amount > original.getAmount()) {
            throw exception(AMOUNT_INVALID);
        }
        LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
        return transactionTemplate.execute(status -> {
            if (billMapper.subtractPaid(original.getBillId(), amount) != 1) {
                return null;
            }
            BillPaymentDO row = new BillPaymentDO();
            row.setBillId(original.getBillId());
            row.setMethod(original.getMethod());
            row.setAmount(-amount);
            row.setStatus("SUCCESS");
            row.setSvAccountId(original.getSvAccountId());
            row.setSvMemberId(original.getSvMemberId());
            row.setProxyPay(false);
            row.setBusinessDate(original.getBusinessDate());
            row.setIdempotencyKey(idempotencyKey);
            row.setPaidAtUtc(nowUtc);
            row.setOrigin(TradeOrigin.get());
            row.setCreator(operator);
            paymentMapper.insert(row);
            return row;
        });
    }

    public BillPaymentDO getPayment(Long paymentId) {
        return paymentMapper.selectById(paymentId);
    }

    public BillDO getBill(Long billId) {
        return billMapper.selectById(billId);
    }

    /**
     * 已收款等于应收时结清（调用方事务内、已持有账单行锁）：关闭会话、到店统计、结清扩展点。
     * 供权益抵扣到应收为 0 时使用（BillBenefitService）。返回是否本次结清。
     */
    public boolean completeIfFullyPaidInTransaction(Long billId, LocalDateTime nowUtc) {
        if (billMapper.markPaidIfFull(billId, nowUtc) != 1) {
            return false;
        }
        closeSessions(billMapper.selectById(billId).getSessionId(), nowUtc);
        recordMemberVisit(billId, nowUtc);
        return true;
    }

    // ==================== 查询 ====================

    public BillDO getBillBySession(Long sessionId) {
        return billMapper.selectBySessionId(sessionId);
    }

    public List<BillItemDO> getItems(Long sessionId) {
        return itemMapper.selectListByBillIds(billGroupIds(sessionGroup(sessionId)));
    }

    /** 会话本身 + 并入它的会话（给钟房等模块用） */
    public List<Long> getSessionGroup(Long sessionId) {
        return sessionGroup(sessionId);
    }

    public List<BillPaymentDO> getPayments(Long billId) {
        return paymentMapper.selectListByBillId(billId);
    }

    /**
     * 应收预估（房态用，只读）：结账中返回冻结的应收；消费中 = 已有明细（含并入会话）+ 按当前时刻试算的房费
     * （绑定规则时含折扣、低消补足）。试算失败返回 null，不影响房态。
     */
    public Long estimateDue(Long sessionId, BillDO bill) {
        if (bill == null) {
            return null;
        }
        if (!RoomSessionService.OPEN.equals(bill.getStatus())) {
            return bill.getAmountDue();
        }
        try {
            LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
            List<Long> sessionIds = sessionGroup(sessionId);
            List<Long> billIds = billGroupIds(sessionIds);
            long items = sumItems(billIds);
            List<RoomOccupancyDO> segments = occupancyMapper.selectListBySessions(sessionIds);
            StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
            long fee = 0;
            if (store.getRoomPricingRuleId() != null) {
                RoomPricingService.Result priced = roomPricingService.price(store, sessionId, segments, nowUtc, goodsAmount(billIds));
                for (RoomPricingService.Line line : priced.getRoomLines()) {
                    fee = Math.addExact(fee, line.getAmount());
                }
                fee = fee - priced.getDiscountAmount() + priced.getMinChargeTopUp();
            } else {
                for (RoomOccupancyDO seg : segments) {
                    LocalDateTime end = seg.getEndAtUtc() != null ? seg.getEndAtUtc() : nowUtc;
                    fee = Math.addExact(fee, feeCalculator.fee(seg.getRoomType(), seg.getStartAtUtc(), end));
                }
            }
            return Math.max(0, Math.addExact(items, fee));
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ==================== 内部 ====================

    private BillDO validateBillBySession(Long sessionId) {
        BillDO bill = billMapper.selectBySessionId(sessionId);
        if (bill == null) {
            throw exception(BILL_NOT_EXISTS);
        }
        return bill;
    }

    /** 会话本身 + 并入它的会话 */
    private List<Long> sessionGroup(Long sessionId) {
        List<Long> ids = new ArrayList<>();
        ids.add(sessionId);
        sessionMapper.selectListByMergedInto(sessionId).forEach(s -> ids.add(s.getId()));
        return ids;
    }

    private List<Long> billGroupIds(List<Long> sessionIds) {
        return sessionIds.stream().map(billMapper::selectBySessionId).filter(Objects::nonNull)
                .map(BillDO::getId).collect(Collectors.toList());
    }

    private long sumItems(List<Long> billIds) {
        return itemMapper.selectListByBillIds(billIds).stream().mapToLong(BillItemDO::getAmount)
                .reduce(0L, Math::addExact);
    }

    /** 商品金额 = 酒水、技师钟明细 + 它们的冲销行 */
    private long goodsAmount(List<Long> billIds) {
        return goodsAmountOf(itemMapper.selectListByBillIds(billIds));
    }

    /** 商品类金额（计低消用）：商品 / 服务明细 + 冲销它们的 VOID 明细。items 为同一组账单的全部明细（批量估算共用） */
    static long goodsAmountOf(List<BillItemDO> items) {
        Map<Long, String> typeById = items.stream().collect(Collectors.toMap(BillItemDO::getId, BillItemDO::getItemType));
        long sum = 0;
        for (BillItemDO item : items) {
            boolean goods = GOODS_TYPES.contains(item.getItemType())
                    || (TYPE_VOID.equals(item.getItemType()) && GOODS_TYPES.contains(typeById.get(item.getReversesItemId())));
            if (goods) {
                sum = Math.addExact(sum, item.getAmount());
            }
        }
        return sum;
    }

    private void closeSessions(Long sessionId, LocalDateTime nowUtc) {
        List<Long> group = sessionGroup(sessionId);
        List<Long> released = occupancyMapper.selectListBySessions(group).stream()
                .filter(o -> o.getEndAtUtc() == null).map(RoomOccupancyDO::getRoomId).distinct().toList();
        occupancyMapper.closeAllActive(group, nowUtc);
        eventPublisher.publish(RoomSessionEvent.Type.CLOSED, sessionId, List.of(), released, nowUtc);
        sessionMapper.closeWithMerged(sessionId, nowUtc);
    }

    /**
     * 账单刚变为 PAID（markPaidIfFull 成功，同一账单只会成功一次）时，在同一事务内记会员到店统计；
     * 会员模块按 bill_id 去重（到店记录唯一键），重放不会重复计。
     */
    private void recordMemberVisit(Long billId, LocalDateTime nowUtc) {
        BillDO paid = billMapper.selectById(billId);
        RoomSessionDO session = sessionMapper.selectById(paid.getSessionId());
        Long memberId = session == null ? null : session.getMemberId();
        if (memberId != null) {
            memberApi.recordPaidBill(memberId, StoreContextHolder.getRequiredStoreId(), paid.getId(),
                    paid.getBusinessDate(), paid.getAmountDue(), paid.getCurrency(), nowUtc);
        }
        // 扩展点：账单结清（同一事务；每张账单只会走到这里一次）
        if (paidListeners.orderedStream().findAny().isPresent()) {
            long svAmount = paymentMapper.selectListByBillId(billId).stream()
                    .filter(p -> PAY_STORED_VALUE.equals(p.getMethod())).mapToLong(BillPaymentDO::getAmount).sum();
            BillPaidListener.Event event = new BillPaidListener.Event(billId, paid.getSessionId(), memberId,
                    StoreContextHolder.getRequiredStoreId(), paid.getBusinessDate(), paid.getAmountDue(), svAmount,
                    paid.getCurrency(), nowUtc);
            paidListeners.orderedStream().forEach(l -> l.onBillPaid(event));
        }
    }

    /** 调用方必须已对账单头做过占号更新（nextItemSeq / nextItemSeqIfOpen） */
    /** 敏感操作守卫（已持有账单行锁；不是敏感操作或已授权则返回，否则抛异常回滚） */
    private void guardItemChange(cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.ItemChange change) {
        if (tradeSensitiveOperationGuards != null) {
            tradeSensitiveOperationGuards.orderedStream().forEach(g -> g.beforeItemChange(change));
        }
    }

    private BillItemDO insertItem(Long billId, String type, String name, int quantity, long unitPrice,
                                  Long reversesItemId, String idempotencyKey) {
        BillItemDO item = newItem(billId, type, name, quantity, unitPrice, reversesItemId, idempotencyKey);
        itemMapper.insert(item);
        return item;
    }

    private BillItemDO newItem(Long billId, String type, String name, int quantity, long unitPrice,
                               Long reversesItemId, String idempotencyKey) {
        BillDO bill = billMapper.selectById(billId);
        BillItemDO item = new BillItemDO();
        item.setBillId(billId);
        item.setSeq(bill.getItemSeq());
        item.setItemType(type);
        item.setName(name);
        item.setQuantity(quantity);
        item.setUnitPrice(unitPrice);
        item.setAmount(Math.multiplyExact(unitPrice, (long) quantity));
        item.setReversesItemId(reversesItemId);
        item.setBusinessDate(bill.getBusinessDate());
        item.setIdempotencyKey(idempotencyKey);
        item.setCreatedAtUtc(BusinessDayUtils.utc(clock.now()));
        item.setOrigin(TradeOrigin.get());
        return item;
    }

    /** 幂等重放必须是同一笔请求：账单 / 方式 / 金额 / 储值账户任一不同即拒绝，不能把别的账单的收款当成本次成功返回 */
    private static BillPaymentDO sameRequest(BillPaymentDO found, Long billId, String method, long amount, Long svAccountId) {
        if (!Objects.equals(found.getBillId(), billId) || !Objects.equals(found.getMethod(), method)
                || found.getAmount() != amount || !Objects.equals(found.getSvAccountId(), svAccountId)) {
            throw exception(IDEMPOTENCY_CONFLICT);
        }
        return found;
    }

}
