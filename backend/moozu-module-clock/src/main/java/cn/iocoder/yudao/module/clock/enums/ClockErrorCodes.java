package cn.iocoder.yudao.module.clock.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 钟房模块错误码，区间 1-103-000-000 ~ 1-103-999-999
 */
public interface ClockErrorCodes {

    // ========== 服务项目 1-103-000-xxx ==========
    ErrorCode ITEM_NOT_EXISTS = new ErrorCode(1_103_000_000, "服务项目不存在或已停用");
    ErrorCode ITEM_CODE_EXISTS = new ErrorCode(1_103_000_001, "项目编码已存在：{}");
    ErrorCode ITEM_CURRENCY_MISMATCH = new ErrorCode(1_103_000_002, "项目币种 {} 与门店币种 {} 不一致");
    ErrorCode ITEM_CATEGORY_INVALID = new ErrorCode(1_103_000_003, "项目类别不合法：{}");

    // ========== 技师 1-103-001-xxx ==========
    ErrorCode TECHNICIAN_NOT_EXISTS = new ErrorCode(1_103_001_000, "技师不存在或已停用");
    ErrorCode TECHNICIAN_NO_EXISTS = new ErrorCode(1_103_001_001, "工号已存在：{}");
    ErrorCode TECHNICIAN_USER_BOUND = new ErrorCode(1_103_001_002, "该后台用户已绑定其他技师档案");
    ErrorCode TECHNICIAN_USER_NOT_EXISTS = new ErrorCode(1_103_001_003, "后台用户不存在");
    ErrorCode TECHNICIAN_LEVEL_INVALID = new ErrorCode(1_103_001_004, "技师等级 {} 不在品牌配置 clock.technician.levels（{}）中");
    ErrorCode TECHNICIAN_NOT_STORE_STAFF = new ErrorCode(1_103_001_005, "该技师不是本门店的有效技师员工（门店员工岗位须为 TECHNICIAN）");
    ErrorCode TECHNICIAN_ON_DUTY_ELSEWHERE = new ErrorCode(1_103_001_006, "该技师正在其他门店上班，请先在原门店下班");
    ErrorCode TECHNICIAN_NOT_CHECKED_IN = new ErrorCode(1_103_001_007, "该技师未在本门店上班签到");
    ErrorCode TECHNICIAN_BUSY = new ErrorCode(1_103_001_008, "技师正在上钟，不能切换状态");
    ErrorCode TECHNICIAN_NOT_IDLE = new ErrorCode(1_103_001_009, "技师 {} 当前不空闲（{}），不能点钟");
    ErrorCode TECHNICIAN_NO_SKILL = new ErrorCode(1_103_001_010, "技师 {} 不会做该项目");
    ErrorCode NOT_TECHNICIAN = new ErrorCode(1_103_001_011, "当前登录用户没有技师档案");
    ErrorCode WORK_STATUS_INVALID = new ErrorCode(1_103_001_012, "工作状态不合法：{}");
    ErrorCode TECHNICIAN_TIME_CONFLICT = new ErrorCode(1_103_001_013, "该技师在这个时段已有钟（同一技师同一时段只能有一个钟）");

    // ========== 钟单 1-103-002-xxx ==========
    ErrorCode NO_IDLE_TECHNICIAN = new ErrorCode(1_103_002_000, "没有可派的空闲技师（会做该项目且已上班）");
    ErrorCode ORDER_NOT_EXISTS = new ErrorCode(1_103_002_001, "钟单不存在");
    ErrorCode ORDER_STATUS_INVALID = new ErrorCode(1_103_002_002, "钟单状态为 {}，不能{}");
    ErrorCode SESSION_NOT_OPEN = new ErrorCode(1_103_002_003, "开台会话不在消费中（已结账、结账中或已取消），不能派钟");
    ErrorCode SEAT_NOT_IN_SESSION = new ErrorCode(1_103_002_004, "客位不属于该会话当前占用的包房");
    ErrorCode BILL_SETTLING_CANNOT_FINISH = new ErrorCode(1_103_002_005, "账单已进入结账或已结清，进行中的钟不能下钟写账；请先取消结账再下钟");
    ErrorCode CLOCK_UNFINISHED = new ErrorCode(1_103_002_006, "有未下钟的技师（{}），请先下钟或退钟再结账");
    ErrorCode REFUND_NEED_AUTH = new ErrorCode(1_103_002_007, "已上钟超过 {} 分钟，退钟需店长授权（clock:order:refund-override）");
    ErrorCode REFUND_REASON_REQUIRED = new ErrorCode(1_103_002_008, "授权退钟必须填写原因");
    ErrorCode NOT_MY_ORDER = new ErrorCode(1_103_002_009, "这不是你的钟");
    ErrorCode COMMISSION_FAILED = new ErrorCode(1_103_002_010, "提成计算失败（{}）：{}");
    ErrorCode IDEMPOTENCY_CONFLICT = new ErrorCode(1_103_002_011, "幂等键已被另一操作使用");
    ErrorCode SEAT_HAS_ACTIVE_ORDER = new ErrorCode(1_103_002_012, "该客位已有进行中的钟（门店设置为一个客位同时只能一个钟）");
    ErrorCode ORDER_STATUS_FILTER_INVALID = new ErrorCode(1_103_002_013, "钟单状态不合法：{}");

    // ========== 加钟 1-103-003-xxx ==========
    ErrorCode EXTENSION_NOT_EXISTS = new ErrorCode(1_103_003_000, "加钟请求不存在或确认码无效");
    ErrorCode EXTENSION_EXPIRED = new ErrorCode(1_103_003_001, "加钟确认已超时作废，请让技师重新发起");
    ErrorCode EXTENSION_NOT_PENDING = new ErrorCode(1_103_003_002, "加钟请求已处理（{}）");
    ErrorCode EXTENSION_PENDING_EXISTS = new ErrorCode(1_103_003_003, "该钟已有待顾客确认的加钟，请先等待确认或撤回");
    ErrorCode EXTENSION_ORDER_CLOSED = new ErrorCode(1_103_003_004, "钟已结束，不能再加钟");

}
