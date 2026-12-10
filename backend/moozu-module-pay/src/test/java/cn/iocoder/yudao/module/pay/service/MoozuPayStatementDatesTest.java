package cn.iocoder.yudao.module.pay.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 对账跨零点（E4）：营业日 = 通道账单自然日区间 */
class MoozuPayStatementDatesTest {

    static final ZoneId SH = ZoneId.of("Asia/Shanghai");
    static final LocalDate D = LocalDate.of(2026, 12, 10);

    @Test
    void cutoverSixAmSpansTwoNaturalDays() {
        assertEquals(List.of(D, D.plusDays(1)), MoozuPayReconcileService.statementDates(D, SH, LocalTime.of(6, 0), SH));
    }

    @Test
    void midnightCutoverIsSameDay() {
        assertEquals(List.of(D), MoozuPayReconcileService.statementDates(D, SH, LocalTime.MIDNIGHT, SH));
    }

    @Test
    void overseasStoreMappedToBeijingNaturalDays() {
        // 曼谷（UTC+7）营业日 06:00 起 = 北京 07:00 起，次日 06:00 止 = 北京次日 07:00：仍是两天
        assertEquals(List.of(D, D.plusDays(1)),
                MoozuPayReconcileService.statementDates(D, ZoneId.of("Asia/Bangkok"), LocalTime.of(6, 0), SH));
        // 曼谷零点切换：北京 01:00 到次日 01:00，也跨两天
        assertEquals(List.of(D, D.plusDays(1)),
                MoozuPayReconcileService.statementDates(D, ZoneId.of("Asia/Bangkok"), LocalTime.MIDNIGHT, SH));
        // 伦敦（冬令时 UTC+0）零点切换 = 北京 08:00 到次日 08:00
        assertEquals(List.of(D, D.plusDays(1)),
                MoozuPayReconcileService.statementDates(D, ZoneId.of("Europe/London"), LocalTime.MIDNIGHT, SH));
    }

}
