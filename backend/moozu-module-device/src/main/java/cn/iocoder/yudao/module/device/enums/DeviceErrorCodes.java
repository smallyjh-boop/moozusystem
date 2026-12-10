package cn.iocoder.yudao.module.device.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 设备模块错误码，区间 1-131-000-000 ~ 1-131-999-999（对应 Flyway V3.1.x）
 */
public interface DeviceErrorCodes {

    // ---------- 设备身份 ----------
    ErrorCode DEVICE_AUTH_FAILED = new ErrorCode(1_131_000_000, "设备身份校验失败：{}");
    ErrorCode DEVICE_REVOKED = new ErrorCode(1_131_000_001, "设备已吊销：{}");

    // ---------- 设备注册 ----------
    ErrorCode DEVICE_NOT_EXISTS = new ErrorCode(1_131_001_000, "设备不存在");
    ErrorCode DEVICE_CODE_DUPLICATE = new ErrorCode(1_131_001_001, "设备编号在本店已存在：{}");
    ErrorCode DEVICE_TYPE_INVALID = new ErrorCode(1_131_001_002, "设备类型不正确：{}");
    ErrorCode DEVICE_ROOM_INVALID = new ErrorCode(1_131_001_003, "包房不存在或不属于本店");
    ErrorCode DEVICE_PARENT_INVALID = new ErrorCode(1_131_001_004, "上级设备必须是本店未吊销的网关");
    ErrorCode DEVICE_CHILD_NOT_ALLOWED = new ErrorCode(1_131_001_005, "设备 {} 不是本网关的下级设备");

    // ---------- 影子 ----------
    ErrorCode SHADOW_DESIRED_INVALID = new ErrorCode(1_131_002_000, "期望状态不正确：{}");

    // ---------- 升级 ----------
    ErrorCode UPGRADE_BATCH_NOT_EXISTS = new ErrorCode(1_131_003_000, "升级批次不存在");
    ErrorCode UPGRADE_PEAK_HOURS = new ErrorCode(1_131_003_001,
            "晚高峰禁止派发设备升级（门店当地时间 {}，禁止时段 {}–{}）");
    ErrorCode UPGRADE_BATCH_INVALID = new ErrorCode(1_131_003_002, "升级批次参数不正确：{}");
    ErrorCode UPGRADE_BATCH_PAUSED = new ErrorCode(1_131_003_003, "升级批次已暂停");

    // ========== 代理商登记设备 1-131-009-xxx（E4） ==========
    ErrorCode AGENT_STORE_INVALID = new ErrorCode(1_131_009_000, "门店不存在或不属于该品牌");

}
