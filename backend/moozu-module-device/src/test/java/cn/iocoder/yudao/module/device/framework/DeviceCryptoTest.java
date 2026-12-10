package cn.iocoder.yudao.module.device.framework;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 设备签名测试向量：Go 网关（gateway/internal/cloud）、Kotlin 播放盒（playerbox）、Python 端到端（device_e2e.py）用同一组值。
 */
class DeviceCryptoTest {

    static final String MASTER = "master-key-for-test";
    static final String SECRET = "5a34bb1836b28c505beb39be4839d44f7acbeeb4545a5645662a09d3e46fca7c";
    static final String SIGN = "158b618b9bc7da8036fa0efd444ef4918e052f7a7ea97e60a169ad3c1061e39f";

    @Test
    void vector() {
        assertEquals(SECRET, DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "relay-01", 1));
        String sign = DeviceCrypto.sign(SECRET, "relay-01", 202L, 1_700_000_000_000L, "abcdefghijklmnop", "post",
                "/admin-api/device/channel/poll", "{\"waitMs\":0}".getBytes(StandardCharsets.UTF_8));
        assertEquals(SIGN, sign);
        assertTrue(DeviceCrypto.constantTimeEquals(SIGN, SIGN.toUpperCase()));
        assertFalse(DeviceCrypto.constantTimeEquals(SIGN, SIGN.substring(1) + "0"));
    }

    @Test
    void secretVersionChangesSecret() {
        assertNotEquals(DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "relay-01", 1),
                DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "relay-01", 2));
        assertNotEquals(DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "relay-01", 1),
                DeviceCrypto.deriveSecret(MASTER, 101L, 203L, "relay-01", 1), "换门店密钥不同");
    }

}
