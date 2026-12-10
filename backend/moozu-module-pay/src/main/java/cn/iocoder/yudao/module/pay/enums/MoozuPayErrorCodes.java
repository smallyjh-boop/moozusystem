package cn.iocoder.yudao.module.pay.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * 收银模块错误码，区间 1-111-000-000 ~ 1-111-999-999（对应 Flyway V3.3.x）
 */
public interface MoozuPayErrorCodes {

    // ---------- 商户配置 ----------
    ErrorCode MERCHANT_NOT_CONFIGURED = new ErrorCode(1_111_000_000, "门店未配置 {} 子商户号（品牌默认或门店专属）");
    ErrorCode MERCHANT_CHANNEL_INVALID = new ErrorCode(1_111_000_001, "通道不正确：{}");
    ErrorCode MERCHANT_STORE_INVALID = new ErrorCode(1_111_000_002, "门店不存在或不属于本品牌");
    ErrorCode SECRET_KEY_MISSING = new ErrorCode(1_111_000_003, "未配置 moozu.pay.secret-key，不能保存或使用商户密钥");

    // ---------- 支付单 ----------
    ErrorCode PAY_ORDER_NOT_EXISTS = new ErrorCode(1_111_001_000, "支付单不存在");
    ErrorCode PAY_BILL_NOT_SETTLING = new ErrorCode(1_111_001_001, "账单不在结账中，不能发起收款");
    ErrorCode PAY_AMOUNT_EXCEEDS = new ErrorCode(1_111_001_002, "收款金额超过待付金额（待付 {}，含支付中的 {}）");
    ErrorCode PAY_MODE_INVALID = new ErrorCode(1_111_001_003, "支付方式不正确：{}");
    ErrorCode PAY_AUTH_CODE_REQUIRED = new ErrorCode(1_111_001_004, "被扫支付必须提供顾客付款码");
    ErrorCode PAY_ORDER_NOT_CLOSABLE = new ErrorCode(1_111_001_005, "支付单已支付或已结束，不能关闭");
    ErrorCode PAY_NOTIFY_BAD_SIGN = new ErrorCode(1_111_001_006, "回调验签失败");
    ErrorCode PAY_CHANNEL_ERROR = new ErrorCode(1_111_001_007, "支付通道返回错误：{}");
    ErrorCode PROFIT_SHARE_NOT_ALLOWED = new ErrorCode(1_111_001_008, "支付单未入账或已退款，不能分账");
    ErrorCode PROFIT_SHARE_EXCEEDS = new ErrorCode(1_111_001_009, "分账金额超过上限（最多 {}）");

    // ---------- 团购 ----------
    ErrorCode GROUPON_PLATFORM_INVALID = new ErrorCode(1_111_002_000, "团购平台不正确：{}");
    ErrorCode GROUPON_COUPON_INVALID = new ErrorCode(1_111_002_001, "券码不可用：{}");
    ErrorCode GROUPON_AMOUNT_EXCEEDS = new ErrorCode(1_111_002_002, "团购券面值 {} 超过待付金额 {}");
    ErrorCode GROUPON_CODE_IN_USE = new ErrorCode(1_111_002_003, "该券码正在核销或已核销");
    ErrorCode GROUPON_NOT_EXISTS = new ErrorCode(1_111_002_004, "核销记录不存在");
    ErrorCode GROUPON_NOT_REVOCABLE = new ErrorCode(1_111_002_005, "核销记录不是已核销状态，不能撤销");
    ErrorCode GROUPON_PLATFORM_ERROR = new ErrorCode(1_111_002_006, "团购平台返回错误：{}");
    ErrorCode GROUPON_APPLY_FAILED = new ErrorCode(1_111_002_007, "账单无法入账（{}），已撤销平台核销");

    // ---------- 退款 ----------
    ErrorCode REFUND_REASON_REQUIRED = new ErrorCode(1_111_003_000, "退款必须填写原因");
    ErrorCode REFUND_BILL_STATUS = new ErrorCode(1_111_003_001, "只有结账中或已结账的账单可以退款");
    ErrorCode REFUND_PAYMENT_INVALID = new ErrorCode(1_111_003_002, "收款记录不存在或不属于该账单");
    ErrorCode REFUND_EXCEEDS = new ErrorCode(1_111_003_003, "退款金额超过可退金额（可退 {}）");
    ErrorCode REFUND_GROUPON_PARTIAL = new ErrorCode(1_111_003_004, "团购券不能部分退款，只能整张撤销");
    ErrorCode REFUND_CHANNEL_FAILED = new ErrorCode(1_111_003_005, "原路退款失败：{}");
    ErrorCode REFUND_NOT_EXISTS = new ErrorCode(1_111_003_006, "退款记录不存在");
    ErrorCode REFUND_METHOD_UNSUPPORTED = new ErrorCode(1_111_003_007, "收款方式 {} 暂不支持原路退款");
    ErrorCode REFUND_NOTHING = new ErrorCode(1_111_003_008, "没有可退金额");

    // ---------- 交班 ----------
    ErrorCode SHIFT_ALREADY_OPEN = new ErrorCode(1_111_004_000, "已有未交班的班次，请先交班");
    ErrorCode SHIFT_NOT_EXISTS = new ErrorCode(1_111_004_001, "班次不存在");
    ErrorCode SHIFT_NOT_OPEN = new ErrorCode(1_111_004_002, "班次已交班");
    ErrorCode SHIFT_NOT_OWNER = new ErrorCode(1_111_004_003, "只能交自己的班（店长可代交需 pay:shift:audit 权限）");
    ErrorCode SHIFT_DIFF_REASON_REQUIRED = new ErrorCode(1_111_004_004, "现金有差额（{}），必须填写说明");
    ErrorCode SHIFT_NOT_CLOSED = new ErrorCode(1_111_004_005, "班次未交班，不能修正现金");

    // ---------- 打印 ----------
    ErrorCode PRINT_TEMPLATE_TYPE_INVALID = new ErrorCode(1_111_005_000, "模板类型不正确：{}");
    ErrorCode PRINT_PRINTER_INVALID = new ErrorCode(1_111_005_001, "打印机不存在、已吊销或不是打印机");
    ErrorCode PRINT_JOB_NOT_EXISTS = new ErrorCode(1_111_005_002, "打印任务不存在");
    ErrorCode PRINT_TEMPLATE_INVALID = new ErrorCode(1_111_005_003, "模板内容不合法：{}");

    // ---------- 调试（模拟平台） ----------
    ErrorCode MOCK_ORDER_NOT_EXISTS = new ErrorCode(1_111_009_000, "模拟平台没有该订单：{}");

}
