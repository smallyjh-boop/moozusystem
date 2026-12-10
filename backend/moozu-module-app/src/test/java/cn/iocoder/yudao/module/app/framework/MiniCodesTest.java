package cn.iocoder.yudao.module.app.framework;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MiniCodesTest {

    static final long SNOWFLAKE = 2131012654201401345L;

    @Test
    void base62RoundTrip() {
        for (long v : new long[]{0, 1, 61, 62, 999_999, SNOWFLAKE, Long.MAX_VALUE}) {
            assertEquals(v, MiniCodes.fromBase62(MiniCodes.base62(v)));
        }
        assertTrue(MiniCodes.base62(Long.MAX_VALUE).length() <= 11);
        assertThrows(IllegalArgumentException.class, () -> MiniCodes.fromBase62("a-b"));
    }

    @Test
    void sceneFitsWechatLimitAndCarriesTenantAndStore() {
        Set<String> seen = new HashSet<>();
        for (long tenant : new long[]{1, 162, 99_999_999L}) {
            String scene = MiniCodes.newScene(tenant, SNOWFLAKE);
            assertEquals(32, scene.length(), scene);
            assertTrue(scene.matches("[0-9A-Za-z.]+"), "只用微信 scene 允许的字符");
            MiniCodes.Scene parsed = MiniCodes.parseScene(scene);
            assertEquals(tenant, parsed.tenantId());
            assertEquals(SNOWFLAKE, parsed.storeId());
            assertTrue(seen.add(scene));
        }
        assertNull(MiniCodes.parseScene("1.2.short"));
        assertNull(MiniCodes.parseScene("x".repeat(33)));
        assertNull(MiniCodes.parseScene(null));
        assertNull(MiniCodes.parseScene("1.2.3.abcdefghijklmnop"));
    }

    @Test
    void roomTokenFormat() {
        String token = MiniCodes.newRoomToken(SNOWFLAKE);
        assertEquals(SNOWFLAKE, MiniCodes.roomTokenStore(token));
        assertNull(MiniCodes.roomTokenStore("m." + "a".repeat(40)));
        assertNull(MiniCodes.roomTokenStore("r.abc.short"));
        assertNull(MiniCodes.roomTokenStore(null));
        assertNotEquals(MiniCodes.newRoomToken(SNOWFLAKE), token);
        String member = MiniCodes.newMemberToken();
        assertTrue(MiniCodes.isMemberToken(member));
        assertFalse(MiniCodes.isMemberToken(token));
    }

    @Test
    void outTradeNoCarriesStore() {
        String no = MiniCodes.outTradeNo(SNOWFLAKE, SNOWFLAKE + 7);
        assertTrue(no.length() <= 32);
        assertTrue(no.matches("[0-9A-Za-z_]+"));
        assertEquals(SNOWFLAKE, MiniCodes.outTradeNoStore(no));
        assertNull(MiniCodes.outTradeNoStore("nounderscore"));
    }

    @Test
    void sceneSecretOnlyOpensWithTheScene() {
        String scene = MiniCodes.newScene(1, SNOWFLAKE);
        String sealed = MiniCodes.sealWithScene(scene, "ext-token-123");
        assertEquals("ext-token-123", MiniCodes.openWithScene(scene, sealed));
        assertThrows(IllegalStateException.class, () -> MiniCodes.openWithScene(MiniCodes.newScene(1, SNOWFLAKE), sealed));
        assertThrows(IllegalStateException.class, () -> MiniCodes.openWithScene(MiniCodes.sha256(scene), sealed),
                "库里存的摘要不能当密钥用");
    }

}
