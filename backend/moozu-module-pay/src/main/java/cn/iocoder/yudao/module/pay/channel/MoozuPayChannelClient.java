package cn.iocoder.yudao.module.pay.channel;

import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 支付通道统一接口（服务商模式：服务商身份 + 子商户号）。真实实现（微信支付 v3 服务商、支付宝 ISV）接入前，
 * 模拟实现 {@code MockPayChannelClient}（微信 / 支付宝）；真实微信 v3 服务商实现 {@code WechatPayV3ChannelClient}
 * （经 {@code WechatPayModeRouter} 按子商户配置 mode=REAL / MOCK 选择，默认 MOCK）。
 *
 * 约定：网络 / 通道错误抛 ServiceException（PAY_CHANNEL_ERROR），调用方据此保持"支付中"等待查询，不得当作失败。
 */
public interface MoozuPayChannelClient {

    /** 通道编码：WECHAT / ALIPAY（同时是账单收款方式） */
    String channel();

    /** 下单：主扫返回二维码；被扫直接扣款（成功 / 支付中 / 失败） */
    CreateResult create(MerchantCredential merchant, CreateRequest request);

    /**
     * JSAPI 下单（小程序内付款，Q3 并入）：顾客在小程序里调 wx.requestPayment，回调 / 查询 / 退款与主扫相同。
     * 只有微信通道支持；默认不支持。
     *
     * @param payerAppId  顾客所在小程序的 AppID（服务商模式下为子商户关联的 sub_appid）
     * @param payerOpenId 顾客在该小程序的 openid
     */
    default JsapiResult createJsapi(MerchantCredential merchant, CreateRequest request, String payerAppId, String payerOpenId) {
        throw cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception(
                cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_MODE_INVALID, "JSAPI@" + channel());
    }

    /** 从回调原文取商户订单号（未验签，只用于定位订单和子商户凭据；之后必须 {@link #verifyNotify}） */
    String peekOrderNo(String body);

    /**
     * 回调原文里没有明文订单号时（真实微信回调的 resource 是密文）：用候选子商户凭据（本租户该通道全部配置）解密定位，
     * 仍未验签，之后必须 {@link #verifyNotify}。默认不支持（返回 null）。
     */
    default String peekOrderNo(String body, List<MerchantCredential> candidates) {
        return null;
    }

    /** 退款结果通知验签并解析（真实微信通道）；默认不支持 */
    default RefundNotifyResult verifyRefundNotify(MerchantCredential merchant, Map<String, String> headers, String body) {
        throw cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception(
                cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_MODE_INVALID, "REFUND_NOTIFY@" + channel());
    }

    /** 验签并解析回调；验签失败抛 PAY_NOTIFY_BAD_SIGN */
    NotifyResult verifyNotify(MerchantCredential merchant, Map<String, String> headers, String body);

    /** 回调处理成功后返回给通道的应答体 */
    String notifyAck();

    /** 主动查询（掉单补单） */
    QueryResult query(MerchantCredential merchant, String orderNo);

    /** 关单；已支付返回 false（调用方应按支付成功处理） */
    boolean close(MerchantCredential merchant, String orderNo);

    /** 原路退款（可部分、可多次） */
    RefundResult refund(MerchantCredential merchant, RefundRequest request);

    RefundResult queryRefund(MerchantCredential merchant, String orderNo, String refundNo);

    /** 分账（支付成功后） */
    void profitShare(MerchantCredential merchant, String orderNo, String shareNo, List<ProfitShareReceiver> receivers);

    /** 分账回退（退款前） */
    void profitShareReturn(MerchantCredential merchant, String orderNo, String shareNo, long amount);

    /** 下载对账单（按下单营业日） */
    List<StatementLine> statement(MerchantCredential merchant, LocalDate date);

}
