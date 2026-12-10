package cn.iocoder.yudao.module.trade.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 交易模块错误码，区间 1-101-000-000 ~ 1-101-999-999
 */
public interface TradeErrorCodes {

    ErrorCode ROOM_NOT_AVAILABLE = new ErrorCode(1_101_000_000, "包房不存在或维修停用");
    ErrorCode ROOM_OCCUPIED = new ErrorCode(1_101_000_001, "包房已被占用");
    ErrorCode SESSION_NOT_EXISTS = new ErrorCode(1_101_000_002, "开台会话不存在");
    ErrorCode SESSION_NOT_OPEN = new ErrorCode(1_101_000_003, "会话不在消费中（已结账、结账中或已并房）");
    ErrorCode SESSION_MERGE_SELF = new ErrorCode(1_101_000_004, "不能并入自身");
    ErrorCode SESSION_CANCEL_NEED_AUTH = new ErrorCode(1_101_000_005, "开台已超过 {} 分钟或账单已有明细，取消需店长授权");
    ErrorCode SESSION_CANCEL_REASON_REQUIRED = new ErrorCode(1_101_000_006, "授权取消必须填写原因");
    ErrorCode SESSION_CANCEL_HAS_MERGED = new ErrorCode(1_101_000_007, "已有其他会话并入，不能取消，请走结账");
    ErrorCode BILL_NOT_EXISTS = new ErrorCode(1_101_001_000, "账单不存在");
    ErrorCode BILL_NOT_OPEN = new ErrorCode(1_101_001_001, "账单已进入结账或已结清，不能再改动");
    ErrorCode BILL_NOT_SETTLING = new ErrorCode(1_101_001_002, "账单不在结账中");
    ErrorCode BILL_OVERPAY = new ErrorCode(1_101_001_003, "支付金额超过未付金额，或账单状态已变化");
    ErrorCode BILL_HAS_PAYMENT = new ErrorCode(1_101_001_004, "账单已有收款，不能取消结账");
    ErrorCode ITEM_NOT_EXISTS = new ErrorCode(1_101_001_005, "账单明细不存在");
    ErrorCode ITEM_ALREADY_VOIDED = new ErrorCode(1_101_001_006, "该明细已冲销");
    ErrorCode ITEM_TYPE_INVALID = new ErrorCode(1_101_001_007, "明细类型不合法：{}");
    ErrorCode PAY_METHOD_INVALID = new ErrorCode(1_101_002_000, "支付方式不合法：{}");
    ErrorCode SV_ACCOUNT_NOT_EXISTS = new ErrorCode(1_101_003_000, "储值账户不存在");
    ErrorCode SV_BALANCE_NOT_ENOUGH = new ErrorCode(1_101_003_001, "储值余额不足");
    ErrorCode SV_CURRENCY_MISMATCH = new ErrorCode(1_101_003_002, "储值账户币种与门店不一致");
    ErrorCode AMOUNT_INVALID = new ErrorCode(1_101_004_000, "金额必须大于 0");
    ErrorCode RULE_INVALID = new ErrorCode(1_101_005_000, "规则不合法：{}");
    ErrorCode RULE_VERSION_EXISTS = new ErrorCode(1_101_005_001, "该规则版本已发布，不能修改，请发布新版本");
    ErrorCode PRICING_FAILED = new ErrorCode(1_101_005_002, "计价失败（{}）：{}");
    ErrorCode IDEMPOTENCY_CONFLICT = new ErrorCode(1_101_004_001, "幂等键已被另一操作使用");

}
