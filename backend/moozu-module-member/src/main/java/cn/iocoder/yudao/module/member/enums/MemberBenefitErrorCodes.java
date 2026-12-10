package cn.iocoder.yudao.module.member.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 会员补全（次卡、积分、导入）错误码，区间 1-112-000-000 ~ 1-112-049-999（营销模块用 1-112-050-000 起）。
 */
public interface MemberBenefitErrorCodes {

    // ========== 次卡 1-112-001 ==========
    ErrorCode CARD_TYPE_NOT_EXISTS = new ErrorCode(1_112_001_000, "卡种不存在");
    ErrorCode CARD_TYPE_INVALID = new ErrorCode(1_112_001_001, "卡种配置不合法：{}");
    ErrorCode CARD_TYPE_CODE_EXISTS = new ErrorCode(1_112_001_002, "卡种编码已存在");
    ErrorCode CARD_TYPE_DISABLED = new ErrorCode(1_112_001_003, "卡种已停售");
    ErrorCode CARD_NOT_EXISTS = new ErrorCode(1_112_001_010, "卡不存在");
    ErrorCode CARD_NOT_ACTIVE = new ErrorCode(1_112_001_011, "卡不可用（{}）");
    ErrorCode CARD_EXPIRED = new ErrorCode(1_112_001_012, "卡已过期");
    ErrorCode CARD_STORE_DENIED = new ErrorCode(1_112_001_013, "该卡不适用于本门店");
    ErrorCode CARD_ITEM_NOT_APPLICABLE = new ErrorCode(1_112_001_014, "该卡不适用于明细「{}」");
    ErrorCode CARD_TIMES_NOT_ENOUGH = new ErrorCode(1_112_001_015, "卡剩余次数不足");
    ErrorCode CARD_REFUND_INVALID = new ErrorCode(1_112_001_016, "退款金额不合法：{}");
    ErrorCode CARD_CURRENCY_MISMATCH = new ErrorCode(1_112_001_017, "卡种币种与门店币种不一致");
    ErrorCode CARD_PAY_METHOD_INVALID = new ErrorCode(1_112_001_018, "不支持的售卡收款方式：{}");

    // ========== 积分 1-112-002 ==========
    ErrorCode POINTS_NOT_ENOUGH = new ErrorCode(1_112_002_000, "积分不足");
    ErrorCode POINTS_INVALID = new ErrorCode(1_112_002_001, "积分数量不合法");
    ErrorCode POINTS_RULE_ERROR = new ErrorCode(1_112_002_002, "积分规则计算失败：{}");

    // ========== 导入 1-112-003 ==========
    ErrorCode IMPORT_FILE_INVALID = new ErrorCode(1_112_003_000, "导入文件不合法：{}");
    ErrorCode IMPORT_BATCH_NOT_EXISTS = new ErrorCode(1_112_003_001, "导入批次不存在");
    ErrorCode IMPORT_BATCH_STATUS = new ErrorCode(1_112_003_002, "导入批次状态不允许该操作（当前 {}）");
    ErrorCode IMPORT_TOO_MANY_ROWS = new ErrorCode(1_112_003_003, "单个文件最多 {} 行");
    ErrorCode IMPORT_STORE_MISMATCH = new ErrorCode(1_112_003_004, "请在批次的目标门店下执行导入");

}
