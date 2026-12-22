package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.roomsvc.service.OnlineReservationService.Rules;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** 线上预订的纯规则：可订时段（含跨零点、提前量）、按人数能否排下、要不要定金、配置登记 */
class OnlineReservationRulesTest {

    static final LocalDate DAY = LocalDate.of(2026, 12, 24);

    static Rules rules(int minAdvance, int maxDays, int first, int last, boolean deposit, int noShowDeposit) {
        return new Rules(true, minAdvance, maxDays, first, last, 180, 2, deposit, noShowDeposit, 3, 180, 15, 15, 0, true);
    }

    @Test
    void slotsEveryHalfHourAndCrossMidnight() {
        Rules r = rules(30, 14, 22, 25, false, 1);
        List<LocalDateTime> all = OnlineReservationService.slotStarts(r, DAY, DAY, DAY.atTime(10, 0));
        assertEquals(7, all.size());
        assertEquals(DAY.atTime(22, 0), all.get(0));
        assertEquals(DAY.plusDays(1).atTime(1, 0), all.get(6), "25 点 = 次日 1 点");
        // 不够提前的去掉：23:10 时最早只能订 23:40 之后
        assertEquals(DAY.plusDays(1).atTime(0, 0), OnlineReservationService.slotStarts(r, DAY, DAY, DAY.atTime(23, 10)).get(0));
        assertTrue(OnlineReservationService.slotAllowed(r, DAY.plusDays(1).atTime(0, 30), DAY, DAY.atTime(20, 0)), "次日 0:30 属于前一营业日");
        assertFalse(OnlineReservationService.slotAllowed(r, DAY.atTime(22, 15), DAY, DAY.atTime(10, 0)), "不是半小时一档");
        assertFalse(OnlineReservationService.slotAllowed(r, DAY.atTime(21, 0), DAY, DAY.atTime(10, 0)), "不在可订时段");
        assertFalse(OnlineReservationService.slotAllowed(r, DAY.atTime(22, 0), DAY, DAY.atTime(21, 45)), "不够提前");
    }

    @Test
    void dateRange() {
        Rules r = rules(30, 7, 12, 23, false, 1);
        assertTrue(OnlineReservationService.slotStarts(r, DAY.minusDays(1), DAY, DAY.atTime(1, 0)).isEmpty());
        assertFalse(OnlineReservationService.slotStarts(r, DAY.plusDays(7), DAY, DAY.atTime(1, 0)).isEmpty());
        assertTrue(OnlineReservationService.slotStarts(r, DAY.plusDays(8), DAY, DAY.atTime(1, 0)).isEmpty());
    }

    @Test
    void fitsBySeats() {
        int any = Integer.MAX_VALUE;
        assertTrue(OnlineReservationService.fits(List.of(4, 10), List.of(8, 2), 2));
        assertFalse(OnlineReservationService.fits(List.of(4, 10), List.of(8, 8), 8), "大房只有一间");
        assertFalse(OnlineReservationService.fits(List.of(4), List.of(6), 6), "坐不下");
        assertFalse(OnlineReservationService.fits(List.of(), List.of(1), 1));
        assertTrue(OnlineReservationService.fits(List.of(any, any), List.of(30, 2), 2), "没登记客位数视为不限");
        assertTrue(OnlineReservationService.fits(List.of(4, 4), List.of(9, 2), 2), "店员接的超员预订按最大房算，不影响别人");
        assertEquals("FULL", OnlineReservationService.level(0));
        assertEquals("FEW", OnlineReservationService.level(2));
        assertEquals("AVAILABLE", OnlineReservationService.level(3));
    }

    @Test
    void depositRule() {
        assertFalse(OnlineReservationService.depositRequired(rules(0, 1, 1, 2, false, 1), 0));
        assertTrue(OnlineReservationService.depositRequired(rules(0, 1, 1, 2, false, 1), 1), "爽约过的要付");
        assertFalse(OnlineReservationService.depositRequired(rules(0, 1, 1, 2, false, 0), 9), "0 = 不启用");
        assertTrue(OnlineReservationService.depositRequired(rules(0, 1, 1, 2, true, 0), 0));
    }

    @Test
    void configsRegisteredWithMeta() {
        Map<String, ConfigDefinition> defs = new SvcConfigKeys().configDefinitions().stream()
                .collect(Collectors.toMap(ConfigDefinition::key, Function.identity()));
        assertEquals("false", defs.get(SvcConfigKeys.ONLINE_ENABLED).defaultValue(), "默认关闭");
        defs.values().stream().filter(d -> d.key().contains(".online.")).forEach(d -> {
            assertNotEquals(d.key(), d.name(), d.key() + " 要有中文名");
            assertFalse(d.description().isBlank());
            assertNull(d.validate(d.defaultValue()));
        });
        assertEquals(18, defs.keySet().stream().filter(k -> k.contains(".online.")).count());
    }

}
