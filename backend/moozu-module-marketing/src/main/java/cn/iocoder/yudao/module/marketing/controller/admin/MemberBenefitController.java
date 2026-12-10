package cn.iocoder.yudao.module.marketing.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.marketing.benefit.MemberBenefitCheckoutService;
import cn.iocoder.yudao.module.marketing.benefit.MemberCardSaleService;
import cn.iocoder.yudao.module.marketing.benefit.MemberPointsExchangeService;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponDO;
import cn.iocoder.yudao.module.marketing.service.MarketingTime;
import cn.iocoder.yudao.module.marketing.service.MktCouponService;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberCardDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberPointsLedgerDO;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.platform.api.entitlement.FundOperation;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 会员权益结算（门店级，需 store-id）：售卡 / 退卡、结账时用次卡 / 券 / 积分抵扣（账单须在结账中且未收款）、撤销抵扣、积分兑换。
 * 写操作都带 idempotencyKey（客户端生成，重试复用）。
 */
@Tag(name = "管理后台 - 会员权益结算（次卡 / 券 / 积分）")
@RestController
@RequestMapping("/member/benefit")
@Validated
@StoreRequired
public class MemberBenefitController {

    @Resource
    private MemberCardSaleService memberCardSaleService;
    @Resource
    private MemberBenefitCheckoutService memberBenefitCheckoutService;
    @Resource
    private MemberPointsExchangeService memberPointsExchangeService;
    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;
    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private RoomSessionMapper roomSessionMapper;
    @Resource
    private MarketingTime marketingTime;

