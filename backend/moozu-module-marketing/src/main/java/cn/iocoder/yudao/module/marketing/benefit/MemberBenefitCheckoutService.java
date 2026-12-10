package cn.iocoder.yudao.module.marketing.benefit;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponDO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponTemplateDO;
import cn.iocoder.yudao.module.marketing.framework.MarketingConfigKeys;
import cn.iocoder.yudao.module.marketing.service.MarketingTime;
import cn.iocoder.yudao.module.marketing.service.MktCouponService;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberPointsLedgerDO;
import cn.iocoder.yudao.module.member.framework.MemberBenefitConfigKeys;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillBenefitHandler;
import cn.iocoder.yudao.module.trade.service.bill.BillBenefitService;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.*;

/**
 * 结账时的会员权益抵扣（门店级，经交易模块扩展点 {@link BillBenefitService}）：
 * <ul>
 *     <li>次卡：抵扣一条酒水 / 服务明细（按明细名称匹配卡的次数池，次数 = 明细数量），抵扣额 = 明细金额（不超过应收）</li>
 *     <li>优惠券：立减或折扣（以当前应收为基数，门槛、最多抵扣、每单张数 marketing.coupon.maxPerBill）</li>
 *     <li>积分抵现：积分 × member.points.cashPerPoint，不超过应收 × member.points.maxRedeemBps</li>
 * </ul>
 * 权益必须属于本单绑定的会员。都在账单行锁内计算并与明细同一事务；取消结账 / 撤销时由下面的归还实现退回。
 */
@Service
public class MemberBenefitCheckoutService {

    private static final Set<String> CARD_ITEM_TYPES = Set.of(BillService.TYPE_PRODUCT, BillService.TYPE_SERVICE);

    @Resource
    private BillBenefitService billBenefitService;
    @Resource
    private RoomSessionMapper roomSessionMapper;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;
    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private MarketingTime marketingTime;

    // ==================== 次卡 ====================

    public BillItemDO redeemCard(Long sessionId, Long cardId, Long billItemId, String idempotencyKey) {
        Long memberId = sessionMember(sessionId);
        Long storeId = StoreContextHolder.getRequiredStoreId();
        String itemKey = "benefit:card:" + idempotencyKey;
        BrandMemberCardService.Match[] matched = new BrandMemberCardService.Match[1];
        BillItemDO[] target = new BillItemDO[1];
        return billBenefitService.applyBenefit(sessionId, BillBenefitService.TYPE_CARD, "次卡抵扣", "BILL_ITEM", billItemId, itemKey,
                new BillBenefitService.Benefit() {
                    @Override
                    public long amount(BillBenefitService.Context ctx) {
                        BillItemDO item = ctx.items().stream().filter(i -> i.getId().equals(billItemId)).findFirst()
                                .orElseThrow(() -> exception(BENEFIT_ITEM_INVALID, "不在本单"));
                        if (!CARD_ITEM_TYPES.contains(item.getItemType()) || ctx.isVoided(item.getId()) || item.getAmount() <= 0) {
                            throw exception(BENEFIT_ITEM_INVALID, item.getName());
                        }
                        if (ctx.activeBenefits(BillBenefitService.TYPE_CARD).stream()
                                .anyMatch(b -> billItemId.equals(b.getRefId()))) {
                            throw exception(BENEFIT_ITEM_DEDUCTED);
                        }
                        // 明细带商品 / 服务项目编号时优先按编号匹配，名称兼容
                        matched[0] = brandMemberCardService.match(cardId, memberId, storeId, item.getName(),
                                item.getRefType(), item.getRefId(), item.getQuantity(), ctx.nowUtc());
                        target[0] = item;
                        return Math.min(item.getAmount(), ctx.bill().getAmountDue());
                    }

                    @Override
                    public void consume(BillItemDO benefitItem, BillBenefitService.Context ctx) {
                        brandMemberCardService.redeemInTransaction(matched[0], target[0].getQuantity(), ctx.bill().getId(),
                                target[0].getId(), -benefitItem.getAmount(), storeId, redeemKey(benefitItem), ctx.nowUtc());
                    }
                });
    }

    // ==================== 优惠券 ====================

