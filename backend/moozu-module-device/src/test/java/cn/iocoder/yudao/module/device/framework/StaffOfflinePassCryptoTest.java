package cn.iocoder.yudao.module.device.framework;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 员工断网凭证共享测试向量（staff-offline-pass/vectors.json）：Go 网关、网关员工页、小程序读同一份 */
class StaffOfflinePassCryptoTest {

    static JsonNode vectors() throws Exception {
        try (InputStream in = StaffOfflinePassCryptoTest.class.getResourceAsStream("/staff-offline-pass/vectors.json")) {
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
        String secret = DeviceCrypto.deriveSecret(v.get("masterKey").asText(), tenant, store, code, v.get("secretVersion").asInt());
        assertEquals(v.get("deviceSecret").asText(), secret);
        assertEquals(v.get("passKey").asText(), StaffOfflinePassCrypto.deriveKey(secret));
        assertNotEquals(GuestOfflinePassCrypto.deriveKey(secret), StaffOfflinePassCrypto.deriveKey(secret), "与顾客凭证不同的派生标签");
        assertTrue(v.get("cases").size() > 1);
        for (JsonNode c : v.get("cases")) {
            List<String> perms = new ArrayList<>();
            c.get("perms").forEach(p -> perms.add(p.asText()));
            StaffOfflinePassCrypto.Pass p = new StaffOfflinePassCrypto.Pass(tenant, store, code, Long.valueOf(c.get("userId").asText()),
                    Long.parseLong(c.get("technicianId").asText()), perms, c.get("issuedAtMs").asLong(), c.get("expiresAtMs").asLong(),
                    c.get("name").asText(), c.get("returnOrigin").asText());
            String pass = c.get("pass").asText();
            assertEquals(c.get("payload").asText(), StaffOfflinePassCrypto.payload(p));
            assertEquals(pass, StaffOfflinePassCrypto.sign(secret, p), "签发结果与 Go 一致");
            assertEquals(c.get("key").asText(), StaffOfflinePassCrypto.key(secret, pass), "本人 key 与 Go 一致");
            assertEquals(p, StaffOfflinePassCrypto.verify(secret, pass));
            assertNull(StaffOfflinePassCrypto.verify(secret + "x", pass), "别的设备密钥验不过");
            assertNull(GuestOfflinePassCrypto.verify(secret, pass), "员工凭证不能当顾客凭证");
        }
        for (JsonNode bad : v.get("invalid")) {
            assertNull(StaffOfflinePassCrypto.verify(secret, bad.asText()), "篡改 / 格式错误：" + bad.asText());
        }
        String guest = GuestOfflinePassCrypto.sign(secret, new GuestOfflinePassCrypto.Pass(tenant, store, code, 1L, 2L, Long.MAX_VALUE));
        assertNull(StaffOfflinePassCrypto.verify(secret, guest), "顾客凭证不能当员工凭证");
    }

}
