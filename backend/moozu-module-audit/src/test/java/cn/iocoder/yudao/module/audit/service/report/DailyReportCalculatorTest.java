package cn.iocoder.yudao.module.audit.service.report;

import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.SensitiveOpLogDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.audit.service.ai.AiReportGenerator;
import cn.iocoder.yudao.module.audit.service.ai.TemplateAiReportGenerator;
import cn.iocoder.yudao.module.audit.service.anomaly.AnomalyRules;
import cn.iocoder.yudao.module.audit.service.auth.AuthCodes;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockCommissionDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.OpType;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 营业日报口径、账实核对规则、AI 日报模板、授权码工具（纯函数） */
class DailyReportCalculatorTest {

    static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    static final LocalDateTime START = LocalDateTime.of(2026, 12, 9, 22, 0); // 上海 06:00 切换 → UTC 前一天 22:00
    static final LocalDateTime END = START.plusDays(1);

    private static BillDO bill(long id, long session, String status, long due) {
        BillDO b = new BillDO();
        b.setId(id);
        b.setSessionId(session);
        b.setStatus(status);
        b.setAmountDue(due);
        b.setPaidAmount("PAID".equals(status) ? due : 0);
        b.setBusinessDate(DAY);
        return b;
    }

    private static BillItemDO item(long id, long bill, String type, int qty, long unit, Long reverses) {
        BillItemDO i = new BillItemDO();
        i.setId(id);
        i.setBillId(bill);
        i.setItemType(type);
        i.setQuantity(qty);
        i.setUnitPrice(unit);
        i.setAmount(unit * qty);
        i.setReversesItemId(reverses);
        return i;
    }

    private static RoomSessionDO session(long id, String status, int guests, Long member, Long mergedInto) {
        RoomSessionDO s = new RoomSessionDO();
        s.setId(id);
        s.setStatus(status);
        s.setGuestCount(guests);
        s.setMemberId(member);
        s.setMergedIntoSessionId(mergedInto);
        s.setBusinessDate(DAY);
        return s;
    }

    private static RoomOccupancyDO seg(long session, long room, LocalDateTime start, LocalDateTime end) {
        RoomOccupancyDO o = new RoomOccupancyDO();
        o.setSessionId(session);
        o.setRoomId(room);
        o.setStartAtUtc(start);
        o.setEndAtUtc(end);
        return o;
    }

    private static BillPaymentDO pay(long bill, String method, long amount) {
        BillPaymentDO p = new BillPaymentDO();
        p.setBillId(bill);
        p.setMethod(method);
        p.setAmount(amount);
        p.setStatus("SUCCESS");
        return p;
    }

