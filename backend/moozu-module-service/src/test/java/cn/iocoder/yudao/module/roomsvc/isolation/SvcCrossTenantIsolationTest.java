package cn.iocoder.yudao.module.roomsvc.isolation;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.*;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 包房服务模块跨租户、跨门店交叉测试（H2）：两个租户 × 每个租户两家门店，每张门店级表每家门店一行，且故意用相同的业务键
 * （同一包房编号、会话编号、幂等键、令牌摘要、支付单号）。覆盖通用 CRUD 和全部手写 @Update：
 * 在 A 的上下文里查不到、改不到、删不到 B 的数据；插入时 tenant_id / store_id 来自上下文；品牌级表只按租户隔离。
 * 另含两项并发：挂账额度条件原子扣减不超额、取酒剩余数量条件扣减不超取。
 */
@Import(SvcIsolationDbTestConfiguration.class)
class SvcCrossTenantIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final long ROOM = 300L;
    static final long SESSION = 900L;
    static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 10, 12, 0);

    @Resource private SvcStoreSkuMapper svcStoreSkuMapper;
    @Resource private SvcOrderMapper svcOrderMapper;
    @Resource private SvcOrderLineMapper svcOrderLineMapper;
    @Resource private SvcTicketMapper svcTicketMapper;
    @Resource private SvcCallMapper svcCallMapper;
    @Resource private WineDepositMapper wineDepositMapper;
    @Resource private WineLogMapper wineLogMapper;
    @Resource private ReservationMapper reservationMapper;
    @Resource private ReservationLockMapper reservationLockMapper;
    @Resource private ReservationAuditMapper reservationAuditMapper;
    @Resource private SvcCategoryMapper svcCategoryMapper;
    @Resource private SvcProductMapper svcProductMapper;
    @Resource private SvcSkuMapper svcSkuMapper;
    @Resource private CorpCustomerMapper corpCustomerMapper;
    @Resource private CorpSignerMapper corpSignerMapper;
    @Resource private CorpChargeMapper corpChargeMapper;
    @Resource private CorpStatementMapper corpStatementMapper;
    @Resource private CorpRepaymentMapper corpRepaymentMapper;
    @Resource private CorpRepaymentAllocMapper corpRepaymentAllocMapper;
    @Resource private DataSource dataSource;

    private JdbcTemplate jdbc;
    private final Map<Long, List<Long>> stores = Map.of(T1, List.of(11L, 12L), T2, List.of(21L, 22L));
    /** 表 → 门店 → 行 id */
    private final Map<String, Map<Long, Long>> rows = new LinkedHashMap<>();
    /** 品牌级表 → 租户 → 行 id */
    private final Map<String, Map<Long, Long>> tenantRows = new LinkedHashMap<>();

    private record StoreLevel<T extends StoreBaseDO>(String table, BaseMapperX<T> mapper, Supplier<T> factory,
                                                     Function<T, Long> id, BiConsumer<T, Long> setId) {}

    private List<StoreLevel<? extends StoreBaseDO>> levels;

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        levels = List.of(
                new StoreLevel<>("moozu_svc_store_sku", svcStoreSkuMapper, this::storeSku, SvcStoreSkuDO::getId, SvcStoreSkuDO::setId),
                new StoreLevel<>("moozu_svc_order", svcOrderMapper, this::order, SvcOrderDO::getId, SvcOrderDO::setId),
                new StoreLevel<>("moozu_svc_order_line", svcOrderLineMapper, () -> line(0L), SvcOrderLineDO::getId, SvcOrderLineDO::setId),
                new StoreLevel<>("moozu_svc_ticket", svcTicketMapper, () -> ticket(0L), SvcTicketDO::getId, SvcTicketDO::setId),
                new StoreLevel<>("moozu_svc_call", svcCallMapper, this::call, SvcCallDO::getId, SvcCallDO::setId),
                new StoreLevel<>("moozu_svc_wine", wineDepositMapper, () -> wine(3), WineDepositDO::getId, WineDepositDO::setId),
                new StoreLevel<>("moozu_svc_wine_log", wineLogMapper, () -> wineLog(0L), WineLogDO::getId, WineLogDO::setId),
                new StoreLevel<>("moozu_svc_reservation", reservationMapper, this::reservation, ReservationDO::getId, ReservationDO::setId),
                new StoreLevel<>("moozu_svc_reservation_lock", reservationLockMapper, this::lockRow, ReservationLockDO::getId, ReservationLockDO::setId),
                new StoreLevel<>("moozu_svc_reservation_audit", reservationAuditMapper, this::rsvAudit, ReservationAuditDO::getId, ReservationAuditDO::setId));
        for (long tenant : List.of(T1, T2)) {
            TenantUtils.execute(tenant, () -> {
                SvcCategoryDO c = new SvcCategoryDO();
                c.setName("酒水");
                c.setSort(0);
                c.setStatus(0);
                svcCategoryMapper.insert(c);
                tenantPut("moozu_svc_category", tenant, c.getId());
                SvcProductDO p = new SvcProductDO();
                p.setCategoryId(c.getId());
                p.setCode("BEER");
                p.setName("啤酒");
                p.setUnit("瓶");
                p.setStation("BAR");
                p.setSort(0);
                p.setStatus(0);
                svcProductMapper.insert(p);
                tenantPut("moozu_svc_product", tenant, p.getId());
                SvcSkuDO s = new SvcSkuDO();
                s.setProductId(p.getId());
                s.setSpecName("单瓶");
                s.setPrice(1500L);
                s.setCurrency("CNY");
                s.setSort(0);
                s.setStatus(0);
                svcSkuMapper.insert(s);
                tenantPut("moozu_svc_sku", tenant, s.getId());
                CorpCustomerDO cu = customer(10000L);
                corpCustomerMapper.insert(cu);
                tenantPut("moozu_svc_corp_customer", tenant, cu.getId());
                CorpSignerDO sg = new CorpSignerDO();
                sg.setCustomerId(cu.getId());
                sg.setName("李经理");
                sg.setStatus(0);
                corpSignerMapper.insert(sg);
                tenantPut("moozu_svc_corp_signer", tenant, sg.getId());
                CorpStatementDO st = statement(cu.getId());
                corpStatementMapper.insert(st);
                tenantPut("moozu_svc_corp_statement", tenant, st.getId());
                CorpChargeDO ch = charge(cu.getId(), 5000L);
                corpChargeMapper.insert(ch);
                tenantPut("moozu_svc_corp_charge", tenant, ch.getId());
                CorpRepaymentDO rp = new CorpRepaymentDO();
                rp.setCustomerId(cu.getId());
                rp.setAmount(1000L);
                rp.setCurrency("CNY");
                rp.setMethod("TRANSFER");
                rp.setReceivedAtUtc(T0);
                rp.setIdempotencyKey("same-repay");
                corpRepaymentMapper.insert(rp);
                tenantPut("moozu_svc_corp_repayment", tenant, rp.getId());
                CorpRepaymentAllocDO al = new CorpRepaymentAllocDO();
                al.setRepaymentId(rp.getId());
                al.setChargeId(ch.getId());
                al.setAmount(1000L);
                corpRepaymentAllocMapper.insert(al);
                tenantPut("moozu_svc_corp_repayment_alloc", tenant, al.getId());
                for (int i = 0; i < 2; i++) {
                    long store = stores.get(tenant).get(i);
                    StoreUtils.execute(store, () -> seedStore(store));
                }
            });
        }
    }

    private void seedStore(long store) {
        for (StoreLevel<? extends StoreBaseDO> level : levels) {
            insertSeed(level, store);
        }
    }

    private <T extends StoreBaseDO> void insertSeed(StoreLevel<T> level, long store) {
        T e = level.factory().get();
        level.mapper().insert(e);
        rows.computeIfAbsent(level.table(), k -> new LinkedHashMap<>()).put(store, level.id().apply(e));
    }

    // ========== 工厂 ==========

    private SvcStoreSkuDO storeSku() {
        SvcStoreSkuDO s = new SvcStoreSkuDO();
        s.setSkuId(1L);
        s.setOnShelf(true);
        s.setSoldOut(false);
        return s;
    }

    private SvcOrderDO order() {
        SvcOrderDO o = new SvcOrderDO();
        o.setSessionId(SESSION);
        o.setRoomId(ROOM);
        o.setChannel(SvcOrderDO.CHANNEL_GUEST);
        o.setStatus(SvcOrderDO.PLACED);
        o.setTotalAmount(1500L);
        o.setCurrency("CNY");
        o.setBusinessDate(DAY);
        o.setPlacedAtUtc(T0);
        o.setIdempotencyKey("same-key");
        return o;
    }

    private SvcOrderLineDO line(Long orderId) {
        SvcOrderLineDO l = new SvcOrderLineDO();
        l.setOrderId(orderId);
        l.setLineNo(1);
        l.setSkuId(1L);
        l.setProductName("啤酒");
        l.setSpecName("单瓶");
        l.setQuantity(1);
        l.setUnitPrice(1500L);
        l.setAmount(1500L);
        l.setStation("BAR");
        return l;
    }

    private SvcTicketDO ticket(Long orderId) {
        SvcTicketDO t = new SvcTicketDO();
        t.setOrderId(orderId);
        t.setRoomId(ROOM);
        t.setStation("BAR");
        t.setContent("啤酒 × 1");
        t.setStatus(SvcTicketDO.PENDING);
        t.setCreatedAtUtc(T0);
        return t;
    }

    private SvcCallDO call() {
        SvcCallDO c = new SvcCallDO();
        c.setSessionId(SESSION);
        c.setRoomId(ROOM);
        c.setCallType("WATER");
        c.setChannel("GUEST");
        c.setStatus(SvcCallDO.PENDING);
        c.setTimedOut(false);
        c.setBusinessDate(DAY);
        c.setCreatedAtUtc(T0);
        return c;
    }

    private WineDepositDO wine(int qty) {
        WineDepositDO w = new WineDepositDO();
        w.setDepositNo("W0001");
        w.setAccountId(77L);
        w.setProductName("红酒");
        w.setUnit("瓶");
        w.setQuantity(qty);
        w.setRemaining(qty);
        w.setExpireDate(DAY.plusDays(30));
        w.setStatus(WineDepositDO.STORED);
        w.setBusinessDate(DAY);
        w.setDepositedAtUtc(T0);
        w.setIdempotencyKey("same-wine-" + UUID.randomUUID());
        return w;
    }

    private WineLogDO wineLog(Long wineId) {
        WineLogDO l = new WineLogDO();
        l.setWineId(wineId);
        l.setAction(WineLogDO.DEPOSIT);
        l.setQuantity(3);
        l.setRemainingAfter(3);
        l.setBusinessDate(DAY);
        l.setOccurredAtUtc(T0);
        l.setIdempotencyKey("same-log");
        return l;
    }

    private ReservationDO reservation() {
        ReservationDO r = new ReservationDO();
        r.setReservationNo("R0001");
        r.setRoomId(ROOM);
        r.setRoomType("KTV_MEDIUM");
        r.setGuestName("王先生");
        r.setGuestCount(4);
        r.setBusinessDate(DAY);
        r.setStartUtc(T0);
        r.setEndUtc(T0.plusHours(2));
        r.setHoldUntilUtc(T0.plusMinutes(15));
        r.setStatus(ReservationDO.BOOKED);
        r.setDepositAmount(10000L);
        r.setCurrency("CNY");
        r.setDepositStatus(ReservationDO.DEPOSIT_PAID);
        r.setDepositPaymentRef("MOCK-SAME");
        r.setIdempotencyKey("same-rsv");
        return r;
    }

    private ReservationAuditDO rsvAudit() {
        ReservationAuditDO a = new ReservationAuditDO();
        a.setReservationId(1L);
        a.setReservationNo("R0001");
        a.setAction(ReservationAuditDO.ACTION_NO_SHOW);
        a.setForced(false);
        a.setReason("没来");
        a.setStatusBefore(ReservationDO.BOOKED);
        a.setDepositAmount(10000L);
        a.setBusinessDate(DAY);
        a.setOccurredAtUtc(T0);
        return a;
    }

    private ReservationLockDO lockRow() {
        ReservationLockDO l = new ReservationLockDO();
        l.setLockSeq(0L);
        return l;
    }

    private CorpCustomerDO customer(long limit) {
        CorpCustomerDO c = new CorpCustomerDO();
        c.setCode("ACME");
        c.setName("某某公司");
        c.setCreditLimit(limit);
        c.setUsedAmount(0L);
        c.setCurrency("CNY");
        c.setTermDays(30);
        c.setStatus(0);
        return c;
    }

    private CorpStatementDO statement(Long customerId) {
        CorpStatementDO s = new CorpStatementDO();
        s.setCustomerId(customerId);
        s.setPeriod("2026-12");
        s.setPeriodStart(DAY.withDayOfMonth(1));
        s.setPeriodEnd(DAY.withDayOfMonth(31));
        s.setChargeCount(1);
        s.setChargeAmount(5000L);
        s.setSettledAmount(0L);
        s.setCurrency("CNY");
        s.setDueDate(DAY.withDayOfMonth(31).plusDays(30));
        s.setStatus(CorpStatementDO.OPEN);
        s.setGeneratedAtUtc(T0);
        return s;
    }

    private CorpChargeDO charge(Long customerId, long amount) {
        CorpChargeDO c = new CorpChargeDO();
        c.setCustomerId(customerId);
        c.setSignerId(1L);
        c.setOccurredStoreId(11L);
        c.setBillId(1L);
        c.setPaymentId(1L);
        c.setAmount(amount);
        c.setSettledAmount(0L);
        c.setCurrency("CNY");
        c.setBusinessDate(DAY);
        c.setChargedAtUtc(T0);
        c.setIdempotencyKey("same-charge");
        return c;
    }

    // ========== 工具 ==========

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private void tenantPut(String table, long tenant, Long id) {
        tenantRows.computeIfAbsent(table, k -> new HashMap<>()).put(tenant, id);
    }

    private long s(long tenant, int index) {
        return stores.get(tenant).get(index - 1);
    }

    private Long row(String table, long store) {
        return rows.get(table).get(store);
    }

    private <R> R in(long tenant, long store, Supplier<R> supplier) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, supplier));
    }

    private Map<String, Object> raw(String table, Long id) {
        List<Map<String, Object>> list = jdbc.queryForList("SELECT * FROM \"" + table + "\" WHERE \"id\" = ?", id);
        return list.isEmpty() ? null : list.get(0);
    }

    private static boolean deleted(Map<String, Object> row) {
        Object v = row.get("deleted");
        return v instanceof Boolean b ? b : ((Number) v).intValue() != 0;
    }

    private List<Long> allIds(String table) {
        return new ArrayList<>(rows.get(table).values());
    }

    private List<Long> others(long own) {
        return rows.get("moozu_svc_order").keySet().stream().filter(x -> x != own).toList();
    }

    // ========== 门店级：通用 CRUD ==========

    @Test
    void storeLevelCrudStaysInCurrentStore() {
        for (StoreLevel<? extends StoreBaseDO> level : levels) {
            crudCase(level);
        }
    }

    private <T extends StoreBaseDO> void crudCase(StoreLevel<T> level) {
        String table = level.table();
        long own = s(T1, 1);
        Long ownId = row(table, own);
        assertEquals(List.of(ownId), in(T1, own, () -> level.mapper().selectList()).stream().map(level.id()).toList(), table);
        assertEquals(List.of(ownId), in(T1, own, () -> level.mapper().selectByIds(allIds(table))).stream().map(level.id()).toList(), table);
        assertEquals(List.of(ownId), in(T1, own, () -> level.mapper().selectList(new QueryWrapper<T>().in("id", allIds(table))
                .or().eq("store_id", s(T2, 1)))).stream().map(level.id()).toList(), table + "：手写 store_id / OR 条件不能越过上下文");
        for (long other : others(own)) {
            assertNull(in(T1, own, () -> level.mapper().selectById(row(table, other))), table + " 跨店 selectById");
            Map<String, Object> before = raw(table, row(table, other));
            T update = level.factory().get();
            level.setId().accept(update, row(table, other));
            assertEquals(0, in(T1, own, () -> level.mapper().updateById(update)), table + " 跨店 updateById");
            assertEquals(before, raw(table, row(table, other)), table);
            assertEquals(0, in(T1, own, () -> level.mapper().deleteById(row(table, other))), table + " 跨店 deleteById");
            assertFalse(deleted(raw(table, row(table, other))), table);
        }
        assertEquals(1, in(T1, own, () -> level.mapper().update(new UpdateWrapper<T>().set("creator", "hacked").in("id", allIds(table)))), table);
        T entity = level.factory().get();
        entity.setStoreId(s(T2, 2));
        in(T1, s(T1, 2), () -> level.mapper().insert(entity));
        Map<String, Object> inserted = raw(table, level.id().apply(entity));
        assertEquals(s(T1, 2), ((Number) inserted.get("store_id")).longValue(), table + " store_id 必须来自上下文");
        assertEquals(T1, ((Number) inserted.get("tenant_id")).longValue(), table + " tenant_id 必须来自上下文");
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> level.mapper().selectList()), table + " 缺门店上下文必须报错");
    }

    // ========== 门店级：自定义方法（含手写 @Update） ==========

    @Test
    void ticketCallCustomMethods() {
        long own = s(T1, 1);
        assertEquals(row("moozu_svc_order", own), in(T1, own, () -> svcOrderMapper.selectByIdempotencyKey("same-key")).getId());
        assertEquals(1, in(T1, own, () -> svcOrderMapper.selectListBySessionIds(List.of(SESSION))).size());
        assertEquals(1, in(T1, own, () -> svcCallMapper.selectActiveList()).size());
        assertEquals(1, in(T1, own, () -> svcTicketMapper.selectListByStation("BAR", List.of(SvcTicketDO.PENDING))).size());
        for (long other : others(own)) {
            assertEquals(0, in(T1, own, () -> svcTicketMapper.markPrinted(row("moozu_svc_ticket", other), T0, "x")));
            assertEquals(0, in(T1, own, () -> svcTicketMapper.markDone(row("moozu_svc_ticket", other), T0)));
            assertEquals(0, in(T1, own, () -> svcCallMapper.accept(row("moozu_svc_call", other), T0, 1L)));
            assertEquals(0, in(T1, own, () -> svcCallMapper.done(row("moozu_svc_call", other), T0, 1L)));
            assertEquals(0, in(T1, own, () -> svcCallMapper.cancel(row("moozu_svc_call", other), T0)));
        }
        assertEquals(1, in(T1, own, () -> svcCallMapper.markTimedOut(T0.plusMinutes(10))), "超时标记只改本店");
        for (long other : others(own)) {
            assertEquals("PENDING", raw("moozu_svc_ticket", row("moozu_svc_ticket", other)).get("status"));
            Map<String, Object> c = raw("moozu_svc_call", row("moozu_svc_call", other));
            assertEquals("PENDING", c.get("status"));
            assertEquals(Boolean.FALSE, c.get("timed_out"));
        }
        assertEquals(1, in(T1, own, () -> svcCallMapper.accept(row("moozu_svc_call", own), T0, 1L)));
        assertEquals(0, in(T1, own, () -> svcCallMapper.accept(row("moozu_svc_call", own), T0, 2L)), "只能接单一次");
        assertEquals(1, in(T1, own, () -> svcCallMapper.done(row("moozu_svc_call", own), T0, 1L)));
    }

    @Test
    void wineCustomMethods() {
        long own = s(T2, 1);
        Long ownId = row("moozu_svc_wine", own);
        assertEquals(ownId, in(T2, own, () -> wineDepositMapper.selectByDepositNo("W0001")).getId());
        assertEquals(List.of(ownId), in(T2, own, () -> wineDepositMapper.selectListByFilter(77L, null, null)).stream()
                .map(WineDepositDO::getId).toList());
        for (long other : others(own)) {
            Long otherId = row("moozu_svc_wine", other);
            assertEquals(0, in(T2, own, () -> wineDepositMapper.take(otherId, 1, DAY)), "跨店取酒");
            assertEquals(0, in(T2, own, () -> wineDepositMapper.extend(otherId, DAY.plusDays(90))));
            assertEquals(0, in(T2, own, () -> wineDepositMapper.expire(otherId, DAY.plusDays(60))));
            assertEquals(3, ((Number) raw("moozu_svc_wine", otherId).get("remaining")).intValue());
        }
        assertEquals(1, in(T2, own, () -> wineDepositMapper.take(ownId, 2, DAY)));
        assertEquals(0, in(T2, own, () -> wineDepositMapper.take(ownId, 2, DAY)), "剩 1 瓶不能取 2 瓶");
        assertEquals(0, in(T2, own, () -> wineDepositMapper.take(ownId, 1, DAY.plusDays(31))), "过期不能取");
        assertEquals(1, in(T2, own, () -> wineDepositMapper.expire(ownId, DAY.plusDays(31))));
        assertEquals(1, in(T2, own, () -> wineDepositMapper.dispose(ownId)));
        assertEquals(WineDepositDO.DISPOSED, raw("moozu_svc_wine", ownId).get("status"));
    }

    /** 线上预订（I1）的手写更新与查询：别的门店 / 品牌的行改不到、查不到；跨门店统计仍只在本租户 */
    @Test
    void onlineReservationCustomMethods() {
        jdbc.update("UPDATE moozu_svc_reservation SET account_id = 77, source = 'MINI_APP', room_auto_assigned = TRUE");
        long own = s(T1, 2);
        Long ownId = row("moozu_svc_reservation", own);
        for (long other : others(own)) {
            Long id = row("moozu_svc_reservation", other);
            assertEquals(0, in(T1, own, () -> reservationMapper.autoAssignRoom(id, 1L)));
            assertEquals(0, in(T1, own, () -> reservationMapper.yieldAutoAssigned(id)));
            assertEquals(0, in(T1, own, () -> reservationMapper.advanceNotice(id, "", "BOOKED", "BOOKED")));
            jdbc.update("UPDATE moozu_svc_reservation SET status = 'NO_SHOW' WHERE id = ?", id);
            assertEquals(0, in(T1, own, () -> reservationMapper.refundLeftDeposit(id)));
            jdbc.update("UPDATE moozu_svc_reservation SET status = 'ARRIVED', deposit_status = 'APPLIED' WHERE id = ?", id);
            assertEquals(0, in(T1, own, () -> reservationMapper.unapplyDeposit(id)));
            jdbc.update("UPDATE moozu_svc_reservation SET status = 'CANCELLED', cancel_type = 'UNPAID', deposit_status = 'NONE' WHERE id = ?", id);
            assertEquals(0, in(T1, own, () -> reservationMapper.setCancelType(id, "STAFF")));
            assertEquals(0, in(T1, own, () -> reservationMapper.reviveUnpaid(id, "WECHAT", "x", T0)));
            jdbc.update("UPDATE moozu_svc_reservation SET status = 'BOOKED', deposit_status = 'PENDING', pay_expires_at_utc = ? WHERE id = ?", T0, id);
            assertEquals(0, in(T1, own, () -> reservationMapper.onlineDepositPaid(id, "WECHAT", "x", T0)));
        }
        assertEquals(0, in(T1, own, () -> reservationMapper.releaseUnpaid(T0.plusMinutes(1))), "别店到期未付的不归本店释放");
        assertEquals(List.of(ownId), in(T1, own, () -> reservationMapper.selectListByAccount(77L)).stream().map(ReservationDO::getId).toList());
        assertEquals(1L, in(T1, own, () -> reservationMapper.selectCountBooked(77L, T0)));
        assertEquals(2, in(T1, own, () -> StoreUtils.executeIgnore(() -> reservationMapper.selectListByAccount(77L))).size(),
                "我的预订跨本品牌两家门店，看不到别的品牌同一账号的");
        assertEquals(2L, in(T1, own, () -> StoreUtils.executeIgnore(() -> reservationMapper.selectCountBooked(77L, T0))));
        assertEquals(0L, in(T1, own, () -> StoreUtils.executeIgnore(() -> reservationMapper.selectCountNoShowSince(77L, T0.minusDays(1)))));
        assertEquals(1, in(T1, own, () -> reservationMapper.selectOnlineBookedBefore(T0.plusDays(1))).size());
        assertEquals(1, in(T1, own, () -> reservationMapper.selectNoticePending(T0)).size());
        assertEquals(1, in(T1, own, () -> reservationMapper.autoAssignRoom(ownId, 301L)));
        assertEquals(1, in(T1, own, () -> reservationMapper.advanceNotice(ownId, "", "BOOKED", "BOOKED")));
        assertEquals(0, in(T1, own, () -> reservationMapper.advanceNotice(ownId, "", "BOOKED", "BOOKED")), "同一步只推进一次");
        assertEquals(0, in(T1, own, () -> reservationMapper.cancel(ownId, T0, "x", ReservationDO.DEPOSIT_NONE)), "已收定金不能当没收过取消");
    }

    @Test
    void reservationCustomMethods() {
        long own = s(T1, 2);
        Long ownId = row("moozu_svc_reservation", own);
        assertEquals(1, in(T1, own, () -> reservationMapper.selectActiveOverlapping(T0, T0.plusHours(1))).size());
        assertEquals(1, in(T1, own, () -> reservationLockMapper.lock()), "每店一行，只锁本店");
        for (long store : rows.get("moozu_svc_reservation_lock").keySet()) {
            long seq = ((Number) raw("moozu_svc_reservation_lock", row("moozu_svc_reservation_lock", store)).get("lock_seq")).longValue();
            assertEquals(store == own ? 1 : 0, seq);
        }
        for (long other : others(own)) {
            Long otherId = row("moozu_svc_reservation", other);
            assertEquals(0, in(T1, own, () -> reservationMapper.cancel(otherId, T0, "x", ReservationDO.DEPOSIT_REFUNDED)));
            assertEquals(0, in(T1, own, () -> reservationMapper.arrive(otherId, ROOM, SESSION, T0)));
            assertEquals(0, in(T1, own, () -> reservationMapper.depositPending(otherId, "ONLINE", "x")));
            assertEquals(0, in(T1, own, () -> reservationMapper.depositPaid(otherId, "CASH", null, T0)));
            assertEquals(0, in(T1, own, () -> reservationMapper.applyDeposit(otherId)));
        }
        assertEquals(1, in(T1, own, () -> reservationMapper.releaseOverdue(T0.plusMinutes(20), true)), "超时释放只改本店");
        Map<String, Object> mine = raw("moozu_svc_reservation", ownId);
        assertEquals(ReservationDO.NO_SHOW, mine.get("status"));
        assertEquals(ReservationDO.DEPOSIT_FORFEITED, mine.get("deposit_status"));
        for (long other : others(own)) {
            assertEquals(ReservationDO.BOOKED, raw("moozu_svc_reservation", row("moozu_svc_reservation", other)).get("status"));
        }
    }

    @Test
    void manualNoShowAndAuditStayInStore() {
        long own = s(T1, 1);
        Long ownId = row("moozu_svc_reservation", own);
        // 审计列表（按预订 / 营业日）只看本店
        assertEquals(List.of(row("moozu_svc_reservation_audit", own)), in(T1, own, () ->
                reservationAuditMapper.selectListByFilter(1L, DAY)).stream().map(ReservationAuditDO::getId).toList());
        assertEquals(1, in(T1, own, () -> reservationAuditMapper.selectListByFilter(null, null)).size());
        for (long other : others(own)) {
            Long otherId = row("moozu_svc_reservation", other);
            assertEquals(0, in(T1, own, () -> reservationMapper.markNoShow(otherId, T0.plusMinutes(20), "x",
                    ReservationDO.DEPOSIT_FORFEITED, true)), "强制标记也改不到别的门店 / 品牌");
            assertEquals(ReservationDO.BOOKED, raw("moozu_svc_reservation", otherId).get("status"));
        }
        // 未过保留时间：不强制改不了；强制可以；只改一次
        assertEquals(0, in(T1, own, () -> reservationMapper.markNoShow(ownId, T0, "x", ReservationDO.DEPOSIT_REFUNDED, false)));
        assertEquals(1, in(T1, own, () -> reservationMapper.markNoShow(ownId, T0, "强制", ReservationDO.DEPOSIT_REFUNDED, true)));
        assertEquals(0, in(T1, own, () -> reservationMapper.markNoShow(ownId, T0, "again", ReservationDO.DEPOSIT_FORFEITED, true)));
        Map<String, Object> mine = raw("moozu_svc_reservation", ownId);
        assertEquals(ReservationDO.NO_SHOW, mine.get("status"));
        assertEquals(ReservationDO.DEPOSIT_REFUNDED, mine.get("deposit_status"));
        // 已过保留时间：不强制也可以（另一家本租户门店的另一行，在它自己的上下文里）
        long own2 = s(T1, 2);
        Long id2 = row("moozu_svc_reservation", own2);
        assertEquals(1, in(T1, own2, () -> reservationMapper.markNoShow(id2, T0.plusMinutes(15), "过时", ReservationDO.DEPOSIT_FORFEITED, false)));
    }

    @Test
    void crossStoreLookupsStayInTenant() {
        // 支付回调：按支付单号跨门店查（StoreUtils.executeIgnore），每家门店的值都一样，只能查到本租户的
        for (long tenant : List.of(T1, T2)) {
            List<Long> rsvStores = TenantUtils.execute(tenant, () -> StoreUtils.executeIgnore(() ->
                    reservationMapper.selectList(ReservationDO::getDepositPaymentRef, "MOCK-SAME"))).stream()
                    .map(ReservationDO::getStoreId).sorted().toList();
            assertEquals(stores.get(tenant), rsvStores, "租户 " + tenant);
        }
        assertThrows(Exception.class, () -> StoreUtils.executeIgnore(() -> reservationMapper.selectList()),
                "没有租户上下文不能查");
    }

    @Test
    void brandNoShowCountSpansStoresButStaysInTenant() {
        // C1：同一全局账号在 T1 两家门店各爽约 1 次（11 店再有 1 次已到店不计），在 T2 爽约 1 次
        long account = 777L;
        int[] seq = {0};
        Map<Long, String[]> plan = Map.of(11L, new String[]{ReservationDO.NO_SHOW, ReservationDO.ARRIVED},
                12L, new String[]{ReservationDO.NO_SHOW}, 21L, new String[]{ReservationDO.NO_SHOW});
        plan.forEach((store, statuses) -> {
            long tenant = store < 20 ? T1 : T2;
            for (String status : statuses) {
                in(tenant, store, () -> {
                    ReservationDO r = reservation();
                    r.setReservationNo("NS" + (++seq[0]));
                    r.setIdempotencyKey("ns-" + seq[0]);
                    r.setDepositPaymentRef(null);
                    r.setAccountId(account);
                    r.setStatus(status);
                    return reservationMapper.insert(r);
                });
            }
        });
        assertEquals(1L, in(T1, 11L, () -> reservationMapper.selectCountByAccountAndStatus(account, ReservationDO.NO_SHOW)));
        assertEquals(2L, in(T1, 11L, () -> StoreUtils.executeIgnore(
                () -> reservationMapper.selectCountByAccountAndStatus(account, ReservationDO.NO_SHOW))), "本品牌两家门店");
        assertEquals(1L, in(T2, 21L, () -> StoreUtils.executeIgnore(
                () -> reservationMapper.selectCountByAccountAndStatus(account, ReservationDO.NO_SHOW))), "别的品牌只算自己的");
    }

    // ========== 品牌级 ==========

    @Test
    void brandLevelTablesIsolatedByTenant() {
        for (String table : tenantRows.keySet()) {
            Long t2Row = tenantRows.get(table).get(T2);
            assertNotNull(raw(table, t2Row), table);
        }
        Long c2 = tenantRows.get("moozu_svc_corp_customer").get(T2);
        Long ch2 = tenantRows.get("moozu_svc_corp_charge").get(T2);
        Long st2 = tenantRows.get("moozu_svc_corp_statement").get(T2);
        TenantUtils.execute(T1, () -> {
            assertEquals(1, svcCategoryMapper.selectList().size());
            assertEquals(1, svcProductMapper.selectList().size());
            assertNull(svcSkuMapper.selectById(tenantRows.get("moozu_svc_sku").get(T2)));
            assertNull(corpCustomerMapper.selectById(c2));
            assertEquals(0, corpCustomerMapper.occupy(c2, 100));
            assertEquals(0, corpCustomerMapper.release(c2, 0));
            assertEquals(0, corpChargeMapper.settle(ch2, 100));
            assertEquals(0, corpChargeMapper.attachStatement(ch2, 1L));
            assertEquals(0, corpStatementMapper.settle(st2, 100));
            assertEquals(0, corpStatementMapper.addCharges(st2, 1, 100, 0));
            assertEquals(tenantRows.get("moozu_svc_corp_repayment").get(T1),
                    corpRepaymentMapper.selectByIdempotencyKey("same-repay").getId(), "同一幂等键只能查到本租户的还款");
            assertEquals(1, corpRepaymentAllocMapper.selectList().size());
            assertEquals(1, corpSignerMapper.selectList().size());
        });
        Map<String, Object> c = raw("moozu_svc_corp_customer", c2);
        assertEquals(0L, ((Number) c.get("used_amount")).longValue());
        assertEquals(0L, ((Number) raw("moozu_svc_corp_charge", ch2).get("settled_amount")).longValue());
        assertNull(raw("moozu_svc_corp_charge", ch2).get("statement_id"));
    }

    // ========== 并发 ==========

    @Test
    void creditOccupyNeverExceedsLimitUnderConcurrency() throws Exception {
        Long customerId = tenantRows.get("moozu_svc_corp_customer").get(T1); // 额度 10000
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                if (TenantUtils.execute(T1, () -> corpCustomerMapper.occupy(customerId, 3000)) == 1) {
                    ok.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(3, ok.get(), "额度 100 元、每笔 30 元：只能成功 3 笔");
        assertEquals(9000L, ((Number) raw("moozu_svc_corp_customer", customerId).get("used_amount")).longValue());
        assertEquals(0, TenantUtils.execute(T1, () -> corpCustomerMapper.release(customerId, 9001)), "不能释放超过已用");
        assertEquals(1, TenantUtils.execute(T1, () -> corpCustomerMapper.release(customerId, 9000)));
    }

    @Test
    void wineTakeNeverOverdrawsUnderConcurrency() throws Exception {
        long store = s(T1, 1);
        WineDepositDO w = wine(5);
        in(T1, store, () -> wineDepositMapper.insert(w));
        int threads = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                if (in(T1, store, () -> wineDepositMapper.take(w.getId(), 1, DAY)) == 1) {
                    ok.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        Map<String, Object> after = raw("moozu_svc_wine", w.getId());
        assertEquals(5, ok.get(), "剩 5 瓶：12 个并发取 1 瓶只成功 5 个");
        assertEquals(0, ((Number) after.get("remaining")).intValue());
        assertEquals(WineDepositDO.TAKEN, after.get("status"));
    }

}
