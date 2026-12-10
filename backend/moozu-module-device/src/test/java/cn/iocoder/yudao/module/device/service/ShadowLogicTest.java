package cn.iocoder.yudao.module.device.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 影子规则：合并、收敛、下发过滤、晚高峰窗口、灰度、上报时间 */
class ShadowLogicTest {

    @Test
    void mergeRemovesNullKeys() {
        Map<String, Object> patch = new HashMap<>();
        patch.put("power", true);
        patch.put("_manualUntilMs", null);
        Map<String, Object> merged = ShadowLogic.merge(Map.of("power", false, "_manualUntilMs", 5L), patch);
        assertEquals(Map.of("power", true), merged);
    }

    @Test
    void inSyncNeedsVersionAndValues() {
        Map<String, Object> desired = Map.of("power", true, "_manualUntilMs", 99L);
        assertTrue(ShadowLogic.inSync(desired, 3, Map.of("power", true), 3));
        assertFalse(ShadowLogic.inSync(desired, 3, Map.of("power", true), 2), "上报版本落后");
        assertFalse(ShadowLogic.inSync(desired, 3, Map.of("power", false), 3), "版本一致但状态被手动改了");
        assertFalse(ShadowLogic.inSync(desired, 3, Map.of(), 3));
        assertTrue(ShadowLogic.inSync(Map.of("level", 1), 1, Map.of("level", 1L), 1), "数字类型不同也相等");
    }

    @Test
    void firmwareComparesVersionOnly() {
        Map<String, Object> desired = Map.of("firmware", Map.of("version", "2.0.0", "url", "u", "sha256", "x"));
        assertTrue(ShadowLogic.inSync(desired, 1, Map.of("firmwareVersion", "2.0.0"), 1));
        assertTrue(ShadowLogic.inSync(desired, 1, Map.of("firmware", Map.of("version", "2.0.0")), 1));
        assertFalse(ShadowLogic.inSync(desired, 1, Map.of("firmwareVersion", "1.9.0"), 1));
    }

    @Test
    void deliverableStripsInternalAndBlackoutFirmware() {
        Map<String, Object> desired = Map.of("power", true, "_manualUntilMs", 1L, "firmware", Map.of("version", "2"));
        assertEquals(Map.of("power", true, "firmware", Map.of("version", "2")), ShadowLogic.deliverable(desired, false));
        assertEquals(Map.of("power", true), ShadowLogic.deliverable(desired, true));
    }

    @Test
    void blackoutDeferredUpgradeIsNotResent() {
        Map<String, Object> desired = Map.of("power", true, "firmware", Map.of("version", "2.0.0"));
        Map<String, Object> reported = Map.of("power", true, "firmwareVersion", "1.0.0");
        assertFalse(ShadowLogic.inSync(desired, 3, reported, 3), "升级未完成就不算收敛");
        assertFalse(ShadowLogic.needsDelivery(desired, 3, reported, 3, true), "晚高峰暂缓的升级不重发");
        assertTrue(ShadowLogic.needsDelivery(desired, 3, reported, 3, false), "非高峰要重发");
    }

    @Test
    void blackoutWindowAcrossMidnight() {
        LocalTime s = LocalTime.of(18, 0);
        LocalTime e = LocalTime.of(4, 0);
        assertTrue(ShadowLogic.inWindow(LocalTime.of(18, 0), s, e));
        assertTrue(ShadowLogic.inWindow(LocalTime.of(23, 59), s, e));
        assertTrue(ShadowLogic.inWindow(LocalTime.of(3, 59), s, e));
        assertFalse(ShadowLogic.inWindow(LocalTime.of(4, 0), s, e));
        assertFalse(ShadowLogic.inWindow(LocalTime.of(10, 0), s, e));
        assertFalse(ShadowLogic.inWindow(LocalTime.of(17, 59), s, e));
        assertTrue(ShadowLogic.inWindow(LocalTime.of(12, 0), LocalTime.of(9, 0), LocalTime.of(13, 0)));
        assertFalse(ShadowLogic.inWindow(LocalTime.of(12, 0), s, s), "起止相同 = 不禁止");
    }

    @Test
    void grayIsStableAndMonotonic() {
        int picked10 = 0;
        int picked50 = 0;
        for (int i = 0; i < 1000; i++) {
            String code = "box-" + i;
            boolean a = ShadowLogic.grayPicked(code, 10);
            boolean b = ShadowLogic.grayPicked(code, 50);
            assertTrue(!a || b, "比例扩大时已入选的仍入选");
            assertEquals(a, ShadowLogic.grayPicked(code, 10), "稳定");
            picked10 += a ? 1 : 0;
            picked50 += b ? 1 : 0;
        }
        assertTrue(picked10 > 50 && picked10 < 150, "约 10%：" + picked10);
        assertTrue(picked50 > 400 && picked50 < 600, "约 50%：" + picked50);
        assertTrue(ShadowLogic.grayPicked("x", 100));
        assertFalse(ShadowLogic.grayPicked("x", 0));
    }

    @Test
    void reportTimeClamp() {
        Instant now = Instant.parse("2026-12-10T12:00:00Z");
        long day = 86_400_000L;
        assertEquals(LocalDateTime.ofInstant(now.minusSeconds(600), ZoneOffset.UTC),
                BusinessTime.clampReportTime(now.minusSeconds(600), now, day), "离线补报保留真实时间");
        assertEquals(LocalDateTime.ofInstant(now, ZoneOffset.UTC), BusinessTime.clampReportTime(null, now, day));
        assertEquals(LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                BusinessTime.clampReportTime(now.plusSeconds(60), now, day), "未来时间不信");
        assertEquals(LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                BusinessTime.clampReportTime(now.minusSeconds(2 * 86_400), now, day), "太早不信");
    }

}
