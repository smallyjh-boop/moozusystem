package cn.iocoder.yudao.module.app.framework;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 令牌、短码、商户单号的编码工具（纯函数，便于单测）。
 * <ul>
 *     <li>顾客会话令牌：r.&lt;门店 base62&gt;.&lt;随机 32 位 base62&gt;——门店编号放在明文里，校验时先切到该门店上下文再按摘要查，
 *     不需要跨门店查询；令牌只存 SHA-256</li>
 *     <li>顾客登录令牌：m.&lt;随机 40 位 base62&gt;</li>
 *     <li>小程序码 scene：&lt;租户 base62&gt;.&lt;门店 base62&gt;.&lt;随机串&gt;，总长 ≤ 32（微信限制），
 *     字符只用 0-9a-zA-Z 和点；解析时租户、门店都从 scene 里取，随机串至少 12 位（≥ 71 位熵）</li>
 *     <li>商户单号：&lt;门店 base62&gt;_&lt;支付单编号 base62&gt;（≤ 32）</li>
 * </ul>
 */
public final class MiniCodes {

    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom RANDOM = new SecureRandom();
    public static final int SCENE_MAX = 32;
    public static final int SCENE_MIN_RANDOM = 12;

    private MiniCodes() {
    }

    public static String base62(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("negative");
        }
        if (value == 0) {
            return "0";
        }
        StringBuilder sb = new StringBuilder();
        while (value > 0) {
            sb.append(ALPHABET.charAt((int) (value % 62)));
            value /= 62;
        }
        return sb.reverse().toString();
    }

    public static long fromBase62(String s) {
        if (s == null || s.isEmpty() || s.length() > 11) {
            throw new IllegalArgumentException("bad base62");
        }
        long v = 0;
        for (char c : s.toCharArray()) {
            int d = ALPHABET.indexOf(c);
            if (d < 0) {
                throw new IllegalArgumentException("bad base62");
            }
            v = Math.multiplyExact(v, 62) + d;
        }
        return v;
    }

    public static String random(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(62)));
        }
        return sb.toString();
    }

    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ==================== 顾客会话令牌 ====================

    public static String newRoomToken(long storeId) {
        return "r." + base62(storeId) + "." + random(32);
    }

    /** 从会话令牌里取门店编号；格式不对返回 null */
    public static Long roomTokenStore(String token) {
        if (token == null || token.length() > 64) {
            return null;
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3 || !"r".equals(parts[0]) || parts[2].length() != 32) {
            return null;
        }
        try {
            return fromBase62(parts[1]);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static String newMemberToken() {
        return "m." + random(40);
    }

    public static boolean isMemberToken(String token) {
        return token != null && token.length() == 42 && token.startsWith("m.");
    }

    // ==================== 小程序码 scene ====================

    public record Scene(long tenantId, long storeId) {
    }

    public static String newScene(long tenantId, long storeId) {
        String prefix = base62(tenantId) + "." + base62(storeId) + ".";
        int randomLength = SCENE_MAX - prefix.length();
        if (randomLength < SCENE_MIN_RANDOM) {
            throw new IllegalStateException("scene prefix too long: " + prefix);
        }
        return prefix + random(randomLength);
    }

    /** 解析 scene 的租户、门店；格式不对返回 null（不查库） */
    public static Scene parseScene(String scene) {
        if (scene == null || scene.length() > SCENE_MAX) {
            return null;
        }
        String[] parts = scene.split("\\.");
        if (parts.length != 3 || parts[2].length() < SCENE_MIN_RANDOM) {
            return null;
        }
        try {
            return new Scene(fromBase62(parts[0]), fromBase62(parts[1]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ==================== 商户单号 ====================

    public static String outTradeNo(long storeId, long payOrderId) {
        return base62(storeId) + "_" + base62(payOrderId);
    }

    /** 从商户单号里取门店编号；格式不对返回 null */
    public static Long outTradeNoStore(String outTradeNo) {
        if (outTradeNo == null || outTradeNo.length() > 32) {
            return null;
        }
        int i = outTradeNo.indexOf('_');
        if (i <= 0) {
            return null;
        }
        try {
            return fromBase62(outTradeNo.substring(0, i));
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ==================== 随码秘密 ====================

    /** 用 scene 明文派生的密钥 AES-256-GCM 加密（库里只有密文和 scene 摘要，拿不到 scene 就解不开） */
    public static String sealWithScene(String scene, String secret) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, sceneKey(scene), new GCMParameterSpec(128, iv));
            byte[] ct = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("seal failed", e);
        }
    }

    public static String openWithScene(String scene, String sealed) {
        try {
            byte[] in = Base64.getDecoder().decode(sealed);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, sceneKey(scene), new GCMParameterSpec(128, in, 0, 12));
            return new String(cipher.doFinal(in, 12, in.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("open failed", e);
        }
    }

    private static SecretKeySpec sceneKey(String scene) throws NoSuchAlgorithmException {
        byte[] key = MessageDigest.getInstance("SHA-256").digest(("moozu-scene-secret|" + scene).getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(key, "AES");
    }

}
