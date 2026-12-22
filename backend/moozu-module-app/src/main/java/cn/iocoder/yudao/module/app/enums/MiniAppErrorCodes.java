package cn.iocoder.yudao.module.app.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 顾客侧 app-api 错误码，区间 1-114-000-000 ~ 1-114-999-999
 */
public interface MiniAppErrorCodes {

    // ========== 顾客令牌 1-114-000-xxx ==========
    ErrorCode ROOM_TOKEN_MISSING = new ErrorCode(1_114_000_000, "请先扫描包房二维码");
    ErrorCode ROOM_TOKEN_INVALID = new ErrorCode(1_114_000_001, "包房令牌无效或已过期，请重新扫码");
    ErrorCode ROOM_TOKEN_SESSION_ENDED = new ErrorCode(1_114_000_002, "本次消费已结束，请重新扫码");
    ErrorCode MEMBER_TOKEN_MISSING = new ErrorCode(1_114_000_003, "请先登录");
    ErrorCode MEMBER_TOKEN_INVALID = new ErrorCode(1_114_000_004, "登录已过期，请重新登录");
    ErrorCode TOKEN_TENANT_MISMATCH = new ErrorCode(1_114_000_005, "令牌与品牌不匹配");
    ErrorCode ROOM_NOT_OPEN = new ErrorCode(1_114_000_006, "包房尚未开台，请联系服务员");
    ErrorCode NOT_MY_SESSION = new ErrorCode(1_114_000_007, "只能操作本包房当前消费");
    ErrorCode SESSION_MEMBER_TAKEN = new ErrorCode(1_114_000_008, "本包房已绑定其他会员，请联系服务员");

    // ========== 小程序码短码 1-114-001-xxx ==========
    ErrorCode SCENE_INVALID = new ErrorCode(1_114_001_000, "二维码无效");
    ErrorCode SCENE_EXPIRED = new ErrorCode(1_114_001_001, "二维码已过期");
    ErrorCode SCENE_REVOKED = new ErrorCode(1_114_001_002, "二维码已作废");
    ErrorCode SCENE_TYPE_MISMATCH = new ErrorCode(1_114_001_003, "二维码类型不对：{}");
    ErrorCode SCENE_ROOM_NOT_EXISTS = new ErrorCode(1_114_001_004, "包房不存在");
    ErrorCode SCENE_EXTENSION_INVALID = new ErrorCode(1_114_001_005, "加钟请求不存在、不属于本门店或已处理");

    // ========== 包房贴纸 1-114-006-xxx（I2） ==========
    ErrorCode STICKER_ROOMS_INVALID = new ErrorCode(1_114_006_000, "包房不存在或不属于当前门店，请刷新页面");
    ErrorCode STICKER_WIFI_SSID_INVALID = new ErrorCode(1_114_006_001, "Wi-Fi 名称应为 1–32 个字节（一个汉字占 3 个字节）");
    ErrorCode STICKER_WIFI_PASSWORD_INVALID = new ErrorCode(1_114_006_002, "Wi-Fi 密码应为 8–63 位英文、数字或符号");
    ErrorCode STICKER_WIFI_SECURITY_INVALID = new ErrorCode(1_114_006_003, "Wi-Fi 加密方式不支持：{}");

    // ========== 微信 1-114-002-xxx ==========
    ErrorCode WX_LOGIN_FAILED = new ErrorCode(1_114_002_000, "微信登录失败：{}");
    ErrorCode WX_PHONE_FAILED = new ErrorCode(1_114_002_001, "获取手机号失败：{}");
    ErrorCode WX_NOT_CONFIGURED = new ErrorCode(1_114_002_002, "小程序未配置：{}");
    ErrorCode WX_TEMPLATE_UNKNOWN = new ErrorCode(1_114_002_003, "未知的订阅消息模板：{}");
    ErrorCode WX_API_ERROR = new ErrorCode(1_114_002_004, "微信接口错误：{}");
    ErrorCode MEMBER_NOT_REGISTERED = new ErrorCode(1_114_002_005, "还不是本品牌会员，请授权手机号开通");

    // ========== 顾客点歌 1-114-004-xxx ==========
    ErrorCode KARAOKE_CONTROL_DENIED = new ErrorCode(1_114_004_000, "本店设置为只有绑定本单的会员能切歌、删歌，请先绑定会员或让绑定的会员操作");

    // ========== 小程序支付 1-114-003-xxx ==========
    ErrorCode PAY_BILL_NOT_SETTLING = new ErrorCode(1_114_003_000, "账单尚未开始结账，请联系服务员");
    ErrorCode PAY_NOTHING_DUE = new ErrorCode(1_114_003_001, "账单已付清");
    ErrorCode PAY_ORDER_NOT_EXISTS = new ErrorCode(1_114_003_002, "支付单不存在");
    ErrorCode PAY_NOTIFY_INVALID = new ErrorCode(1_114_003_003, "支付回调校验失败：{}");
    ErrorCode PAY_AMOUNT_MISMATCH = new ErrorCode(1_114_003_004, "支付金额与支付单不一致");
    ErrorCode PAY_NEED_OPENID = new ErrorCode(1_114_003_005, "小程序支付需要先微信登录");
    ErrorCode PAY_IDEMPOTENCY_CONFLICT = new ErrorCode(1_114_003_006, "幂等键已用于其他支付");

    // ========== 顾客自助预订 1-114-006-xxx（I1；预订规则错误码在包房服务 1-110-005-02x） ==========
    ErrorCode RESERVATION_NEED_PHONE = new ErrorCode(1_114_007_000, "预订需要手机号，请先授权手机号");

    // ========== 顾客自助结账 1-114-005-xxx（E4） ==========
    ErrorCode SELF_CHECKOUT_DISABLED = new ErrorCode(1_114_005_000, "本店未开通自助结账，请联系服务员结账");
    ErrorCode SELF_CHECKOUT_CLOCK_ACTIVE = new ErrorCode(1_114_005_001, "还有进行中的钟（{}），请技师下钟后再结账");
    ErrorCode SELF_CHECKOUT_EXTENSION_PENDING = new ErrorCode(1_114_005_002, "还有待确认的加钟，请先确认或等待作废后再结账");
    ErrorCode SELF_CHECKOUT_ORDER_UNDELIVERED = new ErrorCode(1_114_005_003, "还有 {} 张点单未出品，请等待上齐或联系服务员");
    ErrorCode SELF_CHECKOUT_BILL_CLOSED = new ErrorCode(1_114_005_004, "账单已结清或已关闭");

}
