package cn.iocoder.yudao.module.pay.framework;

import cn.hutool.core.util.StrUtil;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.SECRET_KEY_MISSING;

/**
 * 商户敏感字段加密（AES-256-GCM，随机 IV），密文 Base64(IV || 密文+Tag)；附加认证数据 = 租户|通道|子商户号，
 * 密文被挪到别的商户配置行上解密会失败。密钥只在配置里（moozu.pay.secret-key），不入库。
 */
@Component
public class MoozuPaySecretCrypto {

    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private final SecureRandom random = new SecureRandom();

    @Resource
    private MoozuPayProperties moozuPayProperties;

    public String encrypt(String plain, String aad) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + encrypted.length)
                    .put(iv).put(encrypted).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("商户密钥加密失败", e);
        }
    }

    public String decrypt(String cipherText, String aad) {
        try {
            byte[] all = Base64.getDecoder().decode(cipherText);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(TAG_BITS, all, 0, IV_LENGTH));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(all, IV_LENGTH, all.length - IV_LENGTH), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("商户密钥解密失败（密钥不对或密文被篡改 / 挪用）", e);
        }
    }

    private SecretKeySpec key() {
        String b64 = moozuPayProperties.getSecretKey();
        if (StrUtil.isBlank(b64)) {
            throw exception(SECRET_KEY_MISSING);
        }
        byte[] raw = Base64.getDecoder().decode(b64);
        if (raw.length != 32) {
            throw new IllegalStateException("moozu.pay.secret-key 必须是 Base64 的 32 字节");
        }
        return new SecretKeySpec(raw, "AES");
    }

}