    @Data
    public static class SellReq {
        @NotNull private Long memberId;
        @NotNull private Long cardTypeId;
        /** CASH / STORED_VALUE / 支付扩展点登记的方式（售价为 0 时可空） */
        private String payMethod;
        /** STORED_VALUE 时为储值账户编号；外部支付为支付单号 */
        @Size(max = 64) private String payRef;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class RefundReq {
        @NotNull private Long cardId;
        @NotNull @Min(0) private Long refundAmount;
        /** CASH / STORED_VALUE */
        @NotBlank private String refundMethod;
        @Size(max = 200) private String reason;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class RedeemCardReq {
        @NotNull private Long sessionId;
        @NotNull private Long cardId;
        @NotNull private Long billItemId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class RedeemCouponReq {
        @NotNull private Long sessionId;
        @NotNull private Long couponId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class RedeemPointsReq {
        @NotNull private Long sessionId;
        @NotNull @Min(1) private Long points;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class RevokeReq {
        @NotNull private Long benefitItemId;
    }

    @Data
    public static class ExchangeCouponReq {
        @NotNull private Long memberId;
        @NotNull private Long templateId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class ExchangeGiftReq {
        @NotNull private Long memberId;
        @NotNull @Min(1) private Long points;
        @NotBlank @Size(max = 100) private String giftName;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class Options {
        private Long memberId;
        private List<BrandMemberCardService.CardDetail> cards;
        private List<MktCouponDO> coupons;
        private BrandMemberPointsService.Summary points;
    }

    @PostMapping("/card/sell")
    @FundOperation
    @Operation(summary = "售卡：收款（现金登记 / 储值扣款 / 支付扩展点）与生成卡同一事务，幂等")
    @PreAuthorize("@ss.hasPermission('member:card:sell')")
    public CommonResult<BrandMemberCardDO> sell(@Valid @RequestBody SellReq req) {
        return success(memberCardSaleService.sell(req.getMemberId(), req.getCardTypeId(), req.getPayMethod(), req.getPayRef(),
                req.getIdempotencyKey()));
    }

    @PostMapping("/card/refund")
    @FundOperation
    @Operation(summary = "退卡：次数清零（与核销互斥）+ 退款（现金登记 / 退回储值本金），金额不超过实收，幂等")
    @PreAuthorize("@ss.hasPermission('member:card:refund')")
    public CommonResult<BrandMemberCardDO> refund(@Valid @RequestBody RefundReq req) {
        return success(memberCardSaleService.refund(req.getCardId(), req.getRefundAmount(), req.getRefundMethod(), req.getReason(),
                req.getIdempotencyKey()));
    }

    @GetMapping("/options")
    @Operation(summary = "结账可用权益：本单会员的可用卡、未使用的券、积分")
    @PreAuthorize("@ss.hasPermission('member:card:query')")
    public CommonResult<Options> options(@RequestParam("sessionId") Long sessionId) {
        Options o = new Options();
        RoomSessionDO session = roomSessionMapper.selectById(sessionId);
        if (session == null || session.getMemberId() == null) {
            return success(o);
        }
        Long memberId = session.getMemberId();
        Long storeId = StoreContextHolder.getRequiredStoreId();
        LocalDateTime now = marketingTime.nowUtc();
        o.setMemberId(memberId);
        o.setCards(brandMemberCardService.listByMember(memberId).stream().filter(d -> BrandMemberCardDO.ACTIVE.equals(d.getCard().getStatus())
                && d.getCard().getExpiresAtUtc().isAfter(now)
                && BrandMemberCardService.storeAllowed(d.getCard().getStoreIds(), storeId)).toList());
        o.setCoupons(mktCouponService.listByMember(memberId).stream().filter(c -> MktCouponDO.UNUSED.equals(c.getStatus())
                && c.getExpiresAtUtc().isAfter(now)).toList());
        o.setPoints(brandMemberPointsService.summary(memberId, marketingTime.brandToday()));
        return success(o);
    }

    @PostMapping("/redeem-card")
    @FundOperation
    @Operation(summary = "结账核销次卡：抵扣一条酒水 / 服务明细（次数 = 明细数量），写 CARD 负数明细")
    @PreAuthorize("@ss.hasPermission('member:card:redeem')")
    public CommonResult<BillItemDO> redeemCard(@Valid @RequestBody RedeemCardReq req) {
        return success(memberBenefitCheckoutService.redeemCard(req.getSessionId(), req.getCardId(), req.getBillItemId(),
                req.getIdempotencyKey()));
    }

    @PostMapping("/redeem-coupon")
    @FundOperation
    @Operation(summary = "结账核销优惠券：写 COUPON 折扣明细（每单张数受 marketing.coupon.maxPerBill 限制）")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:redeem')")
    public CommonResult<BillItemDO> redeemCoupon(@Valid @RequestBody RedeemCouponReq req) {
        return success(memberBenefitCheckoutService.redeemCoupon(req.getSessionId(), req.getCouponId(), req.getIdempotencyKey()));
    }

    @PostMapping("/redeem-points")
    @FundOperation
    @Operation(summary = "结账积分抵现：写 POINTS 明细（比例 member.points.cashPerPoint，上限 member.points.maxRedeemBps）")
    @PreAuthorize("@ss.hasPermission('member:points:redeem')")
    public CommonResult<BillItemDO> redeemPoints(@Valid @RequestBody RedeemPointsReq req) {
        return success(memberBenefitCheckoutService.redeemPoints(req.getSessionId(), req.getPoints(), req.getIdempotencyKey()));
    }

    @PostMapping("/revoke")
    @FundOperation
    @Operation(summary = "撤销一条权益抵扣（结账中、未收款）：冲销 + 应收加回 + 归还次数 / 券 / 积分")
    @PreAuthorize("@ss.hasPermission('member:benefit:revoke')")
    public CommonResult<BillItemDO> revoke(@Valid @RequestBody RevokeReq req) {
        return success(memberBenefitCheckoutService.revoke(req.getBenefitItemId()));
    }

    @PostMapping("/points/exchange-coupon")
    @Operation(summary = "积分兑券（扣积分与发券同一事务，幂等）")
    @PreAuthorize("@ss.hasPermission('member:points:update')")
    public CommonResult<MktCouponDO> exchangeCoupon(@Valid @RequestBody ExchangeCouponReq req) {
        return success(memberPointsExchangeService.exchangeCoupon(req.getMemberId(), req.getTemplateId(), req.getIdempotencyKey()));
    }

    @PostMapping("/points/exchange-gift")
    @Operation(summary = "积分兑礼品（只扣积分写流水，礼品线下发放，幂等）")
    @PreAuthorize("@ss.hasPermission('member:points:update')")
    public CommonResult<BrandMemberPointsLedgerDO> exchangeGift(@Valid @RequestBody ExchangeGiftReq req) {
        return success(memberPointsExchangeService.exchangeGift(req.getMemberId(), req.getPoints(), req.getGiftName(),
                req.getIdempotencyKey()));
    }

}
