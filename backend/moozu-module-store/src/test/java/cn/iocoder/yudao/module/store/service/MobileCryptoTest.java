package cn.iocoder.yudao.module.store.service;

import cn.iocoder.yudao.module.store.service.identity.MobileCrypto;
import cn.iocoder.yudao.module.store.service.store.StoreService;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class MobileCryptoTest {

    private final MobileCrypto crypto = new MobileCrypto(
            Base64.getEncoder().encodeToString(new byte[32]),
            Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes()));

    @Test
    void encryptIsRandomizedButDecryptsBack() {
        String plain = MobileCrypto.normalize("+86", "138 0000 0000");
        assertEquals("86-13800000000", plain);
        String c1 = crypto.encrypt(plain);
        String c2 = crypto.encrypt(plain);
        assertNotEquals(c1, c2, "随机 IV，同一明文两次密文不同");
        assertEquals(plain, crypto.decrypt(c1));
        assertEquals(plain, crypto.decrypt(c2));
    }

    @Test
    void blindIndexIsDeterministicAndKeyed() {
        String plain = MobileCrypto.normalize("86", "13800000000");
        assertEquals(crypto.blindIndex(plain), crypto.blindIndex(plain));
        assertEquals(64, crypto.blindIndex(plain).length());
        MobileCrypto other = new MobileCrypto(Base64.getEncoder().encodeToString(new byte[32]),
                Base64.getEncoder().encodeToString("ffffffffffffffffffffffffffffffff".getBytes()));
        assertNotEquals(crypto.blindIndex(plain), other.blindIndex(plain), "不同密钥盲索引不同");
    }

    @Test
    void tamperedCipherIsRejected() {
        String cipher = crypto.encrypt("86-13800000000");
        byte[] bytes = Base64.getDecoder().decode(cipher);
        bytes[bytes.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> crypto.decrypt(Base64.getEncoder().encodeToString(bytes)));
    }

    @Test
    void invalidMobileAndKeysAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> MobileCrypto.normalize("86", "123"));
        assertThrows(IllegalArgumentException.class, () -> new MobileCrypto(
                Base64.getEncoder().encodeToString(new byte[16]), Base64.getEncoder().encodeToString(new byte[32])));
    }

    @Test
    void roomNoPattern() {
        assertEquals("V308", StoreService.formatRoomNo("V{floor}{seq}", 3, 8));
        assertEquals("VB112", StoreService.formatRoomNo("V{floor}{seq}", -1, 12));
        assertEquals("3-05", StoreService.formatRoomNo("{floor}-{seq}", 3, 5));
    }

}
