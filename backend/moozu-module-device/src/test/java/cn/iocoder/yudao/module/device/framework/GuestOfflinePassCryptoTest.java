package cn.iocoder.yudao.module.device.framework;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 断网点单凭证共享测试向量（guest-offline-pass/vectors.json）：Go 网关 gateway/internal/guestpass 读同一份，保证云端签发、网关验签互通。
 */
class GuestOfflinePassCryptoTest {

    static JsonNode vectors() throws Exception {
        try (InputStream in = GuestOfflinePassCryptoTest.class.getResourceAsStream("/guest-offline-pass/vectors.json")) {
            assertNotNull(in, "共享测试向量缺失");
            return new ObjectMapper().readTree(in);
        }
    }

    @Test
    void sharedVectors() throws Exception {
        JsonNode v = vectors();
        long tenant = v.get("tenantId").asLong();
        long store = v.get("storeId").asLong();
        String code = v.get("gatewayCode").asText();
        String secret = DeviceCrypto.deriveSecret(v.get("masterKey").asText(), tenant, store, code,
                v.get("secretVersion").asInt());
        assertEquals(v.get("deviceSecret").asText(), secret, "网关设备密钥派生");
        assertEquals(v.get("passKey").asText(), GuestOfflinePassCrypto.deriveKey(secret), "凭证子密钥");
        for (JsonNode c : v.get("cases")) {
            GuestOfflinePassCrypto.Pass p = new GuestOfflinePassCrypto.Pass(tenant, store, code,
                    Long.valueOf(c.get("sessionId").asText()), Long.valueOf(c.get("roomId").asText()),
                    c.get("expiresAtMs").asLong());
            assertEquals(c.get("payload").asText(), GuestOfflinePassCrypto.payload(p));
            assertEquals(c.get("pass").asText(), GuestOfflinePassCrypto.sign(secret, p), "签发结果与 Go 一致");
            assertEquals(p, GuestOfflinePassCrypto.verify(secret, c.get("pass").asText()));
            assertNull(GuestOfflinePassCrypto.verify(secret + "x", c.get("pass").asText()), "别的设备密钥验不过");
        }
        for (JsonNode bad : v.get("invalid")) {
            assertNull(GuestOfflinePassCrypto.verify(secret, bad.asText()), "篡改 / 格式错误：" + bad.asText());
        }
    }

    @Test
    void stickerKeySharedVector() throws Exception {
        JsonNode v = vectors();
        String secret = v.get("deviceSecret").asText();
        assertEquals(v.get("stickerKeyRoom7").asText(), GuestOfflinePassCrypto.stickerKey(secret, 7L),
                "断网码包房密钥与 Go guestpass.StickerKey 一致");
        assertNotEquals(v.get("stickerKeyRoom7").asText(), GuestOfflinePassCrypto.stickerKey(secret, 8L));
        assertThrows(IllegalArgumentException.class, () -> GuestOfflinePassCrypto.stickerKey("", 7L));
    }

    @Test
    void compactAndUrlSafe() throws Exception {
        String pass = vectors().get("cases").get(0).get("pass").asText();
        assertTrue(pass.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"), "base64url、不带填充，可直接放请求头");
        assertTrue(pass.length() < 200, "格式紧凑：" + pass.length());
    }

    @Test
    void roomPassSharedVectors() throws Exception {
        JsonNode v = vectors();
        long tenant = v.get("tenantId").asLong();
        long store = v.get("storeId").asLong();
        String code = v.get("gatewayCode").asText();
        String secret = v.get("deviceSecret").asText();
        assertTrue(v.get("roomCases").size() > 0);
        for (JsonNode c : v.get("roomCases")) {
            GuestOfflinePassCrypto.RoomPass p = new GuestOfflinePassCrypto.RoomPass(tenant, store, code,
                    Long.valueOf(c.get("roomId").asText()), c.get("expiresAtMs").asLong(), c.get("issuedAtMs").asLong());
            assertEquals(c.get("payload").asText(), GuestOfflinePassCrypto.roomPayload(p));
            assertEquals(c.get("pass").asText(), GuestOfflinePassCrypto.signRoom(secret, p), "包房级凭证与 Go 一致");
            assertEquals(p, GuestOfflinePassCrypto.verifyRoom(secret, c.get("pass").asText()));
            assertNull(GuestOfflinePassCrypto.verify(secret, c.get("pass").asText()), "包房级凭证不能当会话凭证解析");
        }
        assertNull(GuestOfflinePassCrypto.verifyRoom(secret, v.get("cases").get(0).get("pass").asText()),
                "会话凭证不能当包房级凭证解析");
    }

}
