package cn.iocoder.yudao.module.store.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/** 规则确认单错误码 1-100-016-xxx（与菜单 901600 段对应） */
public interface RuleSheetErrorCodes {

    ErrorCode RULE_SHEET_CHANGED = new ErrorCode(1_100_016_000, "规则在你查看后已被修改，请刷新确认单后再确认");
    ErrorCode RULE_SHEET_STORE_REQUIRED = new ErrorCode(1_100_016_001, "门店确认必须先选择门店（store-id 请求头）");
    ErrorCode RULE_CONFIRM_NOT_EXISTS = new ErrorCode(1_100_016_002, "确认记录不存在");
    ErrorCode RULE_SHEET_LEVEL_INVALID = new ErrorCode(1_100_016_003, "确认层级只能是 BRAND 或 STORE");

}
