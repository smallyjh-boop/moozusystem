package cn.iocoder.yudao.module.edge.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 门店网关模块错误码，区间 1-102-000-000 ~ 1-102-999-999
 */
public interface EdgeErrorCodes {

    ErrorCode STORE_LEASE_HELD_BY_GATEWAY = new ErrorCode(1_102_000_000,
            "门店离线营业中（店内网关持有租约），请到前台下单");
    ErrorCode LEASE_HELD_BY_OTHER = new ErrorCode(1_102_000_001, "租约被其他网关持有且未过期：{}");
    ErrorCode LEASE_TOKEN_STALE = new ErrorCode(1_102_000_002,
            "租约令牌已失效（租约已过期、被云端收回或被其他网关取得），请重新获取租约");
    ErrorCode GATEWAY_AUTH_FAILED = new ErrorCode(1_102_000_003, "网关身份校验失败：{}");

    ErrorCode OFFLINE_COMMAND_NOT_ALLOWED = new ErrorCode(1_102_001_000, "离线白名单不允许该操作：{}");
    ErrorCode SESSION_REF_NOT_FOUND = new ErrorCode(1_102_001_001, "找不到网关会话引用对应的云端会话：{}");
    ErrorCode COMMAND_INVALID = new ErrorCode(1_102_001_002, "命令不合法：{}");

}
