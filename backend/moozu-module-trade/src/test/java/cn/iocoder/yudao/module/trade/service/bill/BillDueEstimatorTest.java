package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.fee.RoomFeeCalculator;
import cn.iocoder.yudao.module.trade.service.rule.RoomPricingService;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 房态批量应收预估（E1 修 N+1）与逐个 {@link BillService#estimateDue} 结果必须完全一致：
 * 并房（并入会话的明细与占用段计入目标会话）、冲销商品明细（VOID 计入商品金额）、非消费中账单取已定应收、
 * 没有账单为 null、计价失败为 null、门店没配计价规则走旧算法；并且批量版的 SQL 次数与包房数无关。
 */
class BillDueEstimatorTest {

    static final long STORE = 7L;
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 10, 12, 0);

    final BillMapper billMapper = mock(BillMapper.class);
    final BillItemMapper itemMapper = mock(BillItemMapper.class);
    final RoomSessionMapper sessionMapper = mock(RoomSessionMapper.class);
    final RoomOccupancyMapper occupancyMapper = mock(RoomOccupancyMapper.class);
    final RoomFeeCalculator feeCalculator = mock(RoomFeeCalculator.class);
    final RoomPricingService pricing = mock(RoomPricingService.class);
    final StoreMapper storeMapper = mock(StoreMapper.class);
    final TradeClock clock = mock(TradeClock.class);

    final List<RoomSessionDO> sessions = new ArrayList<>();
    final List<BillDO> bills = new ArrayList<>();
    final List<BillItemDO> items = new ArrayList<>();
    final List<RoomOccupancyDO> segments = new ArrayList<>();
    final StoreDO store = new StoreDO();
    final AtomicInteger queries = new AtomicInteger();

    BillService single;
    BillDueEstimator batch;

    @BeforeEach
    void setUp() {
        StoreContextHolder.setStoreId(STORE);
        store.setId(STORE);
        store.setRoomPricingRuleId("room-r");
        when(clock.now()).thenReturn(Instant.parse("2026-12-10T15:00:00Z"));
        when(storeMapper.selectById(STORE)).thenAnswer(i -> count(store));
        // 内存假表：单个版本按条件取，批量版的 selectList(wrapper) 直接给全表（多给的行批量版按会话编号对不上就不用，
        // 与真实 SQL 的过滤结果等价）
        when(billMapper.selectBySessionId(anyLong())).thenAnswer(i -> count(
                bills.stream().filter(b -> b.getSessionId().equals(i.getArgument(0))).findFirst().orElse(null)));
        when(billMapper.selectList(any(Wrapper.class))).thenAnswer(i -> count(new ArrayList<>(bills)));
        when(sessionMapper.selectListByMergedInto(anyLong())).thenAnswer(i -> count(sessions.stream()
                .filter(s -> i.getArgument(0).equals(s.getMergedIntoSessionId())).toList()));
        when(sessionMapper.selectList(any(Wrapper.class))).thenAnswer(i -> count(new ArrayList<>(sessions)));
        when(itemMapper.selectListByBillIds(anyCollection())).thenAnswer(i -> {
            Collection<?> ids = i.getArgument(0);
            return count(items.stream().filter(x -> ids.contains(x.getBillId())).toList());
        });
        when(occupancyMapper.selectListBySessions(anyCollection())).thenAnswer(i -> {
            Collection<?> ids = i.getArgument(0);
            return count(segments.stream().filter(x -> ids.contains(x.getSessionId()))
                    .sorted(Comparator.comparing(RoomOccupancyDO::getStartAtUtc)).toList());
        });
        // 假计价：结果依赖主会话、占用段（顺序、房型、时长）和商品金额，任何一项传错都会对不上
        when(pricing.price(any(), any(), anyList(), any(), anyLong())).thenAnswer(i -> {
            long main = i.getArgument(1);
            List<RoomOccupancyDO> segs = i.getArgument(2);
            long goods = i.getArgument(4);
            if (segs.stream().anyMatch(s -> "BAD".equals(s.getRoomType()))) {
                throw new IllegalStateException("计价失败");
            }
            RoomPricingService.Result r = new RoomPricingService.Result();
            for (int k = 0; k < segs.size(); k++) {
                RoomPricingService.Line line = new RoomPricingService.Line();
                line.setAmount((k + 1) * 1000L + segs.get(k).getRoomId() + segs.get(k).getStartAtUtc().getMinute() + main * 7);
                r.getRoomLines().add(line);
            }
            r.setDiscountAmount(goods / 10);
            r.setMinChargeTopUp(goods > 5000 ? 0 : 777);
            return r;
        });
        when(feeCalculator.fee(anyString(), any(), any())).thenAnswer(i ->
                ((String) i.getArgument(0)).length() * 100L + ((LocalDateTime) i.getArgument(1)).getMinute());

        single = new BillService();
        batch = new BillDueEstimator();
        for (Object target : List.of(single, batch)) {
            ReflectionTestUtils.setField(target, "billMapper", billMapper);
            ReflectionTestUtils.setField(target, "itemMapper", itemMapper);
            ReflectionTestUtils.setField(target, "sessionMapper", sessionMapper);
            ReflectionTestUtils.setField(target, "occupancyMapper", occupancyMapper);
            ReflectionTestUtils.setField(target, "feeCalculator", feeCalculator);
            ReflectionTestUtils.setField(target, "roomPricingService", pricing);
            ReflectionTestUtils.setField(target, "storeMapper", storeMapper);
            ReflectionTestUtils.setField(target, "clock", clock);
        }
    }

    @AfterEach
    void tearDown() {
        StoreContextHolder.clear();
    }

    private <T> T count(T v) {
        queries.incrementAndGet();
        return v;
    }

    private void session(long id, Long mergedInto) {
        RoomSessionDO s = new RoomSessionDO();
        s.setId(id);
        s.setMergedIntoSessionId(mergedInto);
        s.setStatus(mergedInto == null ? "OPEN" : "MERGED");
        sessions.add(s);
    }

    private void bill(long id, long sessionId, String status, long amountDue) {
        BillDO b = new BillDO();
        b.setId(id);
        b.setSessionId(sessionId);
        b.setStatus(status);
        b.setAmountDue(amountDue);
        bills.add(b);
    }

    private void item(long id, long billId, String type, long amount, Long reverses) {
        BillItemDO x = new BillItemDO();
        x.setId(id);
        x.setBillId(billId);
        x.setItemType(type);
        x.setAmount(amount);
        x.setReversesItemId(reverses);
        items.add(x);
    }

    private void segment(long sessionId, long roomId, String roomType, int startMinute, Integer endMinute) {
        RoomOccupancyDO o = new RoomOccupancyDO();
        o.setId(sessionId * 100 + roomId);
        o.setSessionId(sessionId);
        o.setRoomId(roomId);
        o.setRoomType(roomType);
        o.setStartAtUtc(T0.plusMinutes(startMinute));
        o.setEndAtUtc(endMinute == null ? null : T0.plusMinutes(endMinute));
        segments.add(o);
    }

    private void scenario() {
        // A（1）消费中，并入了 C（3）：C 的明细和占用段计入 A
        session(1, null);
        session(3, 1L);
        bill(101, 1, "OPEN", 0);
        bill(103, 3, "MERGED", 0);
        item(1001, 101, "PRODUCT", 3800, null);
        item(1002, 101, "SERVICE", 16800, null);
        item(1003, 103, "PRODUCT", 2800, null);
        item(1004, 101, "ADJUST", -500, null);
        segment(1, 11, "KTV_MEDIUM", 5, null);
        segment(3, 13, "KTV_SMALL", 1, 40);
        // B（2）消费中：冲销了一条商品（VOID 计入商品金额）
        session(2, null);
        bill(102, 2, "OPEN", 0);
        item(2001, 102, "PRODUCT", 5800, null);
        item(2002, 102, "VOID", -5800, 2001L);
        item(2003, 102, "PRODUCT", 1500, null);
        segment(2, 12, "SPA", 7, null);
        // D（4）结账中：取已定应收
        session(4, null);
        bill(104, 4, "SETTLING", 45600);
        segment(4, 14, "KTV_MEDIUM", 3, null);
        // E（5）没有账单
        session(5, null);
        // F（6）计价失败 → null
        session(6, null);
        bill(106, 6, "OPEN", 0);
        segment(6, 16, "BAD", 2, null);
    }

    private Map<Long, BillDO> billsOf(long... sessionIds) {
        Map<Long, BillDO> m = new LinkedHashMap<>();
        for (long id : sessionIds) {
            m.put(id, bills.stream().filter(b -> b.getSessionId() == id).findFirst().orElse(null));
        }
        return m;
    }

    private void assertSameAsSingle(Map<Long, BillDO> in) {
        Map<Long, Long> expected = new HashMap<>();
        in.forEach((id, b) -> expected.put(id, single.estimateDue(id, b)));
        Map<Long, Long> actual = batch.estimate(in);
        assertEquals(expected, actual);
    }

    @Test
    void sameAsSingle_withPricingRule() {
        scenario();
        Map<Long, BillDO> in = billsOf(1, 2, 4, 5, 6);
        assertSameAsSingle(in);
        Map<Long, Long> r = batch.estimate(in);
        assertNotNull(r.get(1L));
        assertNotNull(r.get(2L));
        assertEquals(45600L, r.get(4L));
        assertNull(r.get(5L));
        assertNull(r.get(6L));
        assertTrue(r.containsKey(5L) && r.containsKey(6L));
    }

    @Test
    void sameAsSingle_withoutPricingRule() {
        store.setRoomPricingRuleId(null);
        scenario();
        assertSameAsSingle(billsOf(1, 2, 4, 5, 6));
    }

    @Test
    void queryCountIndependentOfRoomCount() {
        for (long s = 1; s <= 30; s++) {
            session(s, null);
            bill(100 + s, s, "OPEN", 0);
            item(1000 + s, 100 + s, "PRODUCT", 1000 * s, null);
            segment(s, s, "KTV_MEDIUM", (int) s, null);
        }
        long[] ids = sessions.stream().mapToLong(RoomSessionDO::getId).toArray();
        Map<Long, BillDO> in = billsOf(ids);
        queries.set(0);
        Map<Long, Long> r = batch.estimate(in);
        assertEquals(30, r.values().stream().filter(Objects::nonNull).count());
        // 并入会话 + 账单 + 明细 + 占用段 + 门店，固定 5 次（计价规则读取在 RoomPricingService 里，这里是假实现）
        assertEquals(5, queries.get());
        queries.set(0);
        in.forEach((id, b) -> single.estimateDue(id, b));
        assertTrue(queries.get() >= 30 * 5, "逐个估算每间包房多条 SQL：" + queries.get());
        assertSameAsSingle(in);
    }

    @Test
    void emptyAndNonOpenOnly_noQueries() {
        assertTrue(batch.estimate(Map.of()).isEmpty());
        scenario();
        queries.set(0);
        Map<Long, Long> r = batch.estimate(billsOf(4, 5));
        assertEquals(0, queries.get());
        assertEquals(45600L, r.get(4L));
        assertNull(r.get(5L));
        assertEquals(Set.of(4L, 5L), r.keySet().stream().collect(Collectors.toSet()));
    }

}
