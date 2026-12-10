package cn.iocoder.yudao.module.trade;

import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.fee.RoomFeeCalculator;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BusinessDayAndFeeTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final LocalTime CUTOVER = LocalTime.of(6, 0);

    private static LocalDate bd(String localDateTime, ZoneId zone, LocalTime cutover) {
        return BusinessDayUtils.businessDate(zone, cutover,
                LocalDateTime.parse(localDateTime).atZone(zone).toInstant());
    }

    @Test
    void businessDayCrossesMidnight() {
        assertEquals(LocalDate.of(2026, 12, 10), bd("2026-12-10T20:00", SHANGHAI, CUTOVER));
        assertEquals(LocalDate.of(2026, 12, 10), bd("2026-12-11T02:30", SHANGHAI, CUTOVER), "凌晨属于前一营业日");
        assertEquals(LocalDate.of(2026, 12, 10), bd("2026-12-11T05:59:59", SHANGHAI, CUTOVER));
        assertEquals(LocalDate.of(2026, 12, 11), bd("2026-12-11T06:00", SHANGHAI, CUTOVER), "切换时刻属于新营业日");
        assertEquals(LocalDate.of(2026, 12, 11), bd("2026-12-11T00:30", SHANGHAI, null), "未配置按零点切换");
    }

    @Test
    void businessDayAcrossDst() {
        ZoneId la = ZoneId.of("America/Los_Angeles");
        // 2026-03-08 夏令时开始，02:00 跳到 03:00
        assertEquals(LocalDate.of(2026, 3, 7), bd("2026-03-08T03:30", la, CUTOVER));
        assertEquals(LocalDate.of(2026, 3, 8), bd("2026-03-08T07:00", la, CUTOVER));
    }

    @Test
    void roomFeeRoundsHalfUpPerMinute() {
        RoomFeeCalculator calc = new RoomFeeCalculator();
        calc.setPerHour(Map.of("KTV_VIP", 19900L));
        LocalDateTime start = LocalDateTime.of(2026, 12, 10, 12, 0);
        assertEquals(19900, calc.fee("KTV_VIP", start, start.plusHours(1)));
        assertEquals(332, calc.fee("KTV_VIP", start, start.plusMinutes(1)), "19900/60=331.67 → 332");
        assertEquals(0, calc.fee("KTV_VIP", start, start.plusSeconds(59)), "不足 1 分钟不计");
        assertEquals(10000 * 3 + 5000, calc.fee("OTHER", start, start.plusMinutes(210)), "未配置房型用默认价");
        assertEquals(0, calc.fee("KTV_VIP", start, start.minusMinutes(5)), "结束早于开始按 0");
    }

}
