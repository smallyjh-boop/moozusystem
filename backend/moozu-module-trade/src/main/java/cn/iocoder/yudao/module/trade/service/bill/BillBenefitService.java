package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillBenefitMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 账单权益抵扣（扩展点，供营销 / 会员权益模块用；交易不依赖它们）：次卡（CARD）、优惠券（COUPON）、积分抵现（POINTS）。
 * <ul>
 *     <li>只在"结账中、尚未收款"时抵扣：先条件更新账单头（占号 + 行锁，与收款、取消结账、其他抵扣互斥），
 *     再在锁内算抵扣金额（调用方回调，看得到最新应收与明细）→ 应收条件扣减（不扣成负数）→ 追加负数明细 →
 *     调用方回调扣次数 / 核销券 / 扣积分（同一事务，任何一步失败整体回滚）</li>
 *     <li>抵扣到应收为 0 时直接结清（与收款结清同样触发关闭会话、到店统计、结清扩展点）</li>
 *     <li>撤销：写冲销行（每条权益明细只能冲销一次，唯一索引兜底）、应收加回、按类型调用 {@link BillBenefitHandler} 归还；
 *     取消结账时 BillService 也会冲销全部未冲销的权益明细并归还</li>
 *     <li>幂等：权益明细幂等键唯一，重放返回已有明细</li>
 * </ul>
 * 对账不受影响：明细合计 = 应收 = 收款合计。
 */
@Service
public class BillBenefitService {

    public static final String TYPE_CARD = "CARD";
    public static final String TYPE_COUPON = "COUPON";
    public static final String TYPE_POINTS = "POINTS";
    public static final Set<String> BENEFIT_TYPES = Set.of(TYPE_CARD, TYPE_COUPON, TYPE_POINTS);

    @Resource
    private BillMapper billMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private BillBenefitMapper billBenefitMapper;
    @Resource
    private BillService billService;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private TradeClock clock;
    @Resource
    private ObjectProvider<BillBenefitHandler> benefitHandlers;

    /** 锁内看到的账单：账单头（最新应收）+ 本单及并入会话的全部明细 */
    public record Context(BillDO bill, List<BillItemDO> items, LocalDateTime nowUtc) {

        /** 某类型尚未被冲销的权益明细 */
        public List<BillItemDO> activeBenefits(String type) {
            Set<Long> reversed = items.stream().map(BillItemDO::getReversesItemId).filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            return items.stream().filter(i -> type.equals(i.getItemType()) && !reversed.contains(i.getId())).toList();
        }

        /** 明细是否已被冲销 */
        public boolean isVoided(Long itemId) {
            return items.stream().anyMatch(i -> itemId.equals(i.getReversesItemId()));
        }
    }

    /** 调用方提供的抵扣逻辑 */
    public interface Benefit {

        /** 在锁内计算抵扣金额（> 0，且不超过当前应收）；不可用时抛业务异常 */
        long amount(Context ctx);

        /** 明细已写入后、同一事务内扣减权益（次数 / 券 / 积分）；失败抛异常整体回滚 */
        void consume(BillItemDO benefitItem, Context ctx);
    }

