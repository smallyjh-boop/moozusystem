package cn.iocoder.yudao.module.member.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 会员模块错误码，区间 1-106-000-000 ~ 1-106-999-999
 */
public interface MemberErrorCodes {

    ErrorCode MEMBER_NOT_EXISTS = new ErrorCode(1_106_000_000, "会员不存在");
    ErrorCode MEMBER_DISABLED = new ErrorCode(1_106_000_001, "会员已停用");
    ErrorCode MEMBER_BIRTHDAY_INVALID = new ErrorCode(1_106_000_002, "生日格式不正确，应为 MM-DD");
    ErrorCode MEMBER_SOURCE_INVALID = new ErrorCode(1_106_000_003, "会员来源不合法：{}");
    ErrorCode MEMBER_GENDER_INVALID = new ErrorCode(1_106_000_004, "性别不合法：{}");
    ErrorCode MEMBER_STATUS_INVALID = new ErrorCode(1_106_000_005, "会员状态不合法：{}");
    ErrorCode MEMBER_LEVEL_NOT_EXISTS = new ErrorCode(1_106_001_000, "会员等级不存在：{}");
    ErrorCode MEMBER_LEVEL_INVALID = new ErrorCode(1_106_001_001, "会员等级配置不合法：{}");
    ErrorCode MEMBER_TAG_INVALID = new ErrorCode(1_106_002_000, "标签不合法：{}");
    ErrorCode MEMBER_SCOPE_DENIED = new ErrorCode(1_106_003_000, "该会员的储值与权益仅限开卡门店使用（member.scope = HOME_STORE）");
    ErrorCode SV_NOT_SESSION_MEMBER = new ErrorCode(1_106_003_001, "储值账户不属于本单绑定的会员；确需代付请明确选择代付（proxyPay）");
    ErrorCode MEMBER_MOBILE_REASON_REQUIRED = new ErrorCode(1_106_004_000, "查看手机号明文必须填写原因");

}
