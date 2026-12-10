package cn.iocoder.yudao.module.clock.isolation;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.clock.dal.dataobject.*;
import cn.iocoder.yudao.module.clock.dal.mysql.*;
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
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 钟房模块跨租户、跨门店交叉测试（H2）：两个租户 × 每个租户两家门店，每张门店级表每家门店一行，且故意用相同的业务键
 * （同一技师编号、同一会话编号、同一幂等键）。覆盖每个 Mapper 的通用 CRUD 和全部自定义方法（含手写 @Update）：
 * 在 A 的上下文里查不到、改不到、删不到 B 的数据；插入时 tenant_id / store_id 来自上下文。
 */
@Import(ClockIsolationDbTestConfiguration.class)
class ClockCrossTenantIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    /** 每家门店都用同一个技师编号、会话编号（只靠 store_id 区分） */
    static final long TECH = 500L;
    static final long SESSION = 900L;
    static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 10, 12, 0);

    @Resource
    private ClockQueueMapper queueMapper;
    @Resource
    private RotationMapper rotationMapper;
    @Resource
    private ClockOrderMapper orderMapper;
    @Resource
    private ClockExtensionMapper extensionMapper;
    @Resource
    private ClockCommissionMapper commissionMapper;
    @Resource
    private ClockAuditMapper auditMapper;
    @Resource
    private ServiceItemMapper itemMapper;
    @Resource
    private TechnicianMapper technicianMapper;
    @Resource
    private TechnicianSkillMapper skillMapper;
    @Resource
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    /** tenant → [store1, store2]（门店编号直接用数字，拦截器只看上下文） */
    private final Map<Long, List<Long>> stores = Map.of(T1, List.of(11L, 12L), T2, List.of(21L, 22L));
    /** 表 → 门店 → 行 id */
    private final Map<String, Map<Long, Long>> rows = new LinkedHashMap<>();
    /** 品牌级表 → 租户 → 行 id */
    private final Map<String, Map<Long, Long>> tenantRows = new LinkedHashMap<>();

    private record StoreLevel<T extends StoreBaseDO>(String table, BaseMapperX<T> mapper, Supplier<T> factory,
                                                     Function<T, Long> id, java.util.function.BiConsumer<T, Long> setId) {
    }

    private List<StoreLevel<? extends StoreBaseDO>> levels;

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        levels = List.of(
                new StoreLevel<>("moozu_clock_queue", queueMapper, this::queue, ClockQueueDO::getId, ClockQueueDO::setId),
                new StoreLevel<>("moozu_clock_rotation", rotationMapper, this::rotation, RotationDO::getId, RotationDO::setId),
                new StoreLevel<>("moozu_clock_order", orderMapper, this::order, ClockOrderDO::getId, ClockOrderDO::setId),
                new StoreLevel<>("moozu_clock_extension", extensionMapper, () -> extension(0L, "x"), ClockExtensionDO::getId,
                        ClockExtensionDO::setId),
                new StoreLevel<>("moozu_clock_commission", commissionMapper, () -> commission(0L), ClockCommissionDO::getId,
                        ClockCommissionDO::setId),
                new StoreLevel<>("moozu_clock_audit", auditMapper, () -> audit(0L), ClockAuditDO::getId, ClockAuditDO::setId));
        for (long tenant : List.of(T1, T2)) {
            TenantUtils.execute(tenant, () -> {
                ServiceItemDO item = new ServiceItemDO();
                item.setCode("FOOT60"); // 两个租户同一编码
                item.setName("足疗 60 分钟");
                item.setCategory("FOOT");
                item.setDurationMinutes(60);
                item.setPrice(19800L);
                item.setCurrency("CNY");
                item.setStatus(0);
                item.setSort(0);
                itemMapper.insert(item);
                tenantRows.computeIfAbsent("moozu_clock_service_item", k -> new HashMap<>()).put(tenant, item.getId());
                TechnicianDO tech = new TechnicianDO();
                tech.setUserId(100L); // 两个租户同一用户编号
                tech.setTechNo("007");
                tech.setName("七号");
                tech.setLevel("SENIOR");
                tech.setStatus(0);
                technicianMapper.insert(tech);
                tenantRows.computeIfAbsent("moozu_clock_technician", k -> new HashMap<>()).put(tenant, tech.getId());
                TechnicianSkillDO skill = new TechnicianSkillDO();
                skill.setTechnicianId(TECH);
                skill.setItemId(1L);
                skillMapper.insert(skill);
                tenantRows.computeIfAbsent("moozu_clock_technician_skill", k -> new HashMap<>()).put(tenant, skill.getId());
                for (int i = 0; i < 2; i++) {
                    long store = stores.get(tenant).get(i);
                    int index = i;
                    StoreUtils.execute(store, () -> seedStore(store, index));
                }
            });
        }
    }

    private void seedStore(long store, int index) {
        ClockQueueDO q = queue();
        queueMapper.insert(q);
        put("moozu_clock_queue", store, q.getId());
        RotationDO r = rotation();
        rotationMapper.insert(r);
        put("moozu_clock_rotation", store, r.getId());
        ClockOrderDO o = order();
        orderMapper.insert(o);
        put("moozu_clock_order", store, o.getId());
        // 令牌摘要：同一租户内两家门店不同；两个租户的第 1 家门店相同（验证跨门店查询仍受租户隔离）
        ClockExtensionDO e = extension(o.getId(), "h" + index);
        extensionMapper.insert(e);
        put("moozu_clock_extension", store, e.getId());
        ClockCommissionDO c = commission(o.getId());
        commissionMapper.insert(c);
        put("moozu_clock_commission", store, c.getId());
        ClockAuditDO a = audit(o.getId());
        auditMapper.insert(a);
        put("moozu_clock_audit", store, a.getId());
    }

    // ========== 工厂 ==========

    private ClockQueueDO queue() {
        ClockQueueDO q = new ClockQueueDO();
        q.setDispatchSeq(0L);
        return q;
    }

    private RotationDO rotation() {
        RotationDO r = new RotationDO();
        r.setTechnicianId(TECH);
        r.setWorkStatus(RotationDO.IDLE);
        r.setQueueAtUtc(T0);
        r.setCheckedInAtUtc(T0);
        return r;
    }

    private ClockOrderDO order() {
        ClockOrderDO o = new ClockOrderDO();
        o.setSessionId(SESSION);
        o.setRoomId(1L);
        o.setSeatId(1L);
        o.setTechnicianId(TECH);
        o.setItemId(1L);
        o.setItemName("足疗");
        o.setItemPrice(19800L);
        o.setCurrency("CNY");
        o.setDurationMinutes(60);
        o.setDispatchType(ClockOrderDO.ROTATION);
        o.setStatus(ClockOrderDO.DISPATCHED);
        o.setExtensionUnits(0);
        o.setBusinessDate(DAY);
        o.setDispatchedAtUtc(T0);
        o.setSlotStartUtc(T0);
        o.setIdempotencyKey("same-key");
        return o;
    }

    private ClockExtensionDO extension(Long orderId, String hashSeed) {
        ClockExtensionDO e = new ClockExtensionDO();
        e.setOrderId(orderId);
        e.setUnits(1);
        e.setMinutes(60);
        e.setAmount(19800L);
        e.setStatus(ClockExtensionDO.PENDING);
        e.setTokenHash(String.format("%-64s", hashSeed).replace(' ', '0'));
        e.setRequestedAtUtc(T0);
        e.setExpiresAtUtc(T0.plusMinutes(10));
        e.setIdempotencyKey("ext-key");
        return e;
    }

    private ClockCommissionDO commission(Long orderId) {
        ClockCommissionDO c = new ClockCommissionDO();
        c.setOrderId(orderId);
        c.setTechnicianId(TECH);
        c.setItemId(1L);
        c.setBusinessDate(DAY);
        c.setRequested(false);
        c.setTechnicianLevel("SENIOR");
        c.setItemAmount(19800L);
        c.setCommissionAmount(5940L);
        c.setCurrency("CNY");
        return c;
    }

    private ClockAuditDO audit(Long orderId) {
        ClockAuditDO a = new ClockAuditDO();
        a.setOrderId(orderId);
        a.setTechnicianId(TECH);
        a.setEventType(ClockAuditDO.EXTENSION_REQUESTED);
        a.setBusinessDate(DAY);
        a.setOccurredAtUtc(T0);
        return a;
    }

    // ========== 工具 ==========

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private void put(String table, long store, Long id) {
        rows.computeIfAbsent(table, k -> new LinkedHashMap<>()).put(store, id);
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
        List<Map<String, Object>> list = jdbc.queryForList("SELECT * FROM " + table + " WHERE id = ?", id);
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
        return rows.get("moozu_clock_order").keySet().stream().filter(s -> s != own).toList();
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
        // 查
        List<T> list = in(T1, own, () -> level.mapper().selectList());
        assertEquals(List.of(ownId), list.stream().map(level.id()).toList(), table);
        assertEquals(List.of(ownId), in(T1, own, () -> level.mapper().selectByIds(allIds(table))).stream().map(level.id()).toList(), table);
        assertEquals(List.of(ownId), in(T1, own, () -> level.mapper().selectList(new QueryWrapper<T>().in("id", allIds(table))
                .or().eq("store_id", s(T2, 1)))).stream().map(level.id()).toList(), table + "：手写 store_id / OR 条件不能越过上下文");
        for (long other : others(own)) {
            assertNull(in(T1, own, () -> level.mapper().selectById(row(table, other))), table + " 跨店 selectById");
        }
        // 改
        for (long other : others(own)) {
            Map<String, Object> before = raw(table, row(table, other));
            T update = level.factory().get();
            level.setId().accept(update, row(table, other));
            assertEquals(0, in(T1, own, () -> level.mapper().updateById(update)), table + " 跨店 updateById");
            assertEquals(before, raw(table, row(table, other)), table);
        }
        assertEquals(1, in(T1, own, () -> level.mapper().update(new UpdateWrapper<T>().set("creator", "hacked").in("id", allIds(table)))), table);
        // 删
        for (long other : others(own)) {
            assertEquals(0, in(T1, own, () -> level.mapper().deleteById(row(table, other))), table + " 跨店 deleteById");
            assertFalse(deleted(raw(table, row(table, other))), table);
        }
        // 插：tenant_id / store_id 来自上下文
        T entity = level.factory().get();
        entity.setStoreId(s(T2, 2));
        in(T1, s(T1, 2), () -> level.mapper().insert(entity));
        Map<String, Object> inserted = raw(table, level.id().apply(entity));
        assertEquals(s(T1, 2), ((Number) inserted.get("store_id")).longValue(), table + " store_id 必须来自上下文");
        assertEquals(T1, ((Number) inserted.get("tenant_id")).longValue(), table + " tenant_id 必须来自上下文");
        // 缺门店上下文：报错而不是查全租户
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> level.mapper().selectList()), table);
    }

    // ========== 门店级：自定义方法（含手写 SQL） ==========

    @Test
    void queueLockOnlyTouchesCurrentStore() {
        long own = s(T1, 1);
        assertEquals(1, in(T1, own, () -> queueMapper.lock()), "每店一行，只锁本店");
        for (long store : rows.get("moozu_clock_queue").keySet()) {
            long seq = ((Number) raw("moozu_clock_queue", row("moozu_clock_queue", store)).get("dispatch_seq")).longValue();
            assertEquals(store == own ? 1 : 0, seq, "门店 " + store);
        }
        assertEquals(row("moozu_clock_queue", own), in(T1, own, () -> queueMapper.selectForStore()).getId());
    }

    @Test
    void rotationCustomMethods() {
        long own = s(T1, 1);
        assertEquals(row("moozu_clock_rotation", own), in(T1, own, () -> rotationMapper.selectByTechnicianId(TECH)).getId(),
                "每家门店都有同一技师，只能拿到本店的");
        assertEquals(1, in(T1, own, () -> rotationMapper.selectListByStatus(RotationDO.IDLE)).size());
        for (long other : others(own)) {
            Long otherId = row("moozu_clock_rotation", other);
            assertEquals(0, in(T1, own, () -> rotationMapper.markBusy(otherId, 1L)), "跨店 markBusy");
            assertEquals(0, in(T1, own, () -> rotationMapper.changeStatus(otherId, RotationDO.IDLE, RotationDO.OFF, T0, null)));
            assertEquals(RotationDO.IDLE, raw("moozu_clock_rotation", otherId).get("work_status"));
        }
        Long ownId = row("moozu_clock_rotation", own);
        assertEquals(1, in(T1, own, () -> rotationMapper.markBusy(ownId, 77L)));
        assertEquals(0, in(T1, own, () -> rotationMapper.markBusy(ownId, 78L)), "已经上钟中不能再派");
        for (long other : others(own)) {
            assertEquals(0, in(T1, own, () -> rotationMapper.release(row("moozu_clock_rotation", other), 77L, T0, T0)));
        }
        assertEquals(1, in(T1, own, () -> rotationMapper.release(ownId, 77L, T0.plusHours(1), T0.plusHours(1))));
    }

    @Test
    void orderPageOnlySeesCurrentStore() {
        cn.iocoder.yudao.framework.common.pojo.PageParam page = new cn.iocoder.yudao.framework.common.pojo.PageParam();
        for (long tenant : List.of(T1, T2)) {
            for (long own : stores.get(tenant)) {
                Long ownId = row("moozu_clock_order", own);
                // 每家门店的钟单用相同的营业日 / 技师 / 状态：只靠门店与租户区分
                var all = in(tenant, own, () -> orderMapper.selectPage(page, DAY, DAY, TECH, ClockOrderDO.ACTIVE, null));
                assertEquals(1L, all.getTotal(), "门店 " + own);
                assertEquals(ownId, all.getList().get(0).getId());
                assertEquals(1L, in(tenant, own, () -> orderMapper.selectPage(page, null, null, null, null, null)).getTotal());
                // 条件不匹配：查不到
                assertEquals(0L, in(tenant, own, () -> orderMapper.selectPage(page, DAY.plusDays(1), null, null, null, null)).getTotal());
                assertEquals(0L, in(tenant, own, () -> orderMapper.selectPage(page, null, null, TECH + 1, null, null)).getTotal());
                assertEquals(0L, in(tenant, own, () -> orderMapper.selectPage(page, null, null, null,
                        List.of(ClockOrderDO.FINISHED), null)).getTotal());
            }
        }
        // 别的品牌带上本品牌门店编号：只看得到自己租户在该门店编号下的数据（这里没有）
        assertEquals(0L, in(T2, s(T1, 1), () -> orderMapper.selectPage(page, null, null, null, null, null)).getTotal());
    }

    @Test
    void orderCustomMethods() {
        long own = s(T2, 2);
        Long ownId = row("moozu_clock_order", own);
        assertEquals(ownId, in(T2, own, () -> orderMapper.selectByIdempotencyKey("same-key")).getId());
        assertEquals(List.of(ownId), in(T2, own, () -> orderMapper.selectListBySessionIds(List.of(SESSION))).stream().map(ClockOrderDO::getId).toList());
        assertEquals(List.of(ownId), in(T2, own, () -> orderMapper.selectActiveListBySessionIds(List.of(SESSION))).stream().map(ClockOrderDO::getId).toList());
        assertEquals(1, in(T2, own, () -> orderMapper.selectActiveList()).size());
        assertEquals(ownId, in(T2, own, () -> orderMapper.selectActiveByTechnicianId(TECH)).getId());
        assertEquals(1, in(T2, own, () -> orderMapper.selectNotCancelledByBusinessDate(DAY)).size());
        for (long other : others(own)) {
            Long otherId = row("moozu_clock_order", other);
            Map<String, Object> before = raw("moozu_clock_order", otherId);
            assertEquals(0, in(T2, own, () -> orderMapper.start(otherId, T0, T0.plusHours(1))));
            assertEquals(0, in(T2, own, () -> orderMapper.addExtensionUnits(otherId, 1)));
            assertEquals(0, in(T2, own, () -> orderMapper.setPlannedEnd(otherId, T0)));
            assertEquals(0, in(T2, own, () -> orderMapper.cancel(otherId, ClockOrderDO.DISPATCHED, T0, "x", 1L)));
            assertEquals(before, raw("moozu_clock_order", otherId), "跨店钟单不能被改");
        }
        assertEquals(1, in(T2, own, () -> orderMapper.start(ownId, T0, T0.plusHours(1))));
        assertEquals(1, in(T2, own, () -> orderMapper.addExtensionUnits(ownId, 1)));
        assertEquals(1, in(T2, own, () -> orderMapper.finish(ownId, T0.plusHours(2))));
        assertEquals(1, in(T2, own, () -> orderMapper.setBilling(ownId, 120, 2, 39600L, 5L, 1L)));
        for (long other : others(own)) {
            assertEquals(0, in(T2, own, () -> orderMapper.finish(row("moozu_clock_order", other), T0)));
            assertEquals(0, in(T2, own, () -> orderMapper.setBilling(row("moozu_clock_order", other), 1, 1, 1L, 1L, 1L)));
            assertEquals(ClockOrderDO.DISPATCHED, raw("moozu_clock_order", row("moozu_clock_order", other)).get("status"));
        }
    }

    @Test
    void extensionCustomMethods() {
        long own = s(T1, 2);
        Long ownId = row("moozu_clock_extension", own);
        assertEquals(ownId, in(T1, own, () -> extensionMapper.selectByIdempotencyKey("ext-key")).getId());
        assertEquals(List.of(ownId), in(T1, own, () -> extensionMapper.selectPendingListByOrderId(row("moozu_clock_order", own)))
                .stream().map(ClockExtensionDO::getId).toList());
        assertTrue(in(T1, own, () -> extensionMapper.selectListByOrderId(row("moozu_clock_order", s(T1, 1)))).isEmpty());
        for (long other : others(own)) {
            Long otherId = row("moozu_clock_extension", other);
            assertEquals(0, in(T1, own, () -> extensionMapper.resolve(otherId, ClockExtensionDO.CONFIRMED, T0, "QR")));
            assertEquals(ClockExtensionDO.PENDING, raw("moozu_clock_extension", otherId).get("status"));
        }
        assertEquals(1, in(T1, own, () -> extensionMapper.resolve(ownId, ClockExtensionDO.CONFIRMED, T0, "QR")));
        assertEquals(0, in(T1, own, () -> extensionMapper.resolve(ownId, ClockExtensionDO.EXPIRED, T0, null)), "只能处理一次");
    }

    @Test
    void tokenLookupAcrossStoresStaysInTenant() {
        // 顾客扫码：按令牌摘要跨门店查（StoreUtils.executeIgnore），两个租户的第 1 家门店摘要相同
        String hash = (String) raw("moozu_clock_extension", row("moozu_clock_extension", s(T1, 1))).get("token_hash");
        assertEquals(hash, raw("moozu_clock_extension", row("moozu_clock_extension", s(T2, 1))).get("token_hash"));
        for (long tenant : List.of(T1, T2)) {
            ClockExtensionDO found = TenantUtils.execute(tenant,
                    () -> StoreUtils.executeIgnore(() -> extensionMapper.selectByTokenHashAcrossStores(hash.trim())));
            assertNotNull(found);
            assertEquals(row("moozu_clock_extension", s(tenant, 1)), found.getId(), "只能拿到本租户的");
            assertEquals(s(tenant, 1), found.getStoreId());
        }
        // 不忽略门店时，在别的门店上下文里查不到
        assertNull(in(T1, s(T1, 2), () -> extensionMapper.selectByTokenHashAcrossStores(hash.trim())));
    }

    @Test
    void commissionAndAuditCustomMethods() {
        long own = s(T2, 1);
        assertEquals(row("moozu_clock_commission", own), in(T2, own, () -> commissionMapper.selectByOrderId(row("moozu_clock_order", own))).getId());
        assertNull(in(T2, own, () -> commissionMapper.selectByOrderId(row("moozu_clock_order", s(T1, 1)))));
        assertEquals(1, in(T2, own, () -> commissionMapper.selectListByTechnician(TECH, DAY, DAY)).size());
        assertEquals(1, in(T2, own, () -> commissionMapper.selectListByBusinessDate(DAY)).size());
        assertEquals(1, in(T2, own, () -> auditMapper.selectListByBusinessDate(DAY)).size());
        assertTrue(in(T2, own, () -> auditMapper.selectListByOrderId(row("moozu_clock_order", s(T2, 2)))).isEmpty());
    }

    // ========== 品牌级 ==========

    @Test
    void brandLevelMappersSeeOnlyCurrentTenant() {
        for (long tenant : List.of(T1, T2)) {
            long other = tenant == T1 ? T2 : T1;
            assertEquals(tenantRows.get("moozu_clock_service_item").get(tenant),
                    TenantUtils.execute(tenant, () -> itemMapper.selectByCode("FOOT60")).getId(), "两个租户同一编码");
            assertEquals(1, TenantUtils.execute(tenant, () -> itemMapper.selectListOrdered()).size());
            assertEquals(tenantRows.get("moozu_clock_technician").get(tenant),
                    TenantUtils.execute(tenant, () -> technicianMapper.selectByUserId(100L)).getId());
            assertEquals(tenantRows.get("moozu_clock_technician").get(tenant),
                    TenantUtils.execute(tenant, () -> technicianMapper.selectByTechNo("007")).getId());
            assertNull(TenantUtils.execute(tenant, () -> technicianMapper.selectById(tenantRows.get("moozu_clock_technician").get(other))));
            assertEquals(1, TenantUtils.execute(tenant, () -> skillMapper.selectListByTechnicianIds(List.of(TECH))).size());
            assertTrue(TenantUtils.execute(tenant, () -> skillMapper.exists(TECH, 1L)));
            // 门店上下文不影响品牌级表
            assertEquals(1, in(tenant, s(tenant, 1), () -> itemMapper.selectListOrdered()).size());
        }
        // 删除技能只删本租户
        assertEquals(1, TenantUtils.execute(T1, () -> skillMapper.deleteByTechnicianId(TECH)));
        assertFalse(TenantUtils.execute(T1, () -> skillMapper.exists(TECH, 1L)));
        assertTrue(TenantUtils.execute(T2, () -> skillMapper.exists(TECH, 1L)));
        // 跨租户改不到
        ServiceItemDO update = new ServiceItemDO();
        update.setId(tenantRows.get("moozu_clock_service_item").get(T2));
        update.setName("hacked");
        assertEquals(0, TenantUtils.execute(T1, () -> itemMapper.updateById(update)));
        assertNotEquals("hacked", raw("moozu_clock_service_item", update.getId()).get("name"));
        Set<Long> t1Items = TenantUtils.execute(T1, () -> itemMapper.selectList()).stream().map(ServiceItemDO::getId)
                .collect(Collectors.toSet());
        assertEquals(Set.of(tenantRows.get("moozu_clock_service_item").get(T1)), t1Items);
    }

}
