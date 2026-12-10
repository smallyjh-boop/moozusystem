package cn.iocoder.yudao.module.pay.channel.wechat;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.NotifyResult;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_NOTIFY_BAD_SIGN;

/**
 * 微信支付 v3 的签名 / 验签 / 回调解密（按官方文档，纯函数，单测用本地密钥对验证）。
 * 给真实的微信支付通道（MoozuPayChannelClient 的 WECHAT 实现，服务商模式）用；原来在 moozu-module-app 的
 * WechatPayV3Gateway，Q3 小程序支付并入收银通道后移到这里。
 * <ul>
 *     <li>请求签名：Authorization: WECHATPAY2-SHA256-RSA2048，签名串 = 方法\nURL\n时间戳\n随机串\n报文\n（商户私钥 SHA256withRSA）</li>
 *     <li>JSAPI 调起参数：paySign = 商户私钥签名（appId\ntimeStamp\nnonceStr\npackage\n），signType = RSA</li>
 *     <li>回调：微信支付公钥验 Wechatpay-Signature（时间戳\n随机串\n报文\n），时间戳偏差 ≤ 5 分钟；resource 用 APIv3 密钥 AEAD_AES_256_GCM 解密</li>
 * </ul>
 */
public final class WechatPayV3Support {

    private WechatPayV3Support() {
    }

    /** 请求头 Authorization 的值 */
    public static String authorization(PrivateKey merchantKey, String mchId, String serialNo, String method, String urlPath,
                                       String body) {
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = IdUtil.fastSimpleUUID();
        String signature = sign(merchantKey, method + "\n" + urlPath + "\n" + timestamp + "\n" + nonce + "\n" + body + "\n");
        return "WECHATPAY2-SHA256-RSA2048 mchid=\"" + mchId + "\",nonce_str=\"" + nonce + "\",signature=\"" + signature
                + "\",timestamp=\"" + timestamp + "\",serial_no=\"" + serialNo + "\"";
    }

    /** wx.requestPayment 参数 */
    public static Map<String, String> jsapiPayParams(String appId, PrivateKey merchantKey, String prepayId) {
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String nonce = IdUtil.fastSimpleUUID();
        String pkg = "prepay_id=" + prepayId;
        Map<String, String> m = new LinkedHashMap<>();
        m.put("appId", appId);
        m.put("timeStamp", ts);
        m.put("nonceStr", nonce);
        m.put("package", pkg);
        m.put("signType", "RSA");
        m.put("paySign", sign(merchantKey, appId + "\n" + ts + "\n" + nonce + "\n" + pkg + "\n"));
        return m;
    }

    /** 回调验签（Wechatpay-Timestamp / Nonce / Signature 头）；失败抛 PAY_NOTIFY_BAD_SIGN */
    public static void verifyNotify(PublicKey platformKey, String timestamp, String nonce, String signature, String body,
                                    Instant now) {
        if (StrUtil.hasBlank(timestamp, nonce, signature)) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        if (Math.abs(now.getEpochSecond() - ts) > 300) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        try {
            Signature v = Signature.getInstance("SHA256withRSA");
            v.initVerify(platformKey);
            v.update((timestamp + "\n" + nonce + "\n" + body + "\n").getBytes(StandardCharsets.UTF_8));
            if (!v.verify(Base64.getDecoder().decode(signature))) {
                throw exception(PAY_NOTIFY_BAD_SIGN);
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
    }

    /** 解密支付回调 resource → 订单号、微信支付单号、状态（SUCCESS / CLOSED …）、金额 */
    @SuppressWarnings("unchecked")
    public static NotifyResult decryptNotify(String apiV3Key, String body) {
        Map<String, Object> m = JsonUtils.parseMap(body);
        Map<String, Object> resource = m == null ? null : (Map<String, Object>) m.get("resource");
        if (resource == null || !"AEAD_AES_256_GCM".equals(resource.get("algorithm"))) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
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
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        Map<String, Object> tx = JsonUtils.parseMap(plain);
        Map<String, Object> amount = (Map<String, Object>) tx.get("amount");
        String state = String.valueOf(tx.get("trade_state"));
        return new NotifyResult((String) tx.get("out_trade_no"), (String) tx.get("transaction_id"),
                "SUCCESS".equals(state) ? "SUCCESS" : state, amount == null ? 0 : ((Number) amount.get("total")).longValue());
    }

    public static String sign(PrivateKey key, String message) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(key);
            s.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 商户 API 私钥（PKCS#8 PEM） */
    public static PrivateKey loadPrivateKey(String pem) {
        try {
            byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", ""));
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("商户私钥格式不对（需 PKCS#8 PEM）", e);
        }
    }

    /** 微信支付公钥（X.509 PEM） */
    public static PublicKey loadPublicKey(String pem) {
        try {
            byte[] der = Base64.getMimeDecoder().decode(pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", ""));
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("微信支付公钥格式不对（需 X.509 PEM）", e);
        }
    }

}
