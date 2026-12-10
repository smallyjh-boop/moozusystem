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

    // ========== 楼层地图 1-100-007-xxx ==========
    ErrorCode FLOOR_MAP_DRAFT_NOT_EXISTS = new ErrorCode(1_100_007_000, "该楼层还没有地图草稿");
    ErrorCode FLOOR_MAP_ELEMENT_INVALID = new ErrorCode(1_100_007_001, "地图元素不合法：{}");
    ErrorCode FLOOR_MAP_ROOM_INVALID = new ErrorCode(1_100_007_002, "地图元素 {} 关联的包房不存在或不属于本门店：{}");
    ErrorCode FLOOR_MAP_ROOM_DUPLICATE = new ErrorCode(1_100_007_003, "同一包房在地图上重复出现：{}");
    ErrorCode FLOOR_MAP_ROOM_FLOOR_MISMATCH = new ErrorCode(1_100_007_004, "包房 {} 不在该楼层，不能放到这张地图上");
    ErrorCode FLOOR_MAP_DRAFT_EXISTS = new ErrorCode(1_100_007_005, "楼层 {} 已有地图草稿（如需覆盖请传 overwrite=true）");
    ErrorCode FLOOR_MAP_PUBLISH_CONFLICT = new ErrorCode(1_100_007_006, "地图正在被其他人发布，请刷新后重试");
    ErrorCode FLOOR_MAP_NOT_PUBLISHED = new ErrorCode(1_100_007_007, "该楼层地图尚未发布");
    ErrorCode FLOOR_MAP_DRAFT_STALE = new ErrorCode(1_100_007_008, "草稿已被其他人修改（当前修订 {}），请刷新后重试");
    ErrorCode FLOOR_MAP_LOCATOR_NOT_EXISTS = new ErrorCode(1_100_007_100, "定位码不存在：{}");
    ErrorCode FLOOR_MAP_LOCATOR_CODE_DUPLICATE = new ErrorCode(1_100_007_101, "定位码编码已存在：{}");

    // ========== B1 补的接口：楼层 / 客位 / 批量新增 / 经营主体停用 1-100-008-xxx ==========
    ErrorCode FLOOR_HAS_ROOMS = new ErrorCode(1_100_008_000, "楼层下还有 {} 间包房，不能删除（先删除或移走包房）");
    ErrorCode SEAT_NOT_EXISTS = new ErrorCode(1_100_008_001, "客位不存在");
    ErrorCode SEAT_IN_USE = new ErrorCode(1_100_008_002, "客位 {} {}，不能删除");
    ErrorCode SEAT_COUNT_INVALID = new ErrorCode(1_100_008_003, "客位数须在 0–{} 之间");
    ErrorCode ROOM_BATCH_SIZE_INVALID = new ErrorCode(1_100_008_004, "批量新增一次 1–{} 间");
    ErrorCode LEGAL_ENTITY_IN_USE = new ErrorCode(1_100_008_005, "经营主体有 {} 家门店在用，不能删除，只能停用");
    ErrorCode LEGAL_ENTITY_DISABLED = new ErrorCode(1_100_008_006, "经营主体已停用，不能用于开新店");
    ErrorCode LEGAL_ENTITY_STATUS_INVALID = new ErrorCode(1_100_008_007, "经营主体状态只能是 0 正常 / 1 停用");

    // ========== C1 收尾 1_100_009_xxx ==========
    ErrorCode ROOM_IN_USE = new ErrorCode(1_100_009_000, "包房 {} {}，不能删除");

}
