package cn.iocoder.yudao.module.marketing.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 营销 / 会员权益结算错误码，区间 1-112-050-000 ~ 1-112-999-999（1-112-000-000 ~ 1-112-049-999 为会员补全，见 MemberBenefitErrorCodes）。
 */
public interface MarketingErrorCodes {

    // ========== 权益结算 1-112-050 ==========
    ErrorCode BENEFIT_NO_MEMBER = new ErrorCode(1_112_050_000, "本单未绑定会员，不能使用会员权益");
    ErrorCode BENEFIT_ITEM_INVALID = new ErrorCode(1_112_050_001, "明细不能用次卡抵扣：{}");
    ErrorCode BENEFIT_ITEM_DEDUCTED = new ErrorCode(1_112_050_002, "该明细已用次卡抵扣");
    ErrorCode BENEFIT_POINTS_EXCEED = new ErrorCode(1_112_050_003, "积分抵现超过上限（最多抵 {}）");
    ErrorCode BENEFIT_NOT_MEMBER_ASSET = new ErrorCode(1_112_050_004, "该权益不属于本单绑定的会员");
    ErrorCode SV_ACCOUNT_NOT_MEMBER = new ErrorCode(1_112_050_005, "储值账户不属于该会员");

    // ========== 优惠券 1-112-051 ==========
    ErrorCode COUPON_TEMPLATE_NOT_EXISTS = new ErrorCode(1_112_051_000, "券模板不存在");
    ErrorCode COUPON_TEMPLATE_INVALID = new ErrorCode(1_112_051_001, "券模板配置不合法：{}");
    ErrorCode COUPON_TEMPLATE_CODE_EXISTS = new ErrorCode(1_112_051_002, "券模板编码已存在");
    ErrorCode COUPON_QUOTA_EXHAUSTED = new ErrorCode(1_112_051_003, "券已发完或模板已停用");
    ErrorCode COUPON_MEMBER_LIMIT = new ErrorCode(1_112_051_004, "已达到每人限领数量");
    ErrorCode COUPON_NOT_CLAIMABLE = new ErrorCode(1_112_051_005, "该券不允许自行领取");
    ErrorCode COUPON_NOT_EXISTS = new ErrorCode(1_112_051_006, "券不存在");
    ErrorCode COUPON_NOT_USABLE = new ErrorCode(1_112_051_007, "券不可用（{}）");
    ErrorCode COUPON_MIN_SPEND = new ErrorCode(1_112_051_008, "未达到使用门槛（满 {} 可用）");
    ErrorCode COUPON_STORE_DENIED = new ErrorCode(1_112_051_009, "该券不适用于本门店");
    ErrorCode COUPON_PER_BILL_LIMIT = new ErrorCode(1_112_051_010, "每单最多使用 {} 张券");
    ErrorCode COUPON_NOT_EXCHANGEABLE = new ErrorCode(1_112_051_011, "该券不能用积分兑换");
    ErrorCode COUPON_CURRENCY_MISMATCH = new ErrorCode(1_112_051_012, "券币种与门店币种不一致");
    ErrorCode COUPON_STATUS_INVALID = new ErrorCode(1_112_051_013, "券状态不合法：{}");

    // ========== 人群 / 活动 / 触达 1-112-052 ==========
    ErrorCode SEGMENT_NOT_EXISTS = new ErrorCode(1_112_052_000, "人群不存在");
    ErrorCode SEGMENT_INVALID = new ErrorCode(1_112_052_001, "人群条件不合法：{}");
    ErrorCode CAMPAIGN_NOT_EXISTS = new ErrorCode(1_112_052_010, "活动不存在");
    ErrorCode CAMPAIGN_INVALID = new ErrorCode(1_112_052_011, "活动配置不合法：{}");
    ErrorCode CAMPAIGN_STATUS = new ErrorCode(1_112_052_012, "活动状态不允许该操作（当前 {}）");
    ErrorCode CHANNEL_INVALID = new ErrorCode(1_112_052_020, "触达通道不合法：{}");
    ErrorCode RECHARGE_INVALID = new ErrorCode(1_112_052_030, "充值金额不合法");

}