    DailyReportCalculator.Input input() {
        DailyReportCalculator.Input in = new DailyReportCalculator.Input();
        in.setBusinessDate(DAY);
        in.setCurrency("CNY");
        in.setDayStartUtc(START);
        in.setDayEndUtc(END);
        in.setNowUtc(END.plusHours(1));
        // 会话 1：结清 30000（会员 M1），并入会话 3；会话 2：结清 9000 后折扣；会话 4：取消；会话 5：未结清
        in.setBills(List.of(bill(101, 1, "PAID", 30000), bill(102, 2, "PAID", 9000), bill(103, 3, "MERGED", 0),
                bill(104, 4, "CANCELLED", 0), bill(105, 5, "OPEN", 0)));
        in.setSessions(List.of(session(1, "CLOSED", 4, 900L, null), session(2, "CLOSED", 2, null, null),
                session(3, "MERGED", 3, null, 1L), session(4, "CANCELLED", 1, null, null), session(5, "OPEN", 2, null, null)));
        in.setMergedSessions(List.of(session(3, "MERGED", 3, null, 1L)));
        in.setItems(List.of(
                item(1, 101, "ROOM_FEE", 1, 20000, null),
                item(2, 101, "PRODUCT", 2, 3000, null),
                item(3, 103, "PRODUCT", 1, 4000, null),         // 并入账单的明细
                item(4, 101, "PRODUCT", 1, 0, null),            // 赠送
                item(5, 102, "PRODUCT", 1, 5000, null),
                item(6, 102, "VOID", -1, 5000, 5L),             // 冲销
                item(7, 102, "ROOM_FEE", 1, 10000, null),
                item(8, 102, "ADJUST", 1, -1000, null),         // 手工折扣
                item(9, 101, "DISCOUNT", 1, -2000, null),       // 规则折扣
                item(10, 101, "SERVICE", 1, 2000, null)));
        in.setPayments(List.of(pay(101, "CASH", 10000), pay(101, "STORED_VALUE", 20000), pay(102, "CASH", 9000)));
        in.setBillSegments(List.of(seg(1, 1001, START.plusHours(2), START.plusHours(3)),
                seg(1, 1002, START.plusHours(3), START.plusHours(5)), seg(2, 1003, START.plusHours(1), START.plusHours(2))));
        in.setWindowSegments(List.of(seg(1, 1001, START.plusHours(2), START.plusHours(3)),
                seg(1, 1002, START.plusHours(3), START.plusHours(5)), seg(2, 1003, START.plusHours(1), START.plusHours(2)),
                seg(9, 1003, START.minusHours(1), START.plusMinutes(30)),   // 跨营业日：只算窗口内 30 分钟
                seg(5, 1001, END.minusHours(1), null)));                    // 未结束：截到窗口结束
        in.setRooms(new TreeMap<>(Map.of(1001L, "A01", 1002L, "A02", 1003L, "A03", 1004L, "A04")));
        ClockOrderDO o = new ClockOrderDO();
        o.setStatus(ClockOrderDO.FINISHED);
        o.setTechnicianId(7L);
        o.setBillAmount(19800L);
        o.setActualMinutes(60);
        in.setClockOrders(List.of(o));
        ClockCommissionDO c = new ClockCommissionDO();
        c.setTechnicianId(7L);
        c.setCommissionAmount(5940L);
        in.setCommissions(List.of(c));
        in.setTechnicianNames(Map.of(7L, "007 七号"));
        in.setMemberLevels(Map.of(900L, "GOLD"));
        in.setSongCount(12);
        AnomalyEventDO a = new AnomalyEventDO();
        a.setAnomalyType(AnomalyEventDO.POWER_NO_SESSION);
        a.setLevel(AnomalyEventDO.HIGH);
        a.setAmount(0L);
        a.setMinutes(40L);
        a.setTitle("包房通电 40 分钟但没有开台会话");
        in.setAnomalies(List.of(a));
        SensitiveOpLogDO ok = new SensitiveOpLogDO();
        ok.setResult(SensitiveOpLogDO.ALLOWED);
        SensitiveOpLogDO denied = new SensitiveOpLogDO();
        denied.setResult(SensitiveOpLogDO.DENIED);
        in.setSensitiveOps(List.of(ok, denied, denied));
        in.setCancelOverrideCount(1);
        return in;
    }

    private static StoreDailyDimDO dim(List<StoreDailyDimDO> dims, String type, String code) {
        return dims.stream().filter(d -> d.getDimType().equals(type) && d.getDimCode().equals(code)).findFirst().orElse(null);
    }

