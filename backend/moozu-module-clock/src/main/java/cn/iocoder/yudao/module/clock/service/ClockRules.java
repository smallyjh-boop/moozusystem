package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 钟房的纯函数规则（无 IO，单元测试覆盖）。
 */
public final class ClockRules {

    private ClockRules() {
    }

    /** 计划下钟时间 = 上钟时间 + 时长 ×（1 + 已确认加钟数） */
    public static LocalDateTime plannedEnd(LocalDateTime startedAt, int durationMinutes, int extensionUnits) {
        return startedAt.plusMinutes((long) durationMinutes * (1 + extensionUnits));
    }

    /** 计费钟数 = 1 + 已确认加钟数（未确认的加钟、超时部分都不计费） */
    public static int billedUnits(int confirmedExtensionUnits) {
        return 1 + confirmedExtensionUnits;
    }

    /** 实际服务分钟数（向下取整，不为负） */
    public static int actualMinutes(LocalDateTime startedAt, LocalDateTime finishedAt) {
        long m = Duration.between(startedAt, finishedAt).toMinutes();
        return (int) Math.max(0, m);
    }

    /** 超过计划下钟时间 graceMinutes 以上才下钟：超时部分没有顾客确认，不计费，写审计 */
    public static boolean overtimeUnconfirmed(LocalDateTime plannedEnd, LocalDateTime finishedAt, int graceMinutes) {
        return finishedAt.isAfter(plannedEnd.plusMinutes(graceMinutes));
    }

    /** 比计划下钟时间提前 toleranceMinutes 以上下钟：仍按钟数计费，写审计（防偷钟） */
    public static boolean earlyFinish(LocalDateTime plannedEnd, LocalDateTime finishedAt, int toleranceMinutes) {
        return finishedAt.isBefore(plannedEnd.minusMinutes(toleranceMinutes));
    }

    /** 退钟是否需要店长授权：已上钟且上钟时长超过宽限分钟数（未上钟的钟随时可退） */
    public static boolean refundNeedsOverride(ClockOrderDO order, LocalDateTime now, int graceMinutes) {
        if (!ClockOrderDO.IN_SERVICE.equals(order.getStatus()) || order.getStartedAtUtc() == null) {
            return false;
        }
        return Duration.between(order.getStartedAtUtc(), now).compareTo(Duration.ofMinutes(graceMinutes)) > 0;
    }

    /**
     * 技师下钟 / 退钟后回到队列时的排队时间。
     * <ul>
     *     <li>未上钟就退钟：恢复派钟前的位置（不是技师的原因）</li>
     *     <li>点钟且配置 clock.rotation.requestedKeepsPosition=true：保持派钟前的位置</li>
     *     <li>其余（轮钟下钟、点钟默认、上钟后退钟）：按当前时间排到队尾</li>
     * </ul>
     */
    public static LocalDateTime queueAtAfter(ClockOrderDO order, boolean served, boolean requestedKeepsPosition,
                                             LocalDateTime now) {
        LocalDateTime prev = order.getPrevQueueAtUtc();
        if (prev == null) {
            return now;
        }
        if (!served) {
            return prev;
        }
        if (ClockOrderDO.REQUESTED.equals(order.getDispatchType()) && requestedKeepsPosition) {
            return prev;
        }
        return now;
    }

}