    /**
     * 抵扣：写一条负数权益明细。
     *
     * @param refType / refId 关联对象（如 COUPON + 券编号、BILL_ITEM + 被抵扣的明细）
     */
    public BillItemDO applyBenefit(Long sessionId, String type, String name, String refType, Long refId,
                            String idempotencyKey, Benefit benefit) {
        if (!BENEFIT_TYPES.contains(type)) {
            throw exception(ITEM_TYPE_INVALID, type);
        }
        BillItemDO existing = itemMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        BillDO bill = billService.getBillBySession(sessionId);
        if (bill == null) {
            throw exception(BILL_NOT_EXISTS);
        }
        try {
            BillItemDO applied = transactionTemplate.execute(status -> {
                billService.undoAutoPayments(bill); // 自动抵上的预订定金先撤回：先算权益、再抵定金
                if (billBenefitMapper.lockForBenefit(bill.getId()) != 1) {
                    throw exception(BILL_NOT_SETTLING);
                }
                Context ctx = context(bill.getId(), sessionId);
                long amount = benefit.amount(ctx);
                if (amount <= 0 || billBenefitMapper.subtractDue(bill.getId(), amount) != 1) {
                    throw exception(AMOUNT_INVALID);
                }
                BillItemDO item = insertItem(ctx.bill(), type, name, -amount, null, refType, refId, idempotencyKey, ctx.nowUtc());
                benefit.consume(item, ctx);
                billService.completeIfFullyPaidInTransaction(bill.getId(), ctx.nowUtc());
                return item;
            });
            billService.applyAutoPayments(billMapper.selectById(bill.getId()));
            return applied;
        } catch (DuplicateKeyException e) {
            BillItemDO winner = itemMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return winner;
            }
            throw e;
        }
    }

    /** 撤销一条权益明细（结账中、未收款）：冲销行 + 应收加回 + 归还权益 */
    public BillItemDO revoke(Long benefitItemId) {
        BillItemDO item = itemMapper.selectById(benefitItemId);
        if (item == null) {
            throw exception(ITEM_NOT_EXISTS);
        }
        if (!BENEFIT_TYPES.contains(item.getItemType())) {
            throw exception(ITEM_TYPE_INVALID, item.getItemType());
        }
        String key = "void-benefit:" + item.getId();
        BillItemDO existing = itemMapper.selectByIdempotencyKey(key);
        if (existing != null) {
            return existing;
        }
        try {
            BillItemDO revoked = transactionTemplate.execute(status -> {
                billService.undoAutoPayments(billMapper.selectById(item.getBillId()));
                if (billBenefitMapper.lockForBenefit(item.getBillId()) != 1) {
                    throw exception(BILL_NOT_SETTLING);
                }
                if (billBenefitMapper.addDue(item.getBillId(), -item.getAmount()) != 1) {
                    throw exception(BILL_NOT_SETTLING);
                }
                LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
                BillDO bill = billMapper.selectById(item.getBillId());
                BillItemDO voidItem = insertItem(bill, BillService.TYPE_VOID, "撤销：" + item.getName(), -item.getAmount(),
                        item.getId(), item.getRefType(), item.getRefId(), key, nowUtc);
                releaseInTransaction(item);
                return voidItem;
            });
            billService.applyAutoPayments(billMapper.selectById(item.getBillId()));
            return revoked;
        } catch (DuplicateKeyException e) {
            BillItemDO byKey = itemMapper.selectByIdempotencyKey(key);
            if (byKey != null) {
                return byKey;
            }
            throw exception(ITEM_ALREADY_VOIDED);
        }
    }

    /** 归还权益（调用方事务内）：取消结账冲销权益明细时由 BillService 调用 */
    void releaseInTransaction(BillItemDO benefitItem) {
        benefitHandlers.orderedStream().filter(h -> h.benefitType().equals(benefitItem.getItemType()))
                .forEach(h -> h.release(benefitItem));
    }

    public static boolean isBenefit(String itemType) {
        return BENEFIT_TYPES.contains(itemType);
    }

    private Context context(Long billId, Long sessionId) {
        return new Context(billMapper.selectById(billId), billService.getItems(sessionId),
                BusinessDayUtils.utc(clock.now()));
    }

    /** 调用方已占号（lockForBenefit 使 item_seq + 1） */
    private BillItemDO insertItem(BillDO bill, String type, String name, long amount, Long reversesItemId,
                                  String refType, Long refId, String idempotencyKey, LocalDateTime nowUtc) {
        BillItemDO item = new BillItemDO();
        item.setBillId(bill.getId());
        item.setSeq(bill.getItemSeq());
        item.setItemType(type);
        item.setName(name);
        item.setQuantity(1);
        item.setUnitPrice(amount);
        item.setAmount(amount);
        item.setReversesItemId(reversesItemId);
        item.setRefType(refType);
        item.setRefId(refId);
        item.setBusinessDate(bill.getBusinessDate());
        item.setIdempotencyKey(idempotencyKey);
        item.setCreatedAtUtc(nowUtc);
        item.setOrigin(TradeOrigin.get());
        itemMapper.insert(item);
        return item;
    }

}
