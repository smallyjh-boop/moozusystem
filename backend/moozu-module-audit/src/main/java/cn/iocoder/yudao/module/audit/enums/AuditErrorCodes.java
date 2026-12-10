package cn.iocoder.yudao.module.audit.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 防飞单与报表模块错误码，区间 1-113-000-000 ~ 1-113-999-999
 */
public interface AuditErrorCodes {

    // ========== 经理授权 1-113-000-xxx ==========
    ErrorCode AUTH_REQUIRED = new ErrorCode(1_113_000_000, "{}（金额 {}）需要经理授权：请输入经理授权码或发起远程审批");
    ErrorCode AUTH_CODE_INVALID = new ErrorCode(1_113_000_001, "授权码无效");
    ErrorCode AUTH_CODE_USED = new ErrorCode(1_113_000_002, "授权码已使用（每个授权码只能用一次）");
    ErrorCode AUTH_CODE_EXPIRED = new ErrorCode(1_113_000_003, "授权已过期");
    ErrorCode AUTH_OP_NOT_ALLOWED = new ErrorCode(1_113_000_004, "该授权不允许操作类型 {}（允许：{}）");
    ErrorCode AUTH_AMOUNT_EXCEEDED = new ErrorCode(1_113_000_005, "操作金额 {} 超过授权上限 {}");
    ErrorCode AUTH_REF_MISMATCH = new ErrorCode(1_113_000_006, "该授权只能用于指定的单据");
    ErrorCode AUTH_LOCKED = new ErrorCode(1_113_000_007, "授权码错误次数过多，请稍后再试");
    ErrorCode AUTH_OP_TYPE_INVALID = new ErrorCode(1_113_000_008, "操作类型不合法：{}");
    ErrorCode AUTH_GRANT_NOT_EXISTS = new ErrorCode(1_113_000_009, "授权单不存在");
    ErrorCode AUTH_GRANT_NOT_PENDING = new ErrorCode(1_113_000_010, "审批单不是待审批状态（{}）");
    ErrorCode AUTH_GRANT_NOT_APPROVED = new ErrorCode(1_113_000_011, "审批单未批准或已使用（{}）");
    ErrorCode AUTH_GRANT_NOT_REQUESTER = new ErrorCode(1_113_000_012, "只有申请人本人能使用该审批结果");
    ErrorCode AUTH_SELF_APPROVE = new ErrorCode(1_113_000_013, "不能审批自己的申请");
    ErrorCode AUTH_TTL_INVALID = new ErrorCode(1_113_000_014, "授权有效期须在 1 到 {} 分钟之间");
    ErrorCode AUTH_CODE_CONFLICT = new ErrorCode(1_113_000_015, "授权码生成冲突，请重试");
    ErrorCode AUTH_SELF_CODE = new ErrorCode(1_113_000_016, "本店设置为必须由另一个人授权，不能使用自己生成的授权码");

    // ========== 异常事件 1-113-001-xxx ==========
    ErrorCode ANOMALY_NOT_EXISTS = new ErrorCode(1_113_001_000, "异常事件不存在");
    ErrorCode ANOMALY_STATUS_INVALID = new ErrorCode(1_113_001_001, "处理状态不合法：{}");

    // ========== 报表 1-113-002-xxx ==========
    ErrorCode REPORT_DAY_NOT_ENDED = new ErrorCode(1_113_002_000, "营业日 {} 尚未结束，不能生成日报");
    ErrorCode REPORT_RANGE_INVALID = new ErrorCode(1_113_002_001, "查询区间不合法（最多 {} 天）");
    ErrorCode REPORT_NOT_EXISTS = new ErrorCode(1_113_002_002, "营业日 {} 的日报尚未生成");

}
