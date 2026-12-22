package cn.iocoder.yudao.module.roomsvc.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 包房服务模块错误码，区间 1-110-000-000 ~ 1-110-999-999
 */
public interface SvcErrorCodes {

    // ========== 菜单 1-110-000-xxx ==========
    ErrorCode CATEGORY_NOT_EXISTS = new ErrorCode(1_110_000_000, "菜单分类不存在");
    ErrorCode CATEGORY_NAME_EXISTS = new ErrorCode(1_110_000_001, "分类名已存在：{}");
    ErrorCode PRODUCT_NOT_EXISTS = new ErrorCode(1_110_000_002, "商品不存在");
    ErrorCode PRODUCT_CODE_EXISTS = new ErrorCode(1_110_000_003, "商品编码已存在：{}");
    ErrorCode SKU_NOT_EXISTS = new ErrorCode(1_110_000_004, "商品规格不存在");
    ErrorCode SKU_UNAVAILABLE = new ErrorCode(1_110_000_005, "商品 {} 已下架或停售");
    ErrorCode SKU_SOLD_OUT = new ErrorCode(1_110_000_006, "商品 {} 已售罄");
    ErrorCode SKU_CURRENCY_MISMATCH = new ErrorCode(1_110_000_007, "商品币种 {} 与门店币种 {} 不一致");
    ErrorCode STATION_INVALID = new ErrorCode(1_110_000_008, "出品档口不合法：{}（BAR / KITCHEN / NONE）");
    ErrorCode SPEC_REQUIRED = new ErrorCode(1_110_000_009, "商品至少要有一个规格");

    // ========== 扫码与顾客令牌 1-110-001-xxx ==========
    // 1_110_001_000 二维码无效、1_110_001_001 包房未开台：二维码并入统一顾客令牌后不再使用（编号保留不复用）
    ErrorCode GUEST_TOKEN_INVALID = new ErrorCode(1_110_001_002, "点单凭证无效或已过期，请重新扫码");
    ErrorCode GUEST_SESSION_CLOSED = new ErrorCode(1_110_001_003, "本次消费已结账或进入结账，不能再点单");
    ErrorCode ROOM_NOT_EXISTS = new ErrorCode(1_110_001_004, "包房不存在");

    // ========== 点单 1-110-002-xxx ==========
    ErrorCode ORDER_EMPTY = new ErrorCode(1_110_002_000, "请至少选择一个商品");
    ErrorCode ORDER_QUANTITY_INVALID = new ErrorCode(1_110_002_001, "数量必须在 1 到 {} 之间");
    ErrorCode SESSION_NOT_OPEN = new ErrorCode(1_110_002_002, "包房未开台、已结账或正在结账，不能点单");
    ErrorCode ORDER_IDEMPOTENCY_CONFLICT = new ErrorCode(1_110_002_003, "幂等键已被另一操作使用");
    ErrorCode TICKET_NOT_EXISTS = new ErrorCode(1_110_002_004, "出品单不存在");
    ErrorCode TICKET_STATUS_INVALID = new ErrorCode(1_110_002_005, "出品单状态为 {}，不能{}");

    // ========== 呼叫 1-110-003-xxx ==========
    ErrorCode CALL_TYPE_INVALID = new ErrorCode(1_110_003_000, "呼叫类型不合法：{}");
    ErrorCode CALL_NOT_EXISTS = new ErrorCode(1_110_003_001, "呼叫不存在");
    ErrorCode CALL_STATUS_INVALID = new ErrorCode(1_110_003_002, "呼叫状态为 {}，不能{}");

    // ========== 存取酒 1-110-004-xxx ==========
    ErrorCode WINE_OWNER_REQUIRED = new ErrorCode(1_110_004_000, "存酒必须填写会员或手机号");
    ErrorCode WINE_NOT_EXISTS = new ErrorCode(1_110_004_001, "存酒记录不存在");
    ErrorCode WINE_TAKE_FAILED = new ErrorCode(1_110_004_002, "取酒失败：状态 {}，剩余 {}，到期日 {}（已过期请先延期或处理）");
    ErrorCode WINE_STATUS_INVALID = new ErrorCode(1_110_004_003, "存酒状态为 {}，不能{}");
    ErrorCode WINE_EXPIRE_DATE_INVALID = new ErrorCode(1_110_004_004, "到期日不能早于今天");
    ErrorCode WINE_IDEMPOTENCY_CONFLICT = new ErrorCode(1_110_004_005, "幂等键已被另一操作使用");

