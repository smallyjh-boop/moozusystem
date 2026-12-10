package cn.iocoder.yudao.module.app.wechat;

import cn.iocoder.yudao.module.app.framework.MiniCodes;

import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.PAY_NOTIFY_INVALID;

/**
 * 模拟小程序支付（默认）：下单返回 mock 调起参数；"支付成功"由调试接口 /app-api/wx-pay/mock/notify 触发
 * （仅 moozu.debug.app-pay-enabled=true 时加载），回调体为 JSON {outTradeNo, amount}，不验签。
 */
public class MockMiniPayGateway implements MiniPayGateway {

    private final String appId;

    public MockMiniPayGateway(String appId) {
        this.appId = appId;
    }

    @Override
    public String code() {
        return "MOCK";
    }

    @Override
    public PayParams prepay(PrepayRequest request) {
        String prepayId = "mock_prepay_" + request.outTradeNo();
        return new PayParams(appId, String.valueOf(System.currentTimeMillis() / 1000), MiniCodes.random(16),
                "prepay_id=" + prepayId, "RSA", "MOCK", prepayId, true);
    }

    @Override
    public PayNotify parseNotify(Map<String, String> headers, String body) {
        Map<String, Object> m = cn.iocoder.yudao.framework.common.util.json.JsonUtils.parseMap(body);
        if (m == null || m.get("outTradeNo") == null || m.get("amount") == null) {
            throw exception(PAY_NOTIFY_INVALID, "模拟回调缺少 outTradeNo / amount");
        }
        String no = String.valueOf(m.get("outTradeNo"));
        return new PayNotify(no, "mock_tx_" + no, ((Number) m.get("amount")).longValue(), true);
    }

}
