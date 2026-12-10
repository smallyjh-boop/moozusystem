package cn.iocoder.yudao.module.store.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 门店模块错误码，区间 1-100-000-000 ~ 1-100-999-999
 */
public interface ErrorCodeConstants {

    ErrorCode LEGAL_ENTITY_NOT_EXISTS = new ErrorCode(1_100_000_000, "经营主体不存在");
    ErrorCode STORE_NOT_EXISTS = new ErrorCode(1_100_001_000, "门店不存在");
    ErrorCode STORE_CODE_DUPLICATE = new ErrorCode(1_100_001_001, "门店编码已存在");
    ErrorCode STORE_ROOM_QUOTA_EXCEEDED = new ErrorCode(1_100_001_002, "包房数超出门店配额（{}）");
    ErrorCode FLOOR_NOT_EXISTS = new ErrorCode(1_100_002_000, "楼层不存在");
    ErrorCode FLOOR_NO_DUPLICATE = new ErrorCode(1_100_002_001, "楼层号重复：{}");
    ErrorCode ROOM_NOT_EXISTS = new ErrorCode(1_100_003_000, "包房不存在");
    ErrorCode ROOM_NO_DUPLICATE = new ErrorCode(1_100_003_001, "房号已存在：{}");
    ErrorCode STAFF_ALREADY_EXISTS = new ErrorCode(1_100_004_000, "该员工已在此门店");
    ErrorCode STAFF_USER_NOT_EXISTS = new ErrorCode(1_100_004_001, "员工账号不存在");
    ErrorCode ROOM_TYPE_INVALID = new ErrorCode(1_100_003_002, "房型不合法：{}");
    ErrorCode TIMEZONE_INVALID = new ErrorCode(1_100_001_003, "时区不合法：{}");
    ErrorCode STAFF_ROLE_INVALID = new ErrorCode(1_100_004_002, "门店岗位不合法：{}");
    ErrorCode MOBILE_INVALID = new ErrorCode(1_100_005_000, "手机号格式不正确");
    ErrorCode CONFIG_KEY_NOT_EXISTS = new ErrorCode(1_100_006_000, "配置项未登记：{}");
    ErrorCode CONFIG_LEVEL_NOT_ALLOWED = new ErrorCode(1_100_006_001, "配置项 {} 不允许在 {} 层覆盖");
    ErrorCode CONFIG_VALUE_INVALID = new ErrorCode(1_100_006_002, "配置项 {} 的值不合法：{}");
    ErrorCode CONFIG_STORE_REQUIRED = new ErrorCode(1_100_006_003, "门店级配置必须带 store-id 请求头");

}