    @Test
    void calculate() {
        DailyReportCalculator.Output out = DailyReportCalculator.calculate(input());
        StoreDailyReportDO r = out.report();
        assertEquals(39000, r.getRevenue());
        assertEquals(2, r.getPaidBillCount());
        assertEquals(1, r.getUnpaidBillCount());
        assertEquals(19500, r.getAvgBill());
        assertEquals(3, r.getSessionCount(), "不含并入、不含取消；含未结清");
        assertEquals(1, r.getCancelledSessionCount());
        assertEquals(4 + 3 + 2, r.getGuestCount(), "结清会话 + 并入会话的客人");
        assertEquals(3000, r.getDiscountAmount(), "规则折扣 2000 + 手工折扣 1000");
        assertEquals(5000, r.getVoidAmount());
        assertEquals(1, r.getGiftCount());
        List<StoreDailyDimDO> dims = out.dims();
        assertEquals(19000, dim(dims, StoreDailyDimDO.PAY_METHOD, "CASH").getAmount());
        assertEquals(20000, dim(dims, StoreDailyDimDO.PAY_METHOD, "STORED_VALUE").getAmount());
        assertEquals(6000 + 4000 + 0 + 5000 - 5000, dim(dims, StoreDailyDimDO.CATEGORY, "PRODUCT").getAmount(),
                "冲销计入被冲销明细的品类；并入账单的明细计入");
        assertEquals(30000, dim(dims, StoreDailyDimDO.CATEGORY, "ROOM_FEE").getAmount());
        // 包房：会话 1 最后在 A02
        assertEquals(30000, dim(dims, StoreDailyDimDO.ROOM, "1002").getAmount());
        assertEquals(9000, dim(dims, StoreDailyDimDO.ROOM, "1003").getAmount());
        assertEquals(60 + 60, dim(dims, StoreDailyDimDO.ROOM, "1001").getMinutes(), "1 小时 + 未结束的 1 小时");
        assertEquals(60 + 30, dim(dims, StoreDailyDimDO.ROOM, "1003").getMinutes());
        assertEquals(0, dim(dims, StoreDailyDimDO.ROOM, "1004").getMinutes());
        assertEquals(120 * 10000 / 1440, dim(dims, StoreDailyDimDO.ROOM, "1002").getRatioBps());
        assertEquals(4, r.getRoomCount());
        assertEquals(120 + 120 + 90, r.getRoomOccupiedMinutes());
        assertEquals((int) (330L * 10000 / (1440 * 4)), r.getRoomUtilizationBps());
        // 技师
        StoreDailyDimDO tech = dim(dims, StoreDailyDimDO.TECHNICIAN, "7");
        assertEquals(19800, tech.getAmount());
        assertEquals(5940, tech.getExtraAmount());
        assertEquals("007 七号", tech.getDimName());
        assertEquals(1, r.getClockCount());
        assertEquals(5940, r.getCommissionAmount());
        // 会员
        assertEquals(1, r.getMemberBillCount());
        assertEquals(30000, r.getMemberRevenue());
        assertEquals(1, r.getMemberCount());
        assertEquals(30000, dim(dims, StoreDailyDimDO.MEMBER_LEVEL, "GOLD").getAmount());
        // 异常与授权
        assertEquals(1, r.getAnomalyHighCount());
        assertEquals(1, dim(dims, StoreDailyDimDO.ANOMALY_TYPE, "POWER_NO_SESSION").getQty());
        assertEquals(1, r.getAuthCount());
        assertEquals(2, r.getAuthDeniedCount());
        assertEquals(1, r.getCancelOverrideCount());
        assertEquals(12, r.getSongCount());
    }

    @Test
    void templateUsesReportNumbersOnly() {
        DailyReportCalculator.Output out = DailyReportCalculator.calculate(input());
        StoreDailyReportDO r = out.report();
        AnomalyEventDO a = new AnomalyEventDO();
        a.setAnomalyType(AnomalyEventDO.POWER_NO_SESSION);
        a.setLevel(AnomalyEventDO.HIGH);
        a.setTitle("包房通电 40 分钟但没有开台会话");
        StoreDailyReportDO prev = new StoreDailyReportDO();
        prev.setRevenue(30000L);
        AiReportGenerator.AiReport ai = new TemplateAiReportGenerator().generate(
                new AiReportGenerator.Context("一号店", r, out.dims(), List.of(a), prev));
        assertTrue(ai.title().contains("一号店") && ai.title().contains("2026-12-10"));
        assertTrue(ai.highlights().get(0).contains("营收 390.00 CNY") && ai.highlights().get(0).contains("结清 2 单"), ai.highlights().get(0));
        assertTrue(ai.highlights().get(1).contains("增长 30.0%"), ai.highlights().get(1));
        assertTrue(ai.highlights().stream().anyMatch(h -> h.contains("A02") && h.contains("300.00")));
        assertTrue(ai.highlights().stream().anyMatch(h -> h.contains("007 七号") && h.contains("1 个钟")));
        assertTrue(ai.anomalies().stream().anyMatch(h -> h.contains("[高] 包房通电 40 分钟")));
        assertTrue(ai.anomalies().stream().anyMatch(h -> h.contains("2 次敏感操作")));
        assertTrue(ai.suggestions().stream().anyMatch(h -> h.contains("1 条高等级异常")));
        assertTrue(ai.suggestions().stream().anyMatch(h -> h.contains("继电器")));
        assertTrue(ai.suggestions().stream().anyMatch(h -> h.contains("利用率偏低")));
        assertTrue(ai.suggestions().stream().anyMatch(h -> h.contains("1 张账单未结清")));
        assertTrue(ai.content().contains("【亮点】") && ai.content().contains("【异常】") && ai.content().contains("【建议】"));
    }

