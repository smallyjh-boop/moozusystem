package cn.iocoder.yudao.module.platform.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 平台运营模块错误码，区间 1-130-000-000 ~ 1-130-999-999
 */
public interface PlatformErrorCodes {

    // ===== 权益 1_130_000_xxx =====
    ErrorCode FEATURE_NOT_ENABLED = new ErrorCode(1_130_000_001, "当前套餐未开通功能：{}");
    ErrorCode QUOTA_EXCEEDED = new ErrorCode(1_130_000_002, "超出订阅配额：{}（配额 {}）");
    ErrorCode SUBSCRIPTION_REQUIRED = new ErrorCode(1_130_000_003, "品牌尚未开通订阅");
    ErrorCode SUBSCRIPTION_READONLY = new ErrorCode(1_130_000_004, "订阅已到期且超过宽限期，当前为只读，请续费后恢复");
    ErrorCode FEATURE_KEY_INVALID = new ErrorCode(1_130_000_005, "功能键未登记：{}");
    ErrorCode PLATFORM_ONLY = new ErrorCode(1_130_000_006, "仅平台可用");

    // ===== 套餐与订阅 1_130_001_xxx =====
    ErrorCode PLAN_NOT_EXISTS = new ErrorCode(1_130_001_000, "套餐不存在");
    ErrorCode PLAN_CODE_DUPLICATE = new ErrorCode(1_130_001_001, "套餐编码已存在");
    ErrorCode SUBSCRIPTION_NOT_EXISTS = new ErrorCode(1_130_001_002, "订阅不存在");
    ErrorCode SUBSCRIPTION_EXISTS = new ErrorCode(1_130_001_003, "该品牌已有订阅");
    ErrorCode BRAND_NOT_EXISTS = new ErrorCode(1_130_001_004, "品牌不存在");
    ErrorCode BILLING_CYCLE_INVALID = new ErrorCode(1_130_001_005, "计费周期不合法：{}");
    ErrorCode BILL_NOT_EXISTS = new ErrorCode(1_130_001_006, "账单不存在");
    ErrorCode BILL_NOT_UNPAID = new ErrorCode(1_130_001_007, "账单不是待付状态");
    ErrorCode BILL_NOT_NEXT_PERIOD = new ErrorCode(1_130_001_008, "只能支付紧接当前已付期的那张账单");
    ErrorCode QUOTA_BELOW_USAGE = new ErrorCode(1_130_001_009, "门店配额不能小于已有门店数（{}）");

    // ===== 代理商 1_130_002_xxx =====
    ErrorCode AGENT_NOT_EXISTS = new ErrorCode(1_130_002_000, "代理商不存在");
    ErrorCode AGENT_CODE_DUPLICATE = new ErrorCode(1_130_002_001, "代理商编码已存在");
    ErrorCode AGENT_USER_NOT_BOUND = new ErrorCode(1_130_002_002, "当前账号不是代理商账号");
    ErrorCode AGENT_BRAND_FORBIDDEN = new ErrorCode(1_130_002_003, "该品牌不在您的名下");
    ErrorCode AGENT_NO_IMPLEMENT = new ErrorCode(1_130_002_004, "代理商没有实施权限");

    // ===== 代登录 1_130_003_xxx =====
    ErrorCode IMPERSONATION_NOT_EXISTS = new ErrorCode(1_130_003_000, "代登录申请不存在");
    ErrorCode IMPERSONATION_STATUS_INVALID = new ErrorCode(1_130_003_001, "代登录申请状态不允许此操作：{}");
    ErrorCode IMPERSONATION_APPROVER_INVALID = new ErrorCode(1_130_003_002, "该申请需要{}授权");
    ErrorCode IMPERSONATION_EXPIRED = new ErrorCode(1_130_003_003, "代登录已结束或已过期");
    ErrorCode IMPERSONATION_DENIED = new ErrorCode(1_130_003_004, "代登录排障禁止此操作：{}");
    ErrorCode IMPERSONATION_SELF_APPROVE = new ErrorCode(1_130_003_005, "申请人不能审批自己的申请");
    ErrorCode IMPERSONATION_TARGET_INVALID = new ErrorCode(1_130_003_006, "品牌没有可代登录的管理员账号");

}
