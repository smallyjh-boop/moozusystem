package cn.iocoder.yudao.module.audit.service.anomaly;

import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/** 账实核对的判定规则（纯函数，便于单元测试） */
public final class AnomalyRules {

    private AnomalyRules() {
    }

    /** 时间区间 [start, end) */
    public record Span(LocalDateTime start, LocalDateTime end) {
        long seconds() {
            return end.isAfter(start) ? Duration.between(start, end).getSeconds() : 0;
        }
    }

    /**
     * 通电区间中不被任何占用段覆盖的秒数（"有通电、无会话"）。
     *
     * @param power    通电区间（已截到营业日窗口 / 当前时间）
     * @param occupied 同一包房的占用段（未结束的已截到当前时间）
     */
    public static long uncoveredSeconds(Span power, List<Span> occupied) {
        List<Span> sorted = occupied.stream()
                .map(s -> new Span(max(s.start(), power.start()), min(s.end(), power.end())))
                .filter(s -> s.end().isAfter(s.start()))
                .sorted((a, b) -> a.start().compareTo(b.start()))
                .toList();
        long covered = 0;
        LocalDateTime cursor = power.start();
        for (Span s : sorted) {
            LocalDateTime from = max(cursor, s.start());
            if (s.end().isAfter(from)) {
                covered += Duration.between(from, s.end()).getSeconds();
                cursor = s.end();
            }
        }
        return Math.max(0, power.seconds() - covered);
    }

    /** 通电无会话的等级 */
    public static String powerNoSessionLevel(long uncoveredSeconds, int highMinutes) {
        return uncoveredSeconds > highMinutes * 60L ? AnomalyEventDO.HIGH : AnomalyEventDO.MEDIUM;
    }

    /**
     * 开台时长 vs 通电时长：返回等级；不超阈值返回 null。
     * 开台前 / 关台后仍通电（可能先开房唱、后开台，或关台后继续用）为高；开台期间没通电（继电器离线、被短接）为中。
     */
    public static String sessionPowerLevel(long unpoweredInSession, long poweredOutside, int diffMinutes) {
        long threshold = diffMinutes * 60L;
        if (poweredOutside > threshold) {
            return AnomalyEventDO.HIGH;
        }
        if (unpoweredInSession > threshold) {
            return AnomalyEventDO.MEDIUM;
        }
        return null;
    }

    /** 点歌时间是否在会话之外（超过宽限） */
    public static boolean songOutsideSession(LocalDateTime requestedAt, LocalDateTime openedAt, LocalDateTime closedAt,
                                             int graceMinutes) {
        if (requestedAt.isBefore(openedAt.minusMinutes(graceMinutes))) {
            return true;
        }
        return closedAt != null && requestedAt.isAfter(closedAt.plusMinutes(graceMinutes));
    }

    static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    static LocalDateTime min(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }

}