    @Test
    void anomalyRules() {
        LocalDateTime t = LocalDateTime.of(2026, 12, 10, 12, 0);
        var power = new AnomalyRules.Span(t, t.plusMinutes(60));
        assertEquals(3600, AnomalyRules.uncoveredSeconds(power, List.of()));
        assertEquals(20 * 60, AnomalyRules.uncoveredSeconds(power, List.of(
                new AnomalyRules.Span(t.plusMinutes(10), t.plusMinutes(40)),
                new AnomalyRules.Span(t.plusMinutes(30), t.plusMinutes(50)))), "重叠的占用段不重复扣");
        assertEquals(0, AnomalyRules.uncoveredSeconds(power, List.of(new AnomalyRules.Span(t.minusHours(1), t.plusHours(2)))));
        assertEquals(AnomalyEventDO.HIGH, AnomalyRules.powerNoSessionLevel(31 * 60, 30));
        assertEquals(AnomalyEventDO.MEDIUM, AnomalyRules.powerNoSessionLevel(30 * 60, 30));
        assertNull(AnomalyRules.sessionPowerLevel(600, 600, 10));
        assertEquals(AnomalyEventDO.MEDIUM, AnomalyRules.sessionPowerLevel(601, 0, 10));
        assertEquals(AnomalyEventDO.HIGH, AnomalyRules.sessionPowerLevel(0, 601, 10));
        assertTrue(AnomalyRules.songOutsideSession(t.minusMinutes(6), t, null, 5));
        assertFalse(AnomalyRules.songOutsideSession(t.minusMinutes(5), t, null, 5));
        assertTrue(AnomalyRules.songOutsideSession(t.plusHours(2), t, t.plusHours(1), 5));
        assertFalse(AnomalyRules.songOutsideSession(t.plusMinutes(30), t, t.plusHours(1), 5));
    }

    @Test
    void dayWindowAndAuthCodes() {
        StoreDO store = new StoreDO();
        store.setTimezone("Asia/Shanghai");
        store.setBusinessDayCutover(LocalTime.of(6, 0));
        AuditClock.DayWindow w = AuditClock.window(store, DAY);
        assertEquals(START, w.startUtc());
        assertEquals(END, w.endUtc());
        assertEquals(1440, w.minutes());
        String d1 = AuthCodes.digest("pepper", 1L, 11L, "12345678");
        assertEquals(64, d1.length());
        assertEquals(d1, AuthCodes.digest("pepper", 1L, 11L, " 12345678 "));
        assertNotEquals(d1, AuthCodes.digest("pepper", 1L, 12L, "12345678"), "不同门店摘要不同");
        assertNotEquals(d1, AuthCodes.digest("other", 1L, 11L, "12345678"), "不同密钥摘要不同");
        assertEquals(8, AuthCodes.newCode(8).length());
        assertEquals(EnumSet.of(OpType.DISCOUNT, OpType.GIFT), AuthCodes.parse("GIFT, DISCOUNT"));
        assertEquals("DISCOUNT,GIFT", AuthCodes.join(List.of(OpType.GIFT, OpType.DISCOUNT)));
        assertEquals("12.50", AuthCodes.money(1250, "CNY"));
        assertEquals("1250", AuthCodes.money(1250, "JPY"));
    }


    // ==================== 第 32 条：已结账退款冲减营业额（配置 report.daily.refundMode） ====================

    @Test
    void refundDeductedByDefaultAndConfigurable() {
        DailyReportCalculator.Input in = input();
        long revenue = DailyReportCalculator.calculate(in).report().getRevenue();
        in.setRefunds(List.of(pay(101, "WECHAT", -1200), pay(102, "CASH", -300)));
        // 默认 REFUND_DAY：冲减
        StoreDailyReportDO r = DailyReportCalculator.calculate(in).report();
        assertEquals("REFUND_DAY", r.getRefundMode());
        assertEquals(1500, r.getRefundAmount());
        assertEquals(revenue - 1500, r.getNetRevenue());
        assertEquals(revenue, r.getRevenue(), "营收（应收）口径不变，账单不动");
        // ORIGINAL_DAY：同样冲减（取数不同，由服务按原营业日取）
        in.setRefundMode(cn.iocoder.yudao.module.audit.framework.AuditConfigKeys.RefundRevenueMode.ORIGINAL_DAY);
        assertEquals(revenue - 1500, DailyReportCalculator.calculate(in).report().getNetRevenue());
        // NONE：不冲减，只单列
        in.setRefundMode(cn.iocoder.yudao.module.audit.framework.AuditConfigKeys.RefundRevenueMode.NONE);
        StoreDailyReportDO none = DailyReportCalculator.calculate(in).report();
        assertEquals(1500, none.getRefundAmount());
        assertEquals(revenue, none.getNetRevenue());
    }

}
