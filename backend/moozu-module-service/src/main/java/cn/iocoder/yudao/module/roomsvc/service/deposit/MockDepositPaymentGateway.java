package cn.iocoder.yudao.module.roomsvc.service.deposit;

import cn.hutool.core.util.StrUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

/**
 * 模拟定金支付通道（仅本地开发 / 端到端：moozu.debug.mock-payment-enabled=true 时加载，生产不得开启）。
 * 下单返回支付单号 MOCK-...；"顾客付款"由端到端脚本调用模拟回调接口（带 HMAC 签名，密钥 moozu.service.mock-pay-secret）。
 */
@Component
@ConditionalOnProperty(prefix = "moozu.debug", name = "mock-payment-enabled", havingValue = "true")
public class MockDepositPaymentGateway implements DepositPaymentGateway {

    public static final String CHANNEL = "ONLINE";

    @Value("${moozu.service.mock-pay-secret:}")
    private String mockPaySecret;

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public Intent create(long tenantId, long storeId, long reservationId, String reservationNo, long amount, String currency) {
        String ref = "MOCK-" + UUID.randomUUID().toString().replace("-", "");
        return new Intent(ref, "https://pay.example.invalid/mock/" + ref + "?amount=" + amount + "&currency=" + currency);
    }

    @Override
    public boolean refund(String paymentRef, long amount, String currency) {
        return true;
    }

    /** 模拟回调验签：HMAC-SHA256(密钥, 支付单号|金额) 十六进制 */
    public boolean verify(String paymentRef, long amount, String sign) {
        if (StrUtil.hasBlank(mockPaySecret, paymentRef, sign)) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(mockPaySecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = HexFormat.of().formatHex(mac.doFinal((paymentRef + "|" + amount).getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), sign.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
