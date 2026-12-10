package cn.iocoder.yudao.module.app.wechat;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.framework.MiniCodes;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.PAY_NOTIFY_INVALID;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.WX_API_ERROR;

/**
 * 微信支付 v3 JSAPI（小程序）真实实现，默认不启用（moozu.app.wechat.pay.mode=WXPAY_V3）。按官方文档：
 * <ul>
 *     <li>下单：POST https://api.mch.weixin.qq.com/v3/pay/transactions/jsapi，请求签名
 *     Authorization: WECHATPAY2-SHA256-RSA2048（商户私钥 SHA256withRSA，签名串 = 方法\nURL\n时间戳\n随机串\n报文\n）</li>
 *     <li>调起参数：paySign = 商户私钥签名（appId\ntimeStamp\nnonceStr\npackage\n），signType = RSA</li>
 *     <li>回调：用"微信支付公钥"验 Wechatpay-Signature（时间戳\n随机串\n报文\n），时间戳偏差 ≤ 5 分钟；
 *     resource 用 APIv3 密钥 AEAD_AES_256_GCM 解密</li>
 * </ul>
 * 商户私钥、微信支付公钥从文件路径读取（由密钥管理挂载），APIv3 密钥从环境变量 MOOZU_WXPAY_API_V3_KEY 注入。
 * 只支持人民币（微信支付 JSAPI 境内商户）；海外门店走 M 的其他通道。
 */
public class WechatPayV3Gateway implements MiniPayGateway {

    static final String HOST = "https://api.mch.weixin.qq.com";
    static final String JSAPI_PATH = "/v3/pay/transactions/jsapi";

    private final String appId;
    private final MiniAppProperties.Pay config;
    private final PrivateKey merchantKey;
    private final PublicKey platformKey;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public WechatPayV3Gateway(String appId, MiniAppProperties.Pay config) {
        this.appId = appId;
        this.config = config;
        if (StrUtil.hasBlank(config.getMchId(), config.getMchSerialNo(), config.getPrivateKeyPath(), config.getApiV3Key(),
                config.getPlatformPublicKeyPath(), config.getNotifyBaseUrl())) {
            throw new IllegalStateException("WXPAY_V3 需要 mch-id、mch-serial-no、private-key-path、api-v3-key、"
                    + "platform-public-key-path、notify-base-url");
        }
        try {
            this.merchantKey = loadPrivateKey(Files.readString(Path.of(config.getPrivateKeyPath())));
            this.platformKey = loadPublicKey(Files.readString(Path.of(config.getPlatformPublicKeyPath())));
        } catch (IOException e) {
            throw new IllegalStateException("读取商户私钥 / 微信支付公钥失败", e);
        }
    }

    @Override
    public String code() {
        return "WXPAY_V3";
    }

