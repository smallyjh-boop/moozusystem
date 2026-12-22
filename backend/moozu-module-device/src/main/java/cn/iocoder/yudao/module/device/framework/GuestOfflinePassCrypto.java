package cn.iocoder.yudao.module.device.framework;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * 断网点单凭证（安全审查 G1）：顾客在线扫包房码时签发，网关断网时用自己的设备密钥验签（gateway/internal/guestpass）。
 * 不向网关下发任何云端共享密钥：云端能由设备主密钥算出该网关的设备密钥，网关本地持有同一设备密钥。
 *
 * <pre>
 * 子密钥 = hex(HMAC-SHA256(设备密钥, "moozu-guest-offline-pass|v1"))
 * 载荷   = "v1|租户|门店|网关设备编号|会话|包房|过期毫秒"                  （会话凭证）
 *        = "v1|租户|门店|网关设备编号|LOCAL|包房|过期毫秒|签发毫秒"       （包房级凭证 G2：网关断网、云端没有该房会话时签发）
 * 凭证   = base64url(载荷) "." base64url(HMAC-SHA256(子密钥, base64url(载荷)))   （base64url 不带填充）
 * </pre>
 * 共享测试向量：src/test/resources/guest-offline-pass/vectors.json（Go 网关测试读同一份）。
 */
public final class GuestOfflinePassCrypto {

    public static final String VERSION = "v1";
    private static final String DERIVE_LABEL = "moozu-guest-offline-pass|v1";

    private GuestOfflinePassCrypto() {
    }

    /** 凭证内容 */
    public record Pass(Long tenantId, Long storeId, String gatewayCode, Long sessionId, Long roomId, long expiresAtMs) {
    }

    /** 包房级凭证内容（G2）：会话字段固定 LOCAL；网关只接受断网期间本地开台、云端还不知道的会话，且签发时间不早于开台时间 - 容差 */
    public record RoomPass(Long tenantId, Long storeId, String gatewayCode, Long roomId, long expiresAtMs, long issuedAtMs) {
    }

    public static final String LOCAL_SESSION = "LOCAL";

    public static String roomPayload(RoomPass p) {
        return String.join("|", VERSION, String.valueOf(p.tenantId()), String.valueOf(p.storeId()), p.gatewayCode(),
                LOCAL_SESSION, String.valueOf(p.roomId()), String.valueOf(p.expiresAtMs()), String.valueOf(p.issuedAtMs()));
    }

    public static String signRoom(String deviceSecret, RoomPass p) {
        String body = b64(roomPayload(p).getBytes(StandardCharsets.UTF_8));
        return body + "." + b64(mac(deriveKey(deviceSecret), body));
    }

    /** 包房级凭证验签（测试与排障）；不通过或不是包房级凭证返回 null */
    public static RoomPass verifyRoom(String deviceSecret, String token) {
        String[] f = verifiedFields(deviceSecret, token);
        if (f == null || f.length != 8 || !LOCAL_SESSION.equals(f[4])) {
            return null;
        }
        try {
            return new RoomPass(Long.valueOf(f[1]), Long.valueOf(f[2]), f[3], Long.valueOf(f[5]), Long.parseLong(f[6]),
                    Long.parseLong(f[7]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String deriveKey(String deviceSecret) {
        return DeviceCrypto.hmacHex(deviceSecret, DERIVE_LABEL);
    }

    /**
     * 包房桌贴码（断网码）的包房密钥：hex(HMAC(子密钥, "room-sticker|包房"))[:20]，与 Go 端 guestpass.StickerKey 一致。
     * 网关设备密钥轮换后随之改变，旧贴纸失效。
     */
    public static String stickerKey(String deviceSecret, long roomId) {
        if (deviceSecret == null || deviceSecret.isEmpty()) {
            throw new IllegalArgumentException("网关设备密钥为空");
        }
        return DeviceCrypto.hmacHex(deriveKey(deviceSecret), "room-sticker|" + roomId).substring(0, 20);
    }

    public static String payload(Pass p) {
        return String.join("|", VERSION, String.valueOf(p.tenantId()), String.valueOf(p.storeId()), p.gatewayCode(),
                String.valueOf(p.sessionId()), String.valueOf(p.roomId()), String.valueOf(p.expiresAtMs()));
    }

    public static String sign(String deviceSecret, Pass p) {
        String body = b64(payload(p).getBytes(StandardCharsets.UTF_8));
        return body + "." + b64(mac(deriveKey(deviceSecret), body));
    }

    /** 只验格式与签名（云端用于测试与排障；网关侧另有 Go 实现）；不通过或不是会话凭证返回 null */
    public static Pass verify(String deviceSecret, String token) {
        String[] f = verifiedFields(deviceSecret, token);
        if (f == null || f.length != 7) {
            return null;
        }
        try {
            return new Pass(Long.valueOf(f[1]), Long.valueOf(f[2]), f[3], Long.valueOf(f[4]), Long.valueOf(f[5]),
                    Long.parseLong(f[6]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String[] verifiedFields(String deviceSecret, String token) {
        if (deviceSecret == null || deviceSecret.isEmpty() || token == null || token.isBlank() || token.length() > 512) {
            return null;
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1) {
            return null;
        }
        String body = token.substring(0, dot);
        try {
            byte[] sig = Base64.getUrlDecoder().decode(token.substring(dot + 1));
            if (!MessageDigest.isEqual(sig, mac(deriveKey(deviceSecret), body))) {
                return null;
            }
            String[] f = new String(Base64.getUrlDecoder().decode(body), StandardCharsets.UTF_8).split("\\|", -1);
            return VERSION.equals(f[0]) ? f : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] mac(String key, String text) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return m.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
