package cn.iocoder.yudao.module.device.framework;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;

/**
 * 员工断网凭证（H2，安全审查 S17）：员工在线登录时签发，断网时员工页 / 小程序对每个请求签名，网关用自己的设备密钥验
 * （gateway/internal/staffpass）。凭证在店内 http 上是明文，所以不是 bearer：另给员工本人一个 key，请求必须用 key 签名。
 *
 * <pre>
 * 子密钥 = hex(HMAC-SHA256(设备密钥, "moozu-staff-offline-pass|v1"))   （与顾客点单凭证不同的派生标签，两种凭证不能互用）
 * 载荷   = "s1|租户|门店|网关设备编号|用户编号|技师编号（0 = 不是技师）|权限|签发毫秒|过期毫秒|base64url(显示名)|base64url(返回来源)"
 * 凭证   = base64url(载荷) "." base64url(HMAC-SHA256(子密钥, base64url(载荷)))
 * key    = hex(HMAC-SHA256(子密钥, 凭证))
 * </pre>
 * 共享测试向量：src/test/resources/staff-offline-pass/vectors.json（Go 网关、网关员工页、小程序读同一份）。
 */
public final class StaffOfflinePassCrypto {

    public static final String VERSION = "s1";
    private static final String DERIVE_LABEL = "moozu-staff-offline-pass|v1";

    private StaffOfflinePassCrypto() {
    }

    /**
     * @param technicianId 技师编号；不是技师为 0
     * @param perms        权限代码（见 GatewayStaffPassService）
     * @param returnOrigin 网络恢复后允许返回的页面来源；没有为空串
     */
    public record Pass(Long tenantId, Long storeId, String gatewayCode, Long userId, long technicianId, List<String> perms,
                       long issuedAtMs, long expiresAtMs, String name, String returnOrigin) {
    }

    public static String deriveKey(String deviceSecret) {
        return DeviceCrypto.hmacHex(deviceSecret, DERIVE_LABEL);
    }

    public static String payload(Pass p) {
        return String.join("|", VERSION, String.valueOf(p.tenantId()), String.valueOf(p.storeId()), p.gatewayCode(),
                String.valueOf(p.userId()), String.valueOf(p.technicianId()), String.join(",", p.perms()),
                String.valueOf(p.issuedAtMs()), String.valueOf(p.expiresAtMs()), b64(utf8(p.name())), b64(utf8(p.returnOrigin())));
    }

    public static String sign(String deviceSecret, Pass p) {
        String body = b64(utf8(payload(p)));
        return body + "." + b64(mac(deriveKey(deviceSecret), body));
    }

    /** 凭证对应的本人 key：只随签发接口返回给本人 */
    public static String key(String deviceSecret, String pass) {
        return DeviceCrypto.hmacHex(deriveKey(deviceSecret), pass);
    }

    /** 验签（测试与排障；正式验签在网关）；不通过返回 null */
    public static Pass verify(String deviceSecret, String pass) {
        if (deviceSecret == null || deviceSecret.isEmpty() || pass == null || pass.isEmpty() || pass.length() > 1024) {
            return null;
        }
        int dot = pass.indexOf('.');
        if (dot <= 0 || dot == pass.length() - 1) {
            return null;
        }
        try {
            String body = pass.substring(0, dot);
            if (!MessageDigest.isEqual(Base64.getUrlDecoder().decode(pass.substring(dot + 1)), mac(deriveKey(deviceSecret), body))) {
                return null;
            }
            String[] f = text(body).split("\\|", -1);
            if (f.length != 11 || !VERSION.equals(f[0])) {
                return null;
            }
            return new Pass(Long.valueOf(f[1]), Long.valueOf(f[2]), f[3], Long.valueOf(f[4]), Long.parseLong(f[5]),
                    f[6].isEmpty() ? List.of() : List.of(f[6].split(",")), Long.parseLong(f[7]), Long.parseLong(f[8]),
                    text(f[9]), text(f[10]));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(String b64) {
        return new String(Base64.getUrlDecoder().decode(b64), StandardCharsets.UTF_8);
    }

    private static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static byte[] mac(String key, String text) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(utf8(key), "HmacSHA256"));
            return m.doFinal(utf8(text));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
