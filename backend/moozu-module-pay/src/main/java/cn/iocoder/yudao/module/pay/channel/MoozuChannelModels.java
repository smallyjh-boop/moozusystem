package cn.iocoder.yudao.module.pay.channel;

import java.time.LocalDate;

/** 通道接口的数据模型（支付通道与团购平台共用） */
public final class MoozuChannelModels {

    private MoozuChannelModels() {
    }

    /** 子商户凭据（服务商模式）：secret 为解密后的明文，只在内存里用 */
    public record MerchantCredential(String channel, String subMchId, String subAppId, String secret) {
        /** 不打印密钥（防止误写进日志） */
        @Override
        public String toString() {
            return "MerchantCredential[channel=" + channel + ", subMchId=" + subMchId + ", subAppId=" + subAppId + ", secret=***]";
        }
    }

    // ==================== 支付 ====================

    /**
     * @param payMode   NATIVE 主扫 / MICROPAY 被扫
     * @param authCode  被扫时顾客付款码（不落库）
     */
    public record CreateRequest(String orderNo, String payMode, long amount, String currency, String description,
                                String authCode, String notifyUrl, LocalDate businessDate) {
    }

    /**
     * JSAPI（小程序 / 公众号内）下单结果：payParams 即 wx.requestPayment 参数
     * （appId、timeStamp、nonceStr、package、signType、paySign；模拟通道多一个 mock=true）。status：PAYING / FAILED
     */
    public record JsapiResult(String status, String channelTradeNo, java.util.Map<String, String> payParams, String failReason) {
    }

    /** status：PAYING / SUCCESS / FAILED */
    public record CreateResult(String status, String channelTradeNo, String codeUrl, String failReason) {
    }

    /** 已验签的回调：status SUCCESS / CLOSED */
    public record NotifyResult(String orderNo, String channelTradeNo, String status, long amount) {
    }

    /** status：NOT_FOUND / PAYING / SUCCESS / CLOSED / FAILED */
    public record QueryResult(String status, String channelTradeNo, long amount) {
    }

    /** @param notifyUrl 退款结果通知地址（真实微信通道用；为空则只靠查询收尾） */
    public record RefundRequest(String orderNo, String refundNo, long refundAmount, long totalAmount, String reason,
                                String notifyUrl) {
        public RefundRequest(String orderNo, String refundNo, long refundAmount, long totalAmount, String reason) {
            this(orderNo, refundNo, refundAmount, totalAmount, reason, null);
        }
    }

    /** 已验签的退款结果通知：status SUCCESS / CLOSED / ABNORMAL */
    public record RefundNotifyResult(String orderNo, String refundNo, String channelRefundId, String status, long amount) {
    }

    /** status：SUCCESS / PROCESSING / FAILED */
    public record RefundResult(String status, String channelRefundId, String failReason) {
    }

    public record ProfitShareReceiver(String account, long amount, String description) {
    }

    /**
     * 通道 / 平台对账单的一行
     *
     * @param type    PAY 支付 / REFUND 退款 / VERIFY 团购核销 / CANCEL 撤销核销
     * @param refNo   商户订单号（支付、退款）或券码（团购）
     * @param subNo   通道交易号 / 退款单号 / 核销流水号
     */
    public record StatementLine(String type, String refNo, String subNo, long amount) {
    }

    // ==================== 团购 ====================

    /** status：VALID 可用 / USED 已使用 / EXPIRED 过期 / NOT_FOUND 不存在 */
    public record CouponInfo(String code, String status, String dealId, String dealName, long amount) {
    }

    public record RedeemResult(boolean success, String verifyId, String failReason) {
    }

}
