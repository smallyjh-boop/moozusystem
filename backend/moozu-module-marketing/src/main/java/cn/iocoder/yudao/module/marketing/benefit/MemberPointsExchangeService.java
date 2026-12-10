package cn.iocoder.yudao.module.marketing.benefit;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponDO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponTemplateDO;
import cn.iocoder.yudao.module.marketing.service.MarketingTime;
import cn.iocoder.yudao.module.marketing.service.MktCouponService;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberPointsLedgerDO;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.COUPON_NOT_EXCHANGEABLE;
import static cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.POINTS_INVALID;

/**
 * 积分兑换：兑券（扣积分与发券同一事务，配额 / 限领不满足整体回滚）、兑礼品（只扣积分写流水，礼品线下发放）。幂等。
 */
@Service
public class MemberPointsExchangeService {

    @Resource
    private BrandMemberPointsService brandMemberPointsService;
    @Resource
    private BrandMemberService memberService;
    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private MarketingTime marketingTime;

    public MktCouponDO exchangeCoupon(Long memberId, Long templateId, String idempotencyKey) {
        MktCouponTemplateDO t = mktCouponService.validateTemplate(templateId);
        if (t.getExchangePoints() <= 0) {
            throw exception(COUPON_NOT_EXCHANGEABLE);
        }
        memberService.validateMember(memberId);
        LocalDateTime nowUtc = marketingTime.nowUtc();
        String key = "exchange:" + idempotencyKey;
        try {
            return transactionTemplate.execute(s -> {
                MktCouponDO coupon = mktCouponService.issueInTransaction(t, memberId, MktCouponService.SOURCE_POINTS, null,
                        key, nowUtc);
                brandMemberPointsService.useInTransaction(memberId, t.getExchangePoints(), BrandMemberPointsLedgerDO.EXCHANGE,
                        "COUPON", coupon.getId(), StoreContextHolder.getStoreId(), "兑换券：" + t.getName(), key,
                        marketingTime.brandToday(), nowUtc);
                return coupon;
            });
        } catch (DuplicateKeyException e) {
            return mktCouponService.validateCouponByKey(key);
        }
    }

    public BrandMemberPointsLedgerDO exchangeGift(Long memberId, long points, String giftName, String idempotencyKey) {
        if (points <= 0 || StrUtil.isBlank(giftName)) {
            throw exception(POINTS_INVALID);
        }
        memberService.validateMember(memberId);
        LocalDateTime nowUtc = marketingTime.nowUtc();
        String key = "gift:" + idempotencyKey;
        try {
            return transactionTemplate.execute(s -> brandMemberPointsService.useInTransaction(memberId, points,
                    BrandMemberPointsLedgerDO.EXCHANGE, "GIFT", null, StoreContextHolder.getStoreId(),
                    "兑换礼品：" + StrUtil.maxLength(giftName.trim(), 100), key, marketingTime.brandToday(), nowUtc));
        } catch (DuplicateKeyException e) {
            return brandMemberPointsService.getLedgerByKey(key);
        }
    }

}