    @Override
    public PayParams prepay(PrepayRequest request) {
        if (!"CNY".equals(request.currency())) {
            throw exception(WX_API_ERROR, "微信支付 JSAPI 只支持 CNY");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appid", appId);
        body.put("mchid", config.getMchId());
        body.put("description", request.description());
        body.put("out_trade_no", request.outTradeNo());
        body.put("notify_url", request.notifyUrl());
        body.put("amount", Map.of("total", request.amount(), "currency", "CNY"));
        body.put("payer", Map.of("openid", request.openId()));
        String json = JsonUtils.toJsonString(body);
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = MiniCodes.random(32);
        String signature = sign(merchantKey, "POST\n" + JSAPI_PATH + "\n" + timestamp + "\n" + nonce + "\n" + json + "\n");
        String auth = "WECHATPAY2-SHA256-RSA2048 mchid=\"" + config.getMchId() + "\",nonce_str=\"" + nonce
                + "\",signature=\"" + signature + "\",timestamp=\"" + timestamp + "\",serial_no=\"" + config.getMchSerialNo() + "\"";
        HttpRequest req = HttpRequest.newBuilder(URI.create(HOST + JSAPI_PATH))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", auth)
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        Map<String, Object> resp;
        try {
            HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
            resp = JsonUtils.parseMap(r.body());
            if (r.statusCode() / 100 != 2 || resp == null || resp.get("prepay_id") == null) {
                throw exception(WX_API_ERROR, "HTTP " + r.statusCode() + " " + (resp == null ? "" : resp.get("message")));
            }
        } catch (IOException e) {
            throw exception(WX_API_ERROR, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw exception(WX_API_ERROR, "interrupted");
        }
        return payParams(appId, merchantKey, (String) resp.get("prepay_id"));
    }

    /** 生成调起参数（paySign 签名串 = appId\ntimeStamp\nnonceStr\npackage\n） */
    static PayParams payParams(String appId, PrivateKey key, String prepayId) {
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String nonce = MiniCodes.random(32);
        String pkg = "prepay_id=" + prepayId;
        String paySign = sign(key, appId + "\n" + ts + "\n" + nonce + "\n" + pkg + "\n");
        return new PayParams(appId, ts, nonce, pkg, "RSA", paySign, prepayId, false);
    }

    @Override
    public PayNotify parseNotify(Map<String, String> headers, String body) {
        Map<String, String> h = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        h.putAll(headers);
        verifyNotify(platformKey, h.get("Wechatpay-Timestamp"), h.get("Wechatpay-Nonce"), h.get("Wechatpay-Signature"),
                body, Instant.now());
        return decryptNotify(config.getApiV3Key(), body);
    }

    static void verifyNotify(PublicKey key, String timestamp, String nonce, String signature, String body, Instant now) {
        if (StrUtil.hasBlank(timestamp, nonce, signature)) {
            throw exception(PAY_NOTIFY_INVALID, "缺少签名头");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw exception(PAY_NOTIFY_INVALID, "时间戳格式");
        }
        if (Math.abs(now.getEpochSecond() - ts) > 300) {
            throw exception(PAY_NOTIFY_INVALID, "时间戳偏差过大");
        }
        try {
            Signature v = Signature.getInstance("SHA256withRSA");
            v.initVerify(key);
            v.update((timestamp + "\n" + nonce + "\n" + body + "\n").getBytes(StandardCharsets.UTF_8));
            if (!v.verify(Base64.getDecoder().decode(signature))) {
                throw exception(PAY_NOTIFY_INVALID, "签名不符");
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw exception(PAY_NOTIFY_INVALID, "签名校验异常");
        }
    }

    @SuppressWarnings("unchecked")
    static PayNotify decryptNotify(String apiV3Key, String body) {
        Map<String, Object> m = JsonUtils.parseMap(body);
        Map<String, Object> resource = m == null ? null : (Map<String, Object>) m.get("resource");
        if (resource == null || !"AEAD_AES_256_GCM".equals(resource.get("algorithm"))) {
            throw exception(PAY_NOTIFY_INVALID, "resource 缺失或算法不支持");
        }
        String plain;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(apiV3Key.getBytes(StandardCharsets.UTF_8), "AES"),
                    new GCMParameterSpec(128, String.valueOf(resource.get("nonce")).getBytes(StandardCharsets.UTF_8)));
            Object ad = resource.get("associated_data");
            if (ad != null) {
                cipher.updateAAD(String.valueOf(ad).getBytes(StandardCharsets.UTF_8));
            }
            plain = new String(cipher.doFinal(Base64.getDecoder().decode(String.valueOf(resource.get("ciphertext")))),
                    StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw exception(PAY_NOTIFY_INVALID, "解密失败");
        }
        Map<String, Object> tx = JsonUtils.parseMap(plain);
        Map<String, Object> amount = (Map<String, Object>) tx.get("amount");
        return new PayNotify((String) tx.get("out_trade_no"), (String) tx.get("transaction_id"),
                amount == null ? 0 : ((Number) amount.get("total")).longValue(), "SUCCESS".equals(tx.get("trade_state")));
    }

    static String sign(PrivateKey key, String message) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(key);
            s.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static PrivateKey loadPrivateKey(String pem) {
        try {
            byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", ""));
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("商户私钥格式不对（需 PKCS#8 PEM）", e);
        }
    }

    static PublicKey loadPublicKey(String pem) {
        try {
            byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", ""));
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("微信支付公钥格式不对（需 X.509 PEM）", e);
        }
    }

}
