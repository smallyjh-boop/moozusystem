package cn.iocoder.yudao.module.device.framework;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 设备密钥派生与请求签名（Java / Go 网关 / Kotlin 播放盒 / Python 端到端用同一算法，测试向量见 DeviceCryptoTest）。
 *
 * <pre>
 * 设备密钥 = hex(HMAC-SHA256(主密钥, "moozu-device|租户|门店|设备编号|密钥版本"))
 * 签名     = hex(HMAC-SHA256(设备密钥, 设备编号 \n 门店 \n ts \n nonce \n METHOD \n URI \n hex(SHA256(请求体))))
 * </pre>
 * 与点歌层（moozu-module-karaoke）的播放盒签名格式相同（请求头、签名串一致），只是派生前缀不同，主线合并后可统一设备身份。
 * MQTT 上行消息：METHOD 固定为 "MQTT"，URI 为主题。
 */
public final class DeviceCrypto {

    private DeviceCrypto() {
    }

    public static String deriveSecret(String masterKey, Long tenantId, Long storeId, String deviceCode, int secretVersion) {
        return hmacHex(masterKey, "moozu-device|" + tenantId + "|" + storeId + "|" + deviceCode + "|" + secretVersion);
    }

    public static String sign(String secret, String deviceCode, Long storeId, long tsMs, String nonce, String method,
                              String uri, byte[] body) {
        String text = deviceCode + "\n" + storeId + "\n" + tsMs + "\n" + nonce + "\n" + method.toUpperCase() + "\n"
                + uri + "\n" + sha256Hex(body == null ? new byte[0] : body);
        return hmacHex(secret, text);
    }

    public static boolean constantTimeEquals(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                actual.toLowerCase().getBytes(StandardCharsets.US_ASCII));
    }

    public static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String hmacHex(String key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
