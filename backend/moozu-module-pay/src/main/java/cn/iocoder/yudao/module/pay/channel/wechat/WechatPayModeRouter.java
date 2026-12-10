package cn.iocoder.yudao.module.pay.channel.wechat;

import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.MERCHANT_CHANNEL_INVALID;

/**
 * 微信通道按子商户配置选实现：密钥 JSON 的 mode=REAL → 真实 v3 服务商通道；其余（默认）→ 模拟通道（未加载模拟通道则报"未接入"）。
 * 只在 moozu.pay.wechat.enabled=true 时加载；实现 Ordered 最高优先，注册表按通道编码取到的是它。
 */
public class WechatPayModeRouter implements MoozuPayChannelClient, Ordered {

    private final WechatPayV3ChannelClient real;
    private final ObjectProvider<MoozuPayChannelClient> all;

    public WechatPayModeRouter(WechatPayV3ChannelClient real, ObjectProvider<MoozuPayChannelClient> all) {
        this.real = real;
        this.all = all;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public String channel() {
        return MoozuPayMethods.WECHAT;
    }

    private MoozuPayChannelClient mock() {
        return all.orderedStream().filter(c -> c != this && MoozuPayMethods.WECHAT.equals(c.channel())).findFirst()
                .orElseThrow(() -> exception(MERCHANT_CHANNEL_INVALID, "WECHAT（子商户为模拟模式，但未加载模拟通道）"));
    }

    private MoozuPayChannelClient of(MerchantCredential m) {
        return WechatPayV3Config.isReal(m) ? real : mock();
    }

    @Override
    public CreateResult create(MerchantCredential merchant, CreateRequest request) {
        return of(merchant).create(merchant, request);
    }

    @Override
    public JsapiResult createJsapi(MerchantCredential merchant, CreateRequest request, String payerAppId, String payerOpenId) {
        return of(merchant).createJsapi(merchant, request, payerAppId, payerOpenId);
    }

    @Override
    public String peekOrderNo(String body) {
        return all.orderedStream().filter(c -> c != this && MoozuPayMethods.WECHAT.equals(c.channel())).findFirst()
                .map(c -> c.peekOrderNo(body)).orElse(null);
    }

    @Override
    public String peekOrderNo(String body, List<MerchantCredential> candidates) {
        return real.peekOrderNo(body, candidates.stream().filter(WechatPayV3Config::isReal).toList());
    }

    @Override
    public NotifyResult verifyNotify(MerchantCredential merchant, Map<String, String> headers, String body) {
        return of(merchant).verifyNotify(merchant, headers, body);
    }

    @Override
    public RefundNotifyResult verifyRefundNotify(MerchantCredential merchant, Map<String, String> headers, String body) {
        return of(merchant).verifyRefundNotify(merchant, headers, body);
    }

    /**
     * 回调应答：微信 v3 只看 HTTP 200/204、不看应答体，所以加载了模拟通道时沿用模拟通道的应答（SUCCESS），
     * 否则用 v3 的 JSON 应答。
     */
    @Override
    public String notifyAck() {
        return all.orderedStream().filter(c -> c != this && MoozuPayMethods.WECHAT.equals(c.channel())).findFirst()
                .map(MoozuPayChannelClient::notifyAck).orElseGet(real::notifyAck);
    }

    @Override
    public QueryResult query(MerchantCredential merchant, String orderNo) {
        return of(merchant).query(merchant, orderNo);
    }

    @Override
    public boolean close(MerchantCredential merchant, String orderNo) {
        return of(merchant).close(merchant, orderNo);
    }

    @Override
    public RefundResult refund(MerchantCredential merchant, RefundRequest request) {
        return of(merchant).refund(merchant, request);
    }

    @Override
    public RefundResult queryRefund(MerchantCredential merchant, String orderNo, String refundNo) {
        return of(merchant).queryRefund(merchant, orderNo, refundNo);
    }

    @Override
    public void profitShare(MerchantCredential merchant, String orderNo, String shareNo, List<ProfitShareReceiver> receivers) {
        of(merchant).profitShare(merchant, orderNo, shareNo, receivers);
    }

    @Override
    public void profitShareReturn(MerchantCredential merchant, String orderNo, String shareNo, long amount) {
        of(merchant).profitShareReturn(merchant, orderNo, shareNo, amount);
    }

    @Override
    public List<StatementLine> statement(MerchantCredential merchant, LocalDate date) {
        return of(merchant).statement(merchant, date);
    }

}
