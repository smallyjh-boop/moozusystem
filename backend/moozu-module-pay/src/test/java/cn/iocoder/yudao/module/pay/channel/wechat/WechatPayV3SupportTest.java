package cn.iocoder.yudao.module.pay.channel.wechat;

import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.NotifyResult;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 微信支付 v3 的签名 / 验签 / 回调解密（不联网，用本地生成的密钥对模拟商户与微信支付） */
class WechatPayV3SupportTest {

    static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    static KeyPair merchant;
    static KeyPair platform;

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        merchant = g.generateKeyPair();
        platform = g.generateKeyPair();
    }

    @Test
    void paySignVerifiesWithMerchantPublicKey() throws Exception {
        Map<String, String> p = WechatPayV3Support.jsapiPayParams("wx123", merchant.getPrivate(), "wx_prepay_1");
        assertEquals("prepay_id=wx_prepay_1", p.get("package"));
        assertEquals("RSA", p.get("signType"));
        Signature v = Signature.getInstance("SHA256withRSA");
        v.initVerify(merchant.getPublic());
        v.update(("wx123\n" + p.get("timeStamp") + "\n" + p.get("nonceStr") + "\n" + p.get("package") + "\n").getBytes(StandardCharsets.UTF_8));
        assertTrue(v.verify(Base64.getDecoder().decode(p.get("paySign"))));
    }

    @Test
    void pemRoundTrip() {
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(merchant.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n";
        assertNotNull(WechatPayV3Support.loadPrivateKey(pem));
        String pub = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(platform.getPublic().getEncoded()) + "\n-----END PUBLIC KEY-----\n";
        assertEquals(platform.getPublic(), WechatPayV3Support.loadPublicKey(pub));
    }

    @Test
    void notifyVerifyAndDecrypt() throws Exception {
        String body = notifyBody("SUCCESS", 39600);
        long ts = Instant.now().getEpochSecond();
        String sig = WechatPayV3Support.sign(platform.getPrivate(), ts + "\nnonce1\n" + body + "\n");
        WechatPayV3Support.verifyNotify(platform.getPublic(), String.valueOf(ts), "nonce1", sig, body, Instant.now());
        NotifyResult n = WechatPayV3Support.decryptNotify(API_V3_KEY, body);
        assertEquals("S1_O1", n.orderNo());
        assertEquals("4200000001", n.channelTradeNo());
        assertEquals(39600, n.amount());
        assertEquals("SUCCESS", n.status());

        // 改报文 / 换公钥 / 过期时间戳 都拒绝
        assertThrows(ServiceException.class, () -> WechatPayV3Support.verifyNotify(platform.getPublic(),
                String.valueOf(ts), "nonce1", sig, body.replace("evt1", "evt2"), Instant.now()));
        assertThrows(ServiceException.class, () -> WechatPayV3Support.verifyNotify(merchant.getPublic(),
                String.valueOf(ts), "nonce1", sig, body, Instant.now()));
        assertThrows(ServiceException.class, () -> WechatPayV3Support.verifyNotify(platform.getPublic(),
                String.valueOf(ts), "nonce1", sig, body, Instant.now().plusSeconds(600)));
        assertThrows(ServiceException.class, () -> WechatPayV3Support.verifyNotify(platform.getPublic(),
                null, "nonce1", sig, body, Instant.now()));
        assertThrows(ServiceException.class, () -> WechatPayV3Support.decryptNotify("x".repeat(32), body), "APIv3 密钥不对解不开");
    }

    @Test
    void failedTradeStateIsNotSuccess() throws Exception {
        assertEquals("CLOSED", WechatPayV3Support.decryptNotify(API_V3_KEY, notifyBody("CLOSED", 100)).status());
    }

    private static String notifyBody(String state, long total) throws Exception {
        String plain = JsonUtils.toJsonString(Map.of("out_trade_no", "S1_O1", "transaction_id", "4200000001",
                "trade_state", state, "amount", Map.of("total", total, "currency", "CNY")));
        String nonce = "abcdefghijkl";
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(API_V3_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        c.updateAAD("transaction".getBytes(StandardCharsets.UTF_8));
        String ct = Base64.getEncoder().encodeToString(c.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        return JsonUtils.toJsonString(Map.of("id", "evt1", "event_type", "TRANSACTION.SUCCESS", "resource",
                Map.of("algorithm", "AEAD_AES_256_GCM", "ciphertext", ct, "associated_data", "transaction", "nonce", nonce)));
    }

}
