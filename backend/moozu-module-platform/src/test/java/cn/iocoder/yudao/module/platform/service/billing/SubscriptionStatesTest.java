package cn.iocoder.yudao.module.platform.service.billing;

import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static cn.iocoder.yudao.module.platform.service.billing.SubscriptionStates.*;
import static org.junit.jupiter.api.Assertions.*;

/** 状态机：只读只在门店营业日结束（营业日切换时刻）生效，不在晚高峰切断；多时区品牌等最后一家门店 */
class SubscriptionStatesTest {

    static final ZoneId SH = ZoneId.of("Asia/Shanghai");
    static final ZoneId BKK = ZoneId.of("Asia/Bangkok");
    static final LocalTime SIX = LocalTime.of(6, 0);

    static Instant sh(int day, int hour, int minute) {
        return LocalDateTime.of(2026, 12, day, hour, minute).atZone(SH).toInstant();
    }

    @Test
    void graceEndingAtEveningPeakWaitsForNextCutover() {
        Instant graceEnd = sh(10, 21, 30); // 晚高峰
        assertEquals(sh(11, 6, 0), storeReadonlyAt(graceEnd, SH, SIX));
    }

    @Test
    void graceEndingBeforeCutoverUsesSameDay() {
        assertEquals(sh(10, 6, 0), storeReadonlyAt(sh(10, 3, 0), SH, SIX));
        assertEquals(sh(10, 6, 0), storeReadonlyAt(sh(10, 6, 0), SH, SIX)); // 恰好等于切换时刻
    }

    @Test
    void brandReadonlyWaitsForLastStoreAcrossTimezones() {
        Instant graceEnd = sh(10, 21, 30);
        // 曼谷 06:00 = 上海 07:00
        Instant brand = brandReadonlyAt(graceEnd, List.of(new StoreClock(1L, SH, SIX), new StoreClock(2L, BKK, SIX)));
        assertEquals(sh(11, 7, 0), brand);
        assertEquals(graceEnd, brandReadonlyAt(graceEnd, List.of()));
    }

    @Test
    void evaluateTransitions() {
        Instant paidUntil = sh(1, 12, 0);
        Instant readonlyAt = sh(9, 6, 0);
        assertEquals(TRIAL, evaluate(false, true, paidUntil, readonlyAt, sh(1, 11, 0)));
        assertEquals(ACTIVE, evaluate(false, false, paidUntil, readonlyAt, sh(1, 11, 0)));
        assertEquals(GRACE, evaluate(false, false, paidUntil, readonlyAt, sh(1, 12, 0)));
        assertEquals(GRACE, evaluate(false, false, paidUntil, readonlyAt, sh(9, 5, 59)));
        assertEquals(READONLY, evaluate(false, false, paidUntil, readonlyAt, sh(9, 6, 0)));
        assertEquals(CANCELLED, evaluate(true, false, paidUntil, readonlyAt, sh(1, 0, 0)));
    }

    @Test
    void storeReadonlyOnlyAfterItsOwnCutover() {
        Instant paidUntil = sh(1, 21, 30);
        Instant graceEnd = sh(8, 21, 30);
        StoreClock store = new StoreClock(1L, SH, SIX);
        assertFalse(isStoreReadonly(paidUntil, graceEnd, store, sh(5, 22, 0)), "宽限期内照常营业");
        assertFalse(isStoreReadonly(paidUntil, graceEnd, store, sh(8, 23, 0)), "宽限期已过但营业日未结束");
        assertTrue(isStoreReadonly(paidUntil, graceEnd, store, sh(9, 6, 0)), "营业日切换后只读");
        // 营业日切换时间 04:00 的门店更早转只读
        assertTrue(isStoreReadonly(paidUntil, graceEnd, new StoreClock(2L, SH, LocalTime.of(4, 0)), sh(9, 4, 30)));
    }

}
