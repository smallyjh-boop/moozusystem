package cn.iocoder.yudao.module.platform.service.billing;

import cn.iocoder.yudao.module.platform.dal.dataobject.PlanDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.UsageDailyDO;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.module.platform.service.billing.BillingCalculator.*;
import static org.junit.jupiter.api.Assertions.*;

/** 订阅计价：周期费、年付月数、按天折算（含减少为负）、包房超额按天（缺快照沿用前一天）、分成四舍五入 */
class BillingCalculatorTest {

    static PlanDO plan() {
        PlanDO p = new PlanDO();
        p.setMonthlyBasePrice(10_000L);
        p.setMonthlyStorePrice(20_000L);
        p.setMonthlyRoomPrice(1_000L);
        p.setMonthlyRoomOveragePrice(1_500L);
        p.setYearlyMonthsCharged(10);
        return p;
    }

    @Test
    void periodChargesMonthAndYear() {
        List<ChargeLine> month = periodCharges(plan(), MONTH, 2, 10);
        assertEquals(10_000 + 2 * 20_000 + 10 * 1_000, month.stream().mapToLong(ChargeLine::amount).sum());
        List<ChargeLine> year = periodCharges(plan(), YEAR, 2, 10);
        assertEquals((10_000 + 2 * 20_000 + 10 * 1_000) * 10L, year.stream().mapToLong(ChargeLine::amount).sum());
        // 门店数、包房数为 0 时不出这两行
        assertEquals(1, periodCharges(plan(), MONTH, 0, 0).size());
    }

    @Test
    void periodEndAndDays() {
        LocalDateTime start = LocalDateTime.of(2026, 1, 31, 10, 0);
        assertEquals(LocalDateTime.of(2026, 2, 28, 10, 0), periodEnd(start, MONTH));
        assertEquals(LocalDateTime.of(2027, 1, 31, 10, 0), periodEnd(start, YEAR));
        assertEquals(28, periodDays(start, periodEnd(start, MONTH)));
    }

    @Test
    void remainingDaysCountsTodayAndIsBounded() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 1, 0, 0);
        LocalDateTime end = LocalDateTime.of(2026, 12, 31, 0, 0);
        assertEquals(20, remainingDays(LocalDateTime.of(2026, 12, 11, 15, 0), start, end));
        assertEquals(0, remainingDays(LocalDateTime.of(2027, 1, 5, 0, 0), start, end));
        assertEquals(30, remainingDays(LocalDateTime.of(2026, 11, 1, 0, 0), start, end));
    }

    @Test
    void prorateRoundsHalfUpBothSigns() {
        // +2 间 × 1000 × 1 个月 × 10 天 / 30 天 = 666.67 → 667
        assertEquals(667, prorate(2, 1_000, 1, 10, 30));
        assertEquals(-667, prorate(-2, 1_000, 1, 10, 30));
        // 年付：+1 间 × 1000 × 10 个月 × 73 / 365 = 2000
        assertEquals(2_000, prorate(1, 1_000, 10, 73, 365));
        assertEquals(0, prorate(0, 1_000, 1, 10, 30));
    }

    static UsageDailyDO snap(LocalDate d, int rooms, Integer quota) {
        UsageDailyDO u = new UsageDailyDO();
        u.setUsageDate(d);
        u.setRoomCount(rooms);
        u.setRoomQuota(quota);
        u.setStoreCount(1);
        return u;
    }

    @Test
    void overageRoomDaysCarriesForwardMissingDays() {
        LocalDate d1 = LocalDate.of(2026, 12, 1);
        List<UsageDailyDO> snaps = List.of(
                snap(d1.minusDays(3), 12, 10),   // 窗口前：沿用到 12/1、12/2
                snap(d1.plusDays(2), 10, 10),    // 12/3 回到配额内
                snap(d1.plusDays(4), 13, 10),    // 12/5 起超 3
                snap(d1.plusDays(6), 20, null)); // 12/7 起不限
        // 12/1..12/7（不含 12/8）：2 + 2 + 0 + 0 + 3 + 3 + 0 = 10
        assertEquals(10, overageRoomDays(snaps, d1, d1.plusDays(7)));
        assertEquals(0, overageRoomDays(List.of(), d1, d1.plusDays(30)));
    }

    @Test
    void commissionRoundsAndSkipsNonPositive() {
        assertEquals(1_500, commission(10_000, 1500));
        assertEquals(2, commission(15, 1000)); // 1.5 → 2
        assertEquals(0, commission(-100, 1500));
        assertEquals(0, commission(100, 0));
    }

    @Test
    void parsesFeatureCsv() {
        assertEquals(List.of("clock", "karaoke"), List.copyOf(parseFeatures(" clock, karaoke ,,")));
        assertTrue(parseFeatures(null).isEmpty());
    }

}
