package cn.iocoder.yudao.module.pay.channel.alipay;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

/**
 * 支付宝开放平台签名工具（按官方文档"自行实现签名"，纯函数，单测用本地密钥对验证）：
 * <ul>
 *     <li>请求签名：除 sign 外的非空参数按键名 ASCII 升序拼 k=v&amp;k=v（值不编码），应用私钥 SHA256withRSA（RSA2），Base64</li>
 *     <li>同步响应验签：签名原文 = 响应 JSON 中 xxx_response 节点的原始字符串（不重新序列化）</li>
 *     <li>异步通知验签：去掉 sign、sign_type，其余非空参数（URL 解码后）同样排序拼接，支付宝公钥验签</li>
 *     <li>证书模式：证书序列号 SN = MD5(颁发者 DN + 序列号十进制)；根证书 SN = 其中 RSA 签名算法证书的 SN 用 _ 连接</li>
 * </ul>
 */
public final class AlipaySigner {

    private AlipaySigner() {
    }

    /** 待签名串 */
    public static String signContent(Map<String, String> params, Set<String> exclude) {
        TreeMap<String, String> sorted = new TreeMap<>();
        params.forEach((k, v) -> {
            if (k != null && !k.isEmpty() && v != null && !v.isEmpty() && !exclude.contains(k)) {
                sorted.put(k, v);
            }
        });
        StringBuilder sb = new StringBuilder();
        sorted.forEach((k, v) -> {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(k).append('=').append(v);
        });
        return sb.toString();
    }

    public static String sign(PrivateKey key, String content) {
        try {
            Signature s = Signature.getInstance("SHA256withRSA");
            s.initSign(key);
            s.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("支付宝请求签名失败", e);
        }
    }

    public static boolean verify(PublicKey key, String content, String signature) {
        if (key == null || content == null || signature == null || signature.isEmpty()) {
            return false;
        }
        try {
            Signature v = Signature.getInstance("SHA256withRSA");
            v.initVerify(key);
            v.update(content.getBytes(StandardCharsets.UTF_8));
            return v.verify(Base64.getDecoder().decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /** 异步通知（application/x-www-form-urlencoded）解析为参数表（UTF-8 解码） */
    public static Map<String, String> parseForm(String body) {
        Map<String, String> m = new LinkedHashMap<>();
        if (body == null || body.isBlank()) {
            return m;
        }
        for (String pair : body.trim().split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int i = pair.indexOf('=');
            String k = i < 0 ? pair : pair.substring(0, i);
            String v = i < 0 ? "" : pair.substring(i + 1);
            m.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return m;
    }

    /** 异步通知验签 */
    public static boolean verifyNotify(PublicKey alipayKey, Map<String, String> params) {
        return verify(alipayKey, signContent(params, Set.of("sign", "sign_type")), params.get("sign"));
    }

    /**
     * 取响应 JSON 中某个顶层键对应对象的原始文本（验签原文）。找不到返回 null。
     * 按字符扫描（跳过字符串里的括号与转义），不经 JSON 库重排，保证与支付宝签名时的原文一致。
     */
    public static String extractNode(String json, String key) {
        if (json == null) {
            return null;
        }
        String quoted = "\"" + key + "\"";
        int from = 0;
        while (true) {
            int at = json.indexOf(quoted, from);
            if (at < 0) {
                return null;
            }
            int i = at + quoted.length();
            while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
                i++;
            }
            if (i >= json.length() || json.charAt(i) != ':') {
                from = at + 1;
                continue;
            }
            i++;
            while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
                i++;
            }
            if (i >= json.length() || json.charAt(i) != '{') {
                return null;
            }
            int start = i;
            int depth = 0;
            boolean inString = false;
            for (; i < json.length(); i++) {
                char c = json.charAt(i);
                if (inString) {
                    if (c == '\\') {
                        i++;
                    } else if (c == '"') {
                        inString = false;
                    }
                } else if (c == '"') {
                    inString = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return json.substring(start, i + 1);
                    }
                }
            }
            return null;
        }
    }

    // ==================== 密钥与证书 ====================

    private static byte[] pemBody(String text) {
        String b64 = text.replaceAll("-----(BEGIN|END)[A-Z ]+-----", "").replaceAll("\\s", "");
        return Base64.getDecoder().decode(b64);
    }

    public static PrivateKey loadPrivateKey(String pemOrBase64) {
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pemBody(pemOrBase64)));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // 不带原文，避免密钥进日志
            throw new IllegalStateException("支付宝应用私钥格式不正确（需要 PKCS#8，Base64 或 PEM）");
        }
    }

    public static PublicKey loadPublicKey(String pemOrBase64) {
        try {
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(pemBody(pemOrBase64)));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("支付宝公钥格式不正确（需要 X.509 公钥，Base64 或 PEM）");
        }
    }

    /** 读取 PEM 文件中的全部证书（根证书文件含多张） */
    public static List<X509Certificate> loadCertificates(String pem) {
        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            List<X509Certificate> out = new ArrayList<>();
            for (var c : cf.generateCertificates(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)))) {
                out.add((X509Certificate) c);
            }
            if (out.isEmpty()) {
                throw new IllegalStateException("证书文件为空");
            }
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("支付宝证书格式不正确", e);
        }
    }

    /** 证书序列号 SN：MD5(颁发者 DN + 序列号十进制)，32 位小写十六进制 */
    public static String certSn(X509Certificate cert) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            md.update((cert.getIssuerX500Principal().getName() + cert.getSerialNumber()).getBytes(StandardCharsets.UTF_8));
            String hex = new BigInteger(1, md.digest()).toString(16);
            return "0".repeat(32 - hex.length()) + hex;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 根证书 SN：只取 sha1WithRSA / sha256WithRSA 签名的证书，SN 用 _ 连接 */
    public static String rootCertSn(List<X509Certificate> roots) {
        StringJoiner j = new StringJoiner("_");
        for (X509Certificate c : roots) {
            String oid = c.getSigAlgOID();
            if ("1.2.840.113549.1.1.5".equals(oid) || "1.2.840.113549.1.1.11".equals(oid)) {
                j.add(certSn(c));
            }
        }
        return j.toString();
    }

}
