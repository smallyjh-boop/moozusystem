package cn.iocoder.yudao.module.karaoke.framework;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** 播放盒签名：与模拟播放盒（Python，karaoke_player_box.py）用同一组向量，保证两边算法一致 */
class DeviceSignatureTest {

    private static final String SECRET = "21bb5df1d1525946e4c96f2121817a69bddfb6173ebf7451a5cbfe9fb5f19205";

    @Test
    void deriveSecretIsDeterministicAndScoped() {
        assertEquals(SECRET, DeviceAuthenticator.deriveSecret("master-key", 7L, 8L, "BOX-1", 2));
        // 换租户、门店、设备、版本都得到不同密钥（轮换版本即吊销旧密钥）
        assertNotEquals(SECRET, DeviceAuthenticator.deriveSecret("master-key", 9L, 8L, "BOX-1", 2));
        assertNotEquals(SECRET, DeviceAuthenticator.deriveSecret("master-key", 7L, 9L, "BOX-1", 2));
        assertNotEquals(SECRET, DeviceAuthenticator.deriveSecret("master-key", 7L, 8L, "BOX-2", 2));
        assertNotEquals(SECRET, DeviceAuthenticator.deriveSecret("master-key", 7L, 8L, "BOX-1", 3));
    }

    @Test
    void signMatchesPythonVectorAndCoversBody() {
        byte[] body = "{\"appliedSeq\":3}".getBytes(StandardCharsets.UTF_8);
        String sign = DeviceAuthenticator.sign(SECRET, "BOX-1", 8L, 1_700_000_000_000L, "abcdef0123456789",
                "post", "/admin-api/karaoke/device-api/pull", body);
        assertEquals("6ff039d2fabff0991b54452db856b76aa5245d710cf98c788075c2fc46ae5c18", sign);
        String tampered = DeviceAuthenticator.sign(SECRET, "BOX-1", 8L, 1_700_000_000_000L, "abcdef0123456789",
                "POST", "/admin-api/karaoke/device-api/pull", "{\"appliedSeq\":4}".getBytes(StandardCharsets.UTF_8));
        assertNotEquals(sign, tampered, "签名必须覆盖请求体");
    }

}
