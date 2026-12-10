package cn.iocoder.yudao.module.store.service.store;

import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;

import java.time.*;

/**
 * 营业日：门店本地时间减去营业日切换时间后的日期。例：切换时间 06:00，本地 02:30 属于前一天。
 */
public final class BusinessDayUtils {

    private BusinessDayUtils() {
    }

    public static LocalDate businessDate(StoreDO store, Instant instant) {
        return businessDate(ZoneId.of(store.getTimezone()), store.getBusinessDayCutover(), instant);
    }

    public static LocalDate businessDate(ZoneId zone, LocalTime cutover, Instant instant) {
        ZonedDateTime local = instant.atZone(zone);
        LocalTime cut = cutover == null ? LocalTime.MIDNIGHT : cutover;
        return local.minusHours(cut.getHour()).minusMinutes(cut.getMinute()).minusSeconds(cut.getSecond())
                .toLocalDate();
    }

    /** UTC 的 LocalDateTime（数据库 *_utc 列统一用它，避免 JDBC 时区换算） */
    public static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

}
