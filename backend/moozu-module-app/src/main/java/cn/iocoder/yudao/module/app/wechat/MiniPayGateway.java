package cn.iocoder.yudao.module.app.wechat;

import java.util.Map;

/**
 * 小程序支付调起适配接口：前端 uni.requestPayment 的参数由后端给。
 * <p>
 * 实现：{@link MockMiniPayGateway}（默认）、{@link WechatPayV3Gateway}（moozu.app.wechat.pay.mode=WXPAY_V3，按微信支付 v3 JSAPI 官方接口）。
 * 合并时由主线接到 M 的统一支付通道（同一接口、换实现即可）。
 */
public interface MiniPayGateway {

    /** MOCK / WXPAY_V3 */
    String code();

    /** 下单并生成调起参数 */
    PayParams prepay(PrepayRequest request);

    /** 校验并解析支付结果回调（验签 + 解密）；校验失败抛异常 */
    PayNotify parseNotify(Map<String, String> headers, String body);

    record PrepayRequest(String outTradeNo, long amount, String currency, String description, String openId,
                         String notifyUrl) {
    }

    /**
     * uni.requestPayment / wx.requestPayment 参数（字段名与微信一致；package 是 Java 关键字，用 packageValue，前端映射）。
     * mock = true 时前端不调微信，走模拟确认。
     */
    record PayParams(String appId, String timeStamp, String nonceStr, String packageValue, String signType,
                     String paySign, String prepayId, boolean mock) {
    }

    record PayNotify(String outTradeNo, String transactionId, long amount, boolean success) {
    }

}
