package cn.iocoder.yudao.module.karaoke.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 统一点歌层错误码，区间 1-108-000-000 ~ 1-108-999-999
 * （1-103 ~ 1-107 预留给并行开发中的钟房、会员等模块）
 */
public interface KaraokeErrorCodes {

    // ========== 适配器 / 能力 ==========
    ErrorCode PROVIDER_NOT_FOUND = new ErrorCode(1_108_000_000, "点歌源不存在：{}");
    ErrorCode PROVIDER_UNSUPPORTED = new ErrorCode(1_108_000_001, "点歌源 {} 不支持该能力：{}");
    ErrorCode PROVIDER_MODE_INVALID = new ErrorCode(1_108_000_002, "点歌源 {} 不支持 {} 模式");
    ErrorCode PROVIDER_NOT_IMPLEMENTED = new ErrorCode(1_108_000_003, "点歌源 {} 适配器尚未实现（等待供应商文档与测试账号）");
    ErrorCode PROVIDER_CONFIG_INVALID = new ErrorCode(1_108_000_004, "点歌源配置不正确：{}");
    ErrorCode SONG_NOT_FOUND = new ErrorCode(1_108_000_005, "歌曲不存在：{}");
    ErrorCode SCORE_INVALID = new ErrorCode(1_108_000_006, "打分不合法（应为 0–100）：{}");

    // ========== 包房绑定 ==========
    ErrorCode ROOM_NOT_BOUND = new ErrorCode(1_108_001_000, "包房未配置点歌源");
    ErrorCode ROOM_NOT_EXISTS = new ErrorCode(1_108_001_001, "包房不存在");
    ErrorCode SESSION_NO_ROOM = new ErrorCode(1_108_001_002, "会话当前没有占用包房");

    // ========== 队列 ==========
    ErrorCode QUEUE_ENTRY_NOT_FOUND = new ErrorCode(1_108_002_000, "已点队列中没有该歌曲：{}");
    ErrorCode QUEUE_FULL = new ErrorCode(1_108_002_001, "已点歌曲已达上限 {} 首");
    ErrorCode IDEMPOTENCY_CONFLICT = new ErrorCode(1_108_002_002, "幂等键已被另一操作使用");

    // ========== 播放盒 ==========
    ErrorCode DEVICE_AUTH_FAILED = new ErrorCode(1_108_003_000, "播放盒认证失败：{}");
    ErrorCode DEVICE_EXISTS = new ErrorCode(1_108_003_001, "播放盒编号已存在");
    ErrorCode DEVICE_NOT_EXISTS = new ErrorCode(1_108_003_002, "播放盒不存在");
    ErrorCode DEVICE_REPORT_INVALID = new ErrorCode(1_108_003_003, "播放盒回报不合法：{}");
    /**
     * 以下两个是"终止类"拒绝：播放盒收到后停止同步、大屏提示重新绑定，不再退避重试（重试也不会好）。
     * DEVICE_AUTH_FAILED 留给可恢复的情况（时间戳偏差、重放、请求头格式、云端未配置主密钥），播放盒照常退避重试。
     */
    ErrorCode DEVICE_REVOKED = new ErrorCode(1_108_003_004, "播放盒已停用，请联系管理员重新绑定");
    ErrorCode DEVICE_CREDENTIAL_INVALID = new ErrorCode(1_108_003_005, "播放盒身份无效（设备不存在或密钥已失效），请重新绑定");

}
