package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;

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

    /**
     * 退钟后回到队列的排队时间（配置 clock.refund.queuePosition）：
     * RESTORE_IF_NOT_STARTED 同 {@link #queueAtAfter}；ALWAYS_RESTORE 一律回派钟前位置；ALWAYS_TAIL 一律排到队尾。
     */
    public static LocalDateTime queueAtAfterRefund(ClockOrderDO order, boolean served, boolean requestedKeepsPosition,
                                                   ClockConfigKeys.RefundQueuePosition mode, LocalDateTime now) {
        if (mode == null) {
            mode = ClockConfigKeys.RefundQueuePosition.RESTORE_IF_NOT_STARTED;
        }
        return switch (mode) {
            case ALWAYS_RESTORE -> order.getPrevQueueAtUtc() != null ? order.getPrevQueueAtUtc() : now;
            case ALWAYS_TAIL -> now;
            case RESTORE_IF_NOT_STARTED -> queueAtAfter(order, served, requestedKeepsPosition, now);
        };
    }

    /** 派钟时客位是否被占：配置 clock.seat.allowConcurrentOrders=false 且该客位已有进行中的钟 */
    public static boolean seatBlocked(boolean allowConcurrent, long activeOrdersOnSeat) {
        return !allowConcurrent && activeOrdersOnSeat > 0;
    }

    /** 下钟计费结果：计费钟数、金额、半钟档数（整钟计费时为 2 × 钟数）、是否按提前下钟减收 */
    public record Billing(int units, long amount, int halfSlots, boolean reduced) {
    }

    /**
     * 下钟计费（配置 clock.finish.earlyChargeMode）。未提前下钟或 FULL：项目价 × 计费钟数。
     * HALF_CLOCK 且提前下钟：按实际分钟数每半个钟一档（不足半钟按半钟，至少一档），不超过原钟数；金额 = 项目价 × 档数 / 2（向下取整到最小货币单位）。
     */
    public static Billing billing(long itemPrice, int units, int durationMinutes, int actualMinutes, boolean early,
                                  ClockConfigKeys.EarlyChargeMode mode) {
        long full = Math.multiplyExact(itemPrice, (long) units);
        int maxSlots = units * 2;
        if (!early || mode != ClockConfigKeys.EarlyChargeMode.HALF_CLOCK || durationMinutes <= 0) {
            return new Billing(units, full, maxSlots, false);
        }
        int half = Math.max(1, durationMinutes / 2);
        int slots = Math.max(1, (actualMinutes + half - 1) / half);
        slots = Math.min(slots, maxSlots);
        if (slots == maxSlots) {
            return new Billing(units, full, maxSlots, false);
        }
        long amount = Math.multiplyExact(itemPrice, (long) slots) / 2;
        return new Billing((slots + 1) / 2, amount, slots, true);
    }

}
