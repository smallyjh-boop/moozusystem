package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.RotationDO;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys.EarlyChargeMode;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys.RefundQueuePosition;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys.RestReturnPosition;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ClockRulesTest {

    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 10, 12, 0);

    @Test
    void plannedEndAndBilledUnits() {
        assertEquals(T0.plusMinutes(60), ClockRules.plannedEnd(T0, 60, 0));
        assertEquals(T0.plusMinutes(180), ClockRules.plannedEnd(T0, 60, 2));
        assertEquals(1, ClockRules.billedUnits(0));
        assertEquals(3, ClockRules.billedUnits(2));
        assertEquals(59, ClockRules.actualMinutes(T0, T0.plusSeconds(59 * 60 + 59)));
        assertEquals(0, ClockRules.actualMinutes(T0, T0.minusMinutes(1)), "时钟回拨不为负");
    }

    @Test
    void overtimeAndEarlyFinish() {
        LocalDateTime planned = T0.plusMinutes(60);
        assertFalse(ClockRules.overtimeUnconfirmed(planned, planned.plusMinutes(5), 5), "宽限内不算超时");
        assertTrue(ClockRules.overtimeUnconfirmed(planned, planned.plusMinutes(6), 5));
        assertFalse(ClockRules.earlyFinish(planned, planned.minusMinutes(5), 5));
        assertTrue(ClockRules.earlyFinish(planned, planned.minusMinutes(6), 5), "提前 6 分钟算偷钟");
    }

    @Test
    void refundNeedsOverrideOnlyAfterGrace() {
        ClockOrderDO o = new ClockOrderDO();
        o.setStatus(ClockOrderDO.DISPATCHED);
        assertFalse(ClockRules.refundNeedsOverride(o, T0.plusHours(5), 10), "未上钟随时可退");
        o.setStatus(ClockOrderDO.IN_SERVICE);
        o.setStartedAtUtc(T0);
        assertFalse(ClockRules.refundNeedsOverride(o, T0.plusMinutes(10), 10));
        assertTrue(ClockRules.refundNeedsOverride(o, T0.plusMinutes(11), 10));
    }

    @Test
    void queuePositionAfterFinishOrCancel() {
        LocalDateTime prev = T0.minusHours(1);
        LocalDateTime now = T0.plusHours(1);
        ClockOrderDO rotation = new ClockOrderDO();
        rotation.setDispatchType(ClockOrderDO.ROTATION);
        rotation.setPrevQueueAtUtc(prev);
        assertEquals(now, ClockRules.queueAtAfter(rotation, true, true, now), "轮钟下钟回到队尾");
        assertEquals(prev, ClockRules.queueAtAfter(rotation, false, false, now), "未上钟退钟恢复原位置");
        ClockOrderDO requested = new ClockOrderDO();
        requested.setDispatchType(ClockOrderDO.REQUESTED);
        requested.setPrevQueueAtUtc(prev);
        assertEquals(now, ClockRules.queueAtAfter(requested, true, false, now), "点钟默认回到队尾");
        assertEquals(prev, ClockRules.queueAtAfter(requested, true, true, now), "配置保持位置时点钟下钟回到原位置");
    }

    @Test
    void rotationStrategies() {
        RotationStrategy.Candidate a = new RotationStrategy.Candidate(1L, "001", T0.plusMinutes(30));
        RotationStrategy.Candidate b = new RotationStrategy.Candidate(2L, "002", T0);
        RotationStrategy.Candidate c = new RotationStrategy.Candidate(3L, "003", T0.plusMinutes(10));
        RotationStrategy.Candidate d = new RotationStrategy.Candidate(4L, "004", T0); // 与 b 同时，按工号
        List<RotationStrategy.Candidate> idle = List.of(a, b, c, d);
        assertEquals(List.of(2L, 4L, 3L, 1L), RotationStrategy.FIFO_BY_LAST_END.order(idle, Map.of()).stream()
                .map(RotationStrategy.Candidate::technicianId).toList());
        // 今日钟数：b 3 个，d 1 个，a、c 没有记录（0 个）
        assertEquals(List.of(3L, 1L, 4L, 2L), RotationStrategy.LEAST_CLOCKS_TODAY.order(idle, Map.of(2L, 3, 4L, 1)).stream()
                .map(RotationStrategy.Candidate::technicianId).toList());
    }


    // ==================== 规则确认单：配置化的钟房规则（默认值 + 改配置后的行为） ====================

    @Test
    void earlyFinishChargeDefaultFullAndHalfClockWhenConfigured() {
        // 默认 FULL：提前下钟仍收整钟
        ClockRules.Billing full = ClockRules.billing(19800, 1, 60, 20, true, EarlyChargeMode.FULL);
        assertEquals(19800, full.amount());
        assertEquals(1, full.units());
        assertFalse(full.reduced());
        // HALF_CLOCK：60 分钟的钟做了 20 分钟 → 不足半钟按半钟 → 收半钟
        ClockRules.Billing half = ClockRules.billing(19800, 1, 60, 20, true, EarlyChargeMode.HALF_CLOCK);
        assertEquals(9900, half.amount());
        assertEquals(1, half.halfSlots());
        assertTrue(half.reduced());
        // 做了 31 分钟 → 两个半钟 = 整钟，不减收
        assertFalse(ClockRules.billing(19800, 1, 60, 31, true, EarlyChargeMode.HALF_CLOCK).reduced());
        // 加钟后（2 个钟）做了 70 分钟 → 3 个半钟；奇数价格向下取整
        ClockRules.Billing ext = ClockRules.billing(9999, 2, 60, 70, true, EarlyChargeMode.HALF_CLOCK);
        assertEquals(3, ext.halfSlots());
        assertEquals(2, ext.units());
        assertEquals(9999L * 3 / 2, ext.amount());
        // 做了 0 分钟也至少收半钟；不是提前下钟时不减收
        assertEquals(9900, ClockRules.billing(19800, 1, 60, 0, true, EarlyChargeMode.HALF_CLOCK).amount());
        assertEquals(19800, ClockRules.billing(19800, 1, 60, 20, false, EarlyChargeMode.HALF_CLOCK).amount());
    }

    @Test
    void seatConcurrencyByConfig() {
        assertFalse(ClockRules.seatBlocked(true, 1), "默认允许一个客位多个钟（四手）");
        assertTrue(ClockRules.seatBlocked(false, 1));
        assertFalse(ClockRules.seatBlocked(false, 0));
    }

    @Test
    void refundQueuePositionByConfig() {
        ClockOrderDO o = new ClockOrderDO();
        o.setDispatchType(ClockOrderDO.ROTATION);
        o.setPrevQueueAtUtc(T0);
        LocalDateTime now = T0.plusHours(1);
        // 默认：未上钟回原位、上钟后排队尾
        assertEquals(T0, ClockRules.queueAtAfterRefund(o, false, false, RefundQueuePosition.RESTORE_IF_NOT_STARTED, now));
        assertEquals(now, ClockRules.queueAtAfterRefund(o, true, false, RefundQueuePosition.RESTORE_IF_NOT_STARTED, now));
        assertEquals(now, ClockRules.queueAtAfterRefund(o, true, false, null, now), "未配置按默认");
        // 一律回原位 / 一律排队尾
        assertEquals(T0, ClockRules.queueAtAfterRefund(o, true, false, RefundQueuePosition.ALWAYS_RESTORE, now));
        assertEquals(now, ClockRules.queueAtAfterRefund(o, false, false, RefundQueuePosition.ALWAYS_TAIL, now));
    }

    @Test
    void restReturnPositionByConfig() {
        RotationDO r = new RotationDO();
        r.setQueueAtUtc(T0);
        LocalDateTime now = T0.plusHours(2);
        // 去休息：保留原排队时间
        assertEquals(T0, RotationService.queueAtOnStatusChange(r, RotationDO.IDLE, RotationDO.RESTING, RestReturnPosition.TAIL, now));
        // 默认 TAIL：休息回来排队尾
        assertEquals(now, RotationService.queueAtOnStatusChange(r, RotationDO.RESTING, RotationDO.IDLE, RestReturnPosition.TAIL, now));
        // KEEP：回到休息前的位置
        assertEquals(T0, RotationService.queueAtOnStatusChange(r, RotationDO.RESTING, RotationDO.IDLE, RestReturnPosition.KEEP, now));
        // 下班后再签到总是队尾
        assertEquals(now, RotationService.queueAtOnStatusChange(r, RotationDO.OFF, RotationDO.IDLE, RestReturnPosition.KEEP, now));
    }

}