    public BillItemDO redeemCoupon(Long sessionId, Long couponId, String idempotencyKey) {
        Long memberId = sessionMember(sessionId);
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        MktCouponDO coupon = mktCouponService.validateCoupon(couponId);
        if (!Objects.equals(coupon.getMemberId(), memberId)) {
            throw exception(BENEFIT_NOT_MEMBER_ASSET);
        }
        MktCouponTemplateDO template = mktCouponService.validateTemplate(coupon.getTemplateId());
        int maxPerBill = moozuConfigService.getInt(MarketingConfigKeys.COUPON_MAX_PER_BILL);
        return billBenefitService.applyBenefit(sessionId, BillBenefitService.TYPE_COUPON, "优惠券：" + template.getName(),
                "COUPON", couponId, "benefit:coupon:" + idempotencyKey, new BillBenefitService.Benefit() {
                    @Override
                    public long amount(BillBenefitService.Context ctx) {
                        if (ctx.activeBenefits(BillBenefitService.TYPE_COUPON).size() >= maxPerBill) {
                            throw exception(COUPON_PER_BILL_LIMIT, maxPerBill);
                        }
                        // 锁内重读券状态（并发核销同一张券时，后到的在这里或条件更新处失败）
                        MktCouponDO fresh = mktCouponService.validateCoupon(couponId);
                        return mktCouponService.discountFor(fresh, store.getId(), store.getCurrency(),
                                ctx.bill().getAmountDue(), ctx.nowUtc());
                    }

                    @Override
                    public void consume(BillItemDO benefitItem, BillBenefitService.Context ctx) {
                        mktCouponService.useInTransaction(couponId, ctx.bill().getId(), store.getId(),
                                -benefitItem.getAmount(), ctx.nowUtc());
                    }
                });
    }

    // ==================== 积分抵现 ====================

    public BillItemDO redeemPoints(Long sessionId, long points, String idempotencyKey) {
        if (points <= 0) {
            throw exception(cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.POINTS_INVALID);
        }
        Long memberId = sessionMember(sessionId);
        Long storeId = StoreContextHolder.getRequiredStoreId();
        long cashPerPoint = moozuConfigService.getLong(MemberBenefitConfigKeys.POINTS_CASH_PER_POINT);
        long maxBps = moozuConfigService.getLong(MemberBenefitConfigKeys.POINTS_MAX_REDEEM_BPS);
        long amount = Math.multiplyExact(points, cashPerPoint);
        return billBenefitService.applyBenefit(sessionId, BillBenefitService.TYPE_POINTS, "积分抵现（" + points + " 积分）",
                "POINTS", null, "benefit:points:" + idempotencyKey, new BillBenefitService.Benefit() {
                    @Override
                    public long amount(BillBenefitService.Context ctx) {
                        long cap = Math.multiplyExact(ctx.bill().getAmountDue(), maxBps) / 10000;
                        if (amount > cap) {
                            throw exception(BENEFIT_POINTS_EXCEED, cap);
                        }
                        return amount;
                    }

                    @Override
                    public void consume(BillItemDO benefitItem, BillBenefitService.Context ctx) {
                        brandMemberPointsService.useInTransaction(memberId, points, BrandMemberPointsLedgerDO.REDEEM, "BILL",
                                ctx.bill().getId(), storeId, "积分抵现 " + amount, redeemKey(benefitItem),
                                marketingTime.brandToday(), ctx.nowUtc());
                    }
                });
    }

    // ==================== 撤销 ====================

    public BillItemDO revoke(Long benefitItemId) {
        return billBenefitService.revoke(benefitItemId);
    }

    static String redeemKey(BillItemDO benefitItem) {
        return "redeem:" + benefitItem.getIdempotencyKey();
    }

    static String releaseKey(BillItemDO benefitItem) {
        return "release:" + benefitItem.getIdempotencyKey();
    }

    private Long sessionMember(Long sessionId) {
        RoomSessionDO session = roomSessionMapper.selectById(sessionId);
        if (session == null || session.getMemberId() == null) {
            throw exception(BENEFIT_NO_MEMBER);
        }
        return session.getMemberId();
    }

    // ==================== 归还（取消结账 / 撤销抵扣时由交易模块回调，同一事务） ====================

    @org.springframework.stereotype.Component
    public static class CardBenefitHandler implements BillBenefitHandler {
        @Resource
        private BrandMemberCardService brandMemberCardService;
        @Resource
        private MarketingTime marketingTime;

        @Override
        public String benefitType() {
            return BillBenefitService.TYPE_CARD;
        }

        @Override
        public void release(BillItemDO benefitItem) {
            brandMemberCardService.releaseInTransaction(redeemKey(benefitItem), releaseKey(benefitItem),
                    StoreContextHolder.getStoreId(), marketingTime.nowUtc());
        }
    }

    @org.springframework.stereotype.Component
    public static class CouponBenefitHandler implements BillBenefitHandler {
        @Resource
        private MktCouponService mktCouponService;

        @Override
        public String benefitType() {
            return BillBenefitService.TYPE_COUPON;
        }

        @Override
        public void release(BillItemDO benefitItem) {
            mktCouponService.releaseInTransaction(benefitItem.getRefId(), benefitItem.getBillId());
        }
    }

    @org.springframework.stereotype.Component
    public static class PointsBenefitHandler implements BillBenefitHandler {
        @Resource
        private BrandMemberPointsService brandMemberPointsService;
        @Resource
        private MarketingTime marketingTime;

        @Override
        public String benefitType() {
            return BillBenefitService.TYPE_POINTS;
        }

        @Override
        public void release(BillItemDO benefitItem) {
            brandMemberPointsService.releaseInTransaction(redeemKey(benefitItem), releaseKey(benefitItem),
                    StoreContextHolder.getStoreId(), marketingTime.brandToday(), marketingTime.nowUtc());
        }
    }

}
