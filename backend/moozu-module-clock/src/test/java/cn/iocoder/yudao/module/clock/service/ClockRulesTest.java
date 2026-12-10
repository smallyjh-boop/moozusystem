package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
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

}
