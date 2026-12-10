package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.rule.RoomPricingService;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.fee.RoomFeeCalculator;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 账单：明细只追加；结账时冻结应收；收款条件原子累加防超付；储值扣款与收款同一事务。门店级。
 */
@Service
public class BillService {

    public static final String TYPE_ROOM_FEE = "ROOM_FEE";
    public static final String TYPE_PRODUCT = "PRODUCT";
    public static final String TYPE_SERVICE = "SERVICE";
    public static final String TYPE_ADJUST = "ADJUST";
    public static final String TYPE_VOID = "VOID";
    public static final String TYPE_DISCOUNT = "DISCOUNT";
    public static final String TYPE_MIN_CHARGE = "MIN_CHARGE";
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
    private TradeClock clock;

    // ==================== 明细 ====================

    /** 加明细（幂等）。ADJUST 可为负数（折扣），其余单价必须 ≥ 0 */
    public BillItemDO addItem(Long sessionId, String itemType, String name, int quantity, long unitPrice,
                              String idempotencyKey) {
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
                return insertItem(bill.getId(), itemType, name, quantity, unitPrice, null, idempotencyKey);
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
            long settleMark = nowUtc.toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
            String keyPrefix = "settle:" + bill.getId() + ":" + settleMark + ":";
            List<RoomOccupancyDO> segments = occupancyMapper.selectListBySessions(sessionIds);
            StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
            if (store.getRoomPricingRuleId() != null) {
                // 规则引擎计价：时段、日期类型、赠送、折扣、低消；账单存规则版本和计价过程
                long goods = goodsAmount(billGroupIds(sessionIds));
                RoomPricingService.Result priced = roomPricingService.price(store, segments, nowUtc, goods);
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
            }
        });
        return billMapper.selectById(bill.getId());
    }

    /** 取消结账：未收款时回到消费中；本次追加的房费写冲销行 */
    public void cancelSettle(Long billId) {
        BillDO bill = billMapper.selectById(billId);
        if (bill == null) {
            throw exception(BILL_NOT_EXISTS);
        }
        transactionTemplate.executeWithoutResult(status -> {
            if (billMapper.cancelSettle(billId) != 1) {
                throw exception(bill.getPaidAmount() > 0 ? BILL_HAS_PAYMENT : BILL_NOT_SETTLING);
            }
            sessionMapper.updateStatus(bill.getSessionId(), RoomSessionService.SETTLING, RoomSessionService.OPEN);
            Set<Long> voided = itemMapper.selectListByBillIds(List.of(billId)).stream()
                    .map(BillItemDO::getReversesItemId).filter(Objects::nonNull).collect(Collectors.toSet());
            for (BillItemDO item : itemMapper.selectListByBillIds(List.of(billId))) {
                if (SETTLE_TYPES.contains(item.getItemType()) && !voided.contains(item.getId())) {
                    billMapper.nextItemSeq(billId);
                    insertItem(billId, TYPE_VOID, "取消结账冲销：" + item.getName(), -1, item.getUnitPrice(),
                            item.getId(), "void-settle:" + item.getId());
                }
            }
        });
    }

    /**
     * 收款（幂等）。多人 AA 并发付款时，超出未付金额的请求失败；储值扣款与收款同一事务，任一失败全部回滚。
     */
    public BillPaymentDO pay(Long billId, String method, long amount, Long svAccountId, String idempotencyKey) {
        if (!PAY_CASH.equals(method) && !PAY_STORED_VALUE.equals(method)) {
            throw exception(PAY_METHOD_INVALID, method);
        }
        if (amount <= 0) {
            throw exception(AMOUNT_INVALID);
        }
        BillPaymentDO existing = paymentMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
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
                if (PAY_STORED_VALUE.equals(method)) {
                    if (svAccountId == null) {
                        throw exception(SV_ACCOUNT_NOT_EXISTS);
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
                paymentMapper.insert(payment);
                if (billMapper.markPaidIfFull(billId, nowUtc) == 1) {
                    closeSessions(bill.getSessionId(), nowUtc);
                }
                return payment;
            });
        } catch (DuplicateKeyException e) {
            BillPaymentDO winner = paymentMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return winner;
            }
            throw exception(IDEMPOTENCY_CONFLICT);
        }
    }

    // ==================== 查询 ====================

    public BillDO getBillBySession(Long sessionId) {
        return billMapper.selectBySessionId(sessionId);
    }

    public List<BillItemDO> getItems(Long sessionId) {
        return itemMapper.selectListByBillIds(billGroupIds(sessionGroup(sessionId)));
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
                RoomPricingService.Result priced = roomPricingService.price(store, segments, nowUtc, goodsAmount(billIds));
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
        List<BillItemDO> items = itemMapper.selectListByBillIds(billIds);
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
        occupancyMapper.closeAllActive(group, nowUtc);
        sessionMapper.closeWithMerged(sessionId, nowUtc);
    }

    /** 调用方必须已对账单头做过占号更新（nextItemSeq / nextItemSeqIfOpen） */
    private BillItemDO insertItem(Long billId, String type, String name, int quantity, long unitPrice,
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
        itemMapper.insert(item);
        return item;
    }

}
