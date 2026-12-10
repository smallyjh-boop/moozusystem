package cn.iocoder.yudao.module.store.service.identity;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 手机号加密（AES-256-GCM，随机 IV）+ 盲索引（HMAC-SHA256），密文格式：Base64(IV || 密文+Tag)
 */
public class MobileCrypto {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec aesKey;
    private final SecretKeySpec hmacKey;
    private final SecureRandom random = new SecureRandom();

    public MobileCrypto(String aesKeyBase64, String hmacKeyBase64) {
        byte[] aes = Base64.getDecoder().decode(aesKeyBase64);
        byte[] hmac = Base64.getDecoder().decode(hmacKeyBase64);
        if (aes.length != 32) {
            throw new IllegalArgumentException("moozu.identity.mobile-aes-key 必须是 32 字节");
        }
        if (hmac.length < 32) {
            throw new IllegalArgumentException("moozu.identity.blind-index-key 至少 32 字节");
        }
        this.aesKey = new SecretKeySpec(aes, "AES");
        this.hmacKey = new SecretKeySpec(hmac, "HmacSHA256");
    }

    /** 规范化：国际区号 + 号码，只保留数字，如 86-13800000000 */
    public static String normalize(String countryCallingCode, String mobile) {
        String cc = countryCallingCode.replaceAll("\\D", "");
        String number = mobile.replaceAll("\\D", "");
        if (cc.isEmpty() || number.length() < 5 || number.length() > 15) {
            throw new IllegalArgumentException("手机号格式不正确");
        }
        return cc + "-" + number;
    }

    public String encrypt(String plain) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length)
                    .put(iv).put(encrypted).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("手机号加密失败", e);
        }
    }

    public String decrypt(String cipherText) {
        try {
            byte[] all = Base64.getDecoder().decode(cipherText);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, all, 0, IV_LENGTH));
            return new String(cipher.doFinal(all, IV_LENGTH, all.length - IV_LENGTH), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("手机号解密失败", e);
        }
    }

    public String blindIndex(String plain) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hmacKey);
            return HexFormat.of().formatHex(mac.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("盲索引计算失败", e);
        }
    }

}