    // ========== 预订 1-110-005-xxx ==========
    ErrorCode RESERVATION_NOT_EXISTS = new ErrorCode(1_110_005_000, "预订不存在");
    ErrorCode RESERVATION_TIME_INVALID = new ErrorCode(1_110_005_001, "预订时段不合法（结束须晚于开始、开始不能早于现在、时长不超过 {} 小时）");
    ErrorCode RESERVATION_ROOM_CONFLICT = new ErrorCode(1_110_005_002, "该包房在这个时段已有预订");
    ErrorCode RESERVATION_TYPE_FULL = new ErrorCode(1_110_005_003, "房型 {} 在这个时段已订满");
    ErrorCode RESERVATION_STATUS_INVALID = new ErrorCode(1_110_005_004, "预订状态为 {}，不能{}");
    ErrorCode RESERVATION_ROOM_REQUIRED = new ErrorCode(1_110_005_005, "没有同房型的空闲包房可自动分配，请指定包房");
    ErrorCode RESERVATION_ROOM_TYPE_MISMATCH = new ErrorCode(1_110_005_006, "包房房型 {} 与预订房型 {} 不一致");
    ErrorCode RESERVATION_EXPIRED = new ErrorCode(1_110_005_007, "预订已超过保留时间，已自动释放");
    ErrorCode DEPOSIT_STATUS_INVALID = new ErrorCode(1_110_005_008, "定金状态为 {}，不能{}");
    ErrorCode DEPOSIT_AMOUNT_MISMATCH = new ErrorCode(1_110_005_009, "抵扣金额 {} 与定金 {} 不一致");
    ErrorCode DEPOSIT_CALLBACK_INVALID = new ErrorCode(1_110_005_010, "支付回调签名或金额不正确");
    ErrorCode RESERVATION_NOT_FOR_BILL = new ErrorCode(1_110_005_011, "该预订不是这张账单的开台会话");
    ErrorCode RESERVATION_OWNER_REQUIRED = new ErrorCode(1_110_005_012, "预订必须填写手机号或会员");
    ErrorCode RESERVATION_NO_SHOW_NOT_DUE = new ErrorCode(1_110_005_013, "还没过保留时间（{}），需要经理强制标记爽约");
    ErrorCode RESERVATION_NO_SHOW_REASON_REQUIRED = new ErrorCode(1_110_005_014, "标记爽约必须填写原因");
    ErrorCode RESERVATION_NO_SHOW_FORCE_DENIED = new ErrorCode(1_110_005_015, "没有强制标记爽约的权限（service:reservation:no-show-force）");

    // ---------- 线上预订（顾客小程序，I1） ----------
    ErrorCode ONLINE_DISABLED = new ErrorCode(1_110_005_020, "该门店暂未开放线上预订，请致电门店");
    ErrorCode ONLINE_SLOT_INVALID = new ErrorCode(1_110_005_021, "该时段不可预订，请重新选择时间");
    ErrorCode ONLINE_FULL = new ErrorCode(1_110_005_022, "该时段这种房型已订满，请换个时间或房型");
    ErrorCode ONLINE_LIMIT = new ErrorCode(1_110_005_023, "您已有 {} 个未到店的预订，到店或取消后才能再订");
    ErrorCode ONLINE_BLOCKED = new ErrorCode(1_110_005_024, "您近期多次预订未到店，暂不能线上预订，请致电门店");
    ErrorCode ONLINE_PAY_UNAVAILABLE = new ErrorCode(1_110_005_025, "该预订需要付定金，但门店暂未开通线上支付，请致电门店");
    ErrorCode ONLINE_CANCEL_TOO_LATE = new ErrorCode(1_110_005_026, "已到预订时间，不能自助取消，请联系门店");
    ErrorCode ONLINE_DEPOSIT_NOT_PAYABLE = new ErrorCode(1_110_005_027, "该预订已失效或不需要付定金");
    ErrorCode ONLINE_DEPOSIT_REJECTED = new ErrorCode(1_110_005_028, "预订已释放且该时段已订满，定金原路退回");
    // ========== 企业挂账 1-110-006-xxx ==========
    ErrorCode CORP_NOT_EXISTS = new ErrorCode(1_110_006_000, "挂账单位不存在");
    ErrorCode CORP_CODE_EXISTS = new ErrorCode(1_110_006_001, "单位编码已存在：{}");
    ErrorCode CORP_DISABLED = new ErrorCode(1_110_006_002, "挂账单位已停用");
    ErrorCode CORP_SIGNER_INVALID = new ErrorCode(1_110_006_003, "签单人不是该单位的有效签单人");
    ErrorCode CORP_CREDIT_EXCEEDED = new ErrorCode(1_110_006_004, "挂账额度不足：额度 {}，已用 {}，本次 {}");
    ErrorCode CORP_CURRENCY_MISMATCH = new ErrorCode(1_110_006_005, "单位币种 {} 与账单币种 {} 不一致");
    ErrorCode CORP_OVERDUE = new ErrorCode(1_110_006_006, "该单位有逾期未结清的对账单（{}），暂停挂账");
    ErrorCode CORP_REPAY_EXCEEDED = new ErrorCode(1_110_006_007, "还款金额 {} 超过未还挂账 {}");
    ErrorCode CORP_PERIOD_INVALID = new ErrorCode(1_110_006_008, "账期月份格式应为 yyyy-MM：{}");
    ErrorCode CORP_PAYLOAD_INVALID = new ErrorCode(1_110_006_009, "挂账参数缺失（单位、签单人）");
    ErrorCode CORP_IDEMPOTENCY_CONFLICT = new ErrorCode(1_110_006_010, "幂等键已被另一操作使用");
    ErrorCode CORP_LIMIT_BELOW_USED = new ErrorCode(1_110_006_011, "额度 {} 不能低于已用额度 {}");

}
