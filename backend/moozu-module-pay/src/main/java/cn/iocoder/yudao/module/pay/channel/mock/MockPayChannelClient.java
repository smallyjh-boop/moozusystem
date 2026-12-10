package cn.iocoder.yudao.module.pay.channel.mock;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;

import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_CHANNEL_ERROR;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_NOTIFY_BAD_SIGN;

/**
 * 模拟支付通道（微信 / 支付宝各一个实例，见 {@link MockChannelConfiguration}）：行为委托给 {@link MockPayPlatform}。
 * 回调验签：请求头 X-Mock-Signature = HMAC-SHA256(子商户密钥, 原文)，常量时间比较；原文里的子商户号必须与订单一致。
 */
public class MockPayChannelClient implements MoozuPayChannelClient {

    private final String channel;
    private final MockPayPlatform platform;

    public MockPayChannelClient(String channel, MockPayPlatform platform) {
        this.channel = channel;
        this.platform = platform;
    }

    @Override
    public String channel() {
        return channel;
    }

    @Override
    public CreateResult create(MerchantCredential merchant, CreateRequest request) {
        return platform.create(channel, merchant, request);
    }

    /** 模拟 JSAPI：平台侧建一笔支付中的订单，返回 mock 调起参数（paySign = MOCK，顾客"付款"走调试接口） */
    @Override
    public JsapiResult createJsapi(MerchantCredential merchant, CreateRequest request, String payerAppId, String payerOpenId) {
        if (!"WECHAT".equals(channel)) {
            return MoozuPayChannelClient.super.createJsapi(merchant, request, payerAppId, payerOpenId);
        }
        CreateResult r = platform.create(channel, merchant, request);
        java.util.Map<String, String> params = new java.util.LinkedHashMap<>();
        params.put("appId", payerAppId);
        params.put("timeStamp", String.valueOf(System.currentTimeMillis() / 1000));
        params.put("nonceStr", cn.hutool.core.util.IdUtil.fastSimpleUUID());
        params.put("package", "prepay_id=mock_" + request.orderNo());
        params.put("signType", "RSA");
        params.put("paySign", "MOCK");
        params.put("mock", "true");
        return new JsapiResult(r.status(), r.channelTradeNo(), params, r.failReason());
    }

    @Override
    public String peekOrderNo(String body) {
        try {
            Map<String, Object> node = JsonUtils.parseMap(body);
            return node == null || node.get("orderNo") == null ? null : String.valueOf(node.get("orderNo"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public NotifyResult verifyNotify(MerchantCredential merchant, Map<String, String> headers, String body) {
        String sign = headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(MockPayPlatform.SIGN_HEADER))
                .map(Map.Entry::getValue).findFirst().orElse(null);
        if (sign == null || merchant.secret() == null || !MessageDigest.isEqual(
                MockPayPlatform.sign(merchant.secret(), body).getBytes(StandardCharsets.UTF_8),
                sign.getBytes(StandardCharsets.UTF_8))) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        Map<String, Object> node = JsonUtils.parseMap(body);
        if (!merchant.subMchId().equals(String.valueOf(node.get("subMchId")))) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        return new NotifyResult(String.valueOf(node.get("orderNo")), String.valueOf(node.get("channelTradeNo")),
                String.valueOf(node.get("status")), ((Number) node.get("amount")).longValue());
    }

    @Override
    public String notifyAck() {
        return "SUCCESS";
    }

    @Override
    public QueryResult query(MerchantCredential merchant, String orderNo) {
        return platform.query(channel, merchant.subMchId(), orderNo);
    }

    @Override
    public boolean close(MerchantCredential merchant, String orderNo) {
        return platform.close(channel, merchant.subMchId(), orderNo);
    }

    @Override
    public RefundResult refund(MerchantCredential merchant, RefundRequest request) {
        return platform.refund(channel, merchant.subMchId(), request);
    }

    @Override
    public RefundResult queryRefund(MerchantCredential merchant, String orderNo, String refundNo) {
        return platform.queryRefund(channel, merchant.subMchId(), orderNo, refundNo);
    }

    @Override
    public void profitShare(MerchantCredential merchant, String orderNo, String shareNo, List<ProfitShareReceiver> receivers) {
        try {
            platform.profitShare(channel, merchant.subMchId(), orderNo, shareNo,
                    receivers.stream().mapToLong(ProfitShareReceiver::amount).sum());
        } catch (IllegalStateException e) {
            throw exception(PAY_CHANNEL_ERROR, e.getMessage());
        }
    }

    @Override
    public void profitShareReturn(MerchantCredential merchant, String orderNo, String shareNo, long amount) {
        platform.profitShareReturn(channel, merchant.subMchId(), orderNo, shareNo);
    }

    @Override
    public List<StatementLine> statement(MerchantCredential merchant, LocalDate date) {
        return platform.payStatement(channel, merchant.subMchId(), date);
    }

}
