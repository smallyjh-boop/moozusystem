package cn.iocoder.yudao.module.audit.isolation;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.audit.dal.dataobject.*;
import cn.iocoder.yudao.module.audit.dal.mysql.*;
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
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 防飞单与报表模块跨租户、跨门店交叉测试（H2）：两个租户 × 每个租户两家门店，每张门店级表每家门店一行，且故意用相同的业务键
 * （同一授权码摘要、同一去重键、同一营业日）。覆盖每个 Mapper 的通用 CRUD 和全部自定义方法（含手写 @Update / @Delete）：
 * 在 A 的上下文里查不到、改不到、删不到 B 的数据；插入时 tenant_id / store_id 来自上下文；多门店汇总只在本租户内。
 */
@Import(AuditIsolationDbTestConfiguration.class)
class AuditCrossTenantIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 10, 12, 0);
    static final String DIGEST = "d".repeat(64);
    static final String DEDUP = "POWER_NO_SESSION:POWER_INTERVAL:1";

    @Resource
    private AuthGrantMapper authGrantMapper;
    @Resource
    private SensitiveOpLogMapper sensitiveOpLogMapper;
    @Resource
    private AnomalyEventMapper anomalyEventMapper;
    @Resource
    private StoreDailyReportMapper storeDailyReportMapper;
    @Resource
    private StoreDailyDimMapper storeDailyDimMapper;
    @Resource
    private AiDailyReportMapper aiDailyReportMapper;
    @Resource
    private AiReportUsageMapper aiReportUsageMapper;
    @Resource
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private final Map<Long, List<Long>> stores = Map.of(T1, List.of(11L, 12L), T2, List.of(21L, 22L));
    private final Map<String, Map<Long, Long>> rows = new LinkedHashMap<>();

    private record StoreLevel<T extends StoreBaseDO>(String table, BaseMapperX<T> mapper, Supplier<T> factory,
                                                     Function<T, Long> id, BiConsumer<T, Long> setId) {
    }

    private List<StoreLevel<? extends StoreBaseDO>> levels;

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        levels = List.of(
                new StoreLevel<>("moozu_audit_auth_grant", authGrantMapper, this::grant, AuthGrantDO::getId, AuthGrantDO::setId),
                new StoreLevel<>("moozu_audit_sensitive_op", sensitiveOpLogMapper, this::opLog, SensitiveOpLogDO::getId,
                        SensitiveOpLogDO::setId),
                new StoreLevel<>("moozu_audit_anomaly", anomalyEventMapper, this::anomaly, AnomalyEventDO::getId,
                        AnomalyEventDO::setId),
                new StoreLevel<>("moozu_report_store_daily", storeDailyReportMapper, this::report, StoreDailyReportDO::getId,
                        StoreDailyReportDO::setId),
                new StoreLevel<>("moozu_report_store_daily_dim", storeDailyDimMapper, this::dim, StoreDailyDimDO::getId,
                        StoreDailyDimDO::setId),
                new StoreLevel<>("moozu_report_ai_daily", aiDailyReportMapper, this::ai, AiDailyReportDO::getId,
                        AiDailyReportDO::setId),
                new StoreLevel<>("moozu_report_ai_usage", aiReportUsageMapper, this::aiUsage, AiReportUsageDO::getId,
                        AiReportUsageDO::setId));
        for (long tenant : List.of(T1, T2)) {
            for (long store : stores.get(tenant)) {
                in(tenant, store, () -> {
                    seedStore(store);
                    return null;
                });
            }
        }
    }

    private void seedStore(long store) {
        AuthGrantDO g = grant();
        authGrantMapper.insert(g);
        put("moozu_audit_auth_grant", store, g.getId());
        SensitiveOpLogDO o = opLog();
        sensitiveOpLogMapper.insert(o);
        put("moozu_audit_sensitive_op", store, o.getId());
        AnomalyEventDO a = anomaly();
        anomalyEventMapper.insert(a);
        put("moozu_audit_anomaly", store, a.getId());
        StoreDailyReportDO r = report();
        storeDailyReportMapper.insert(r);
        put("moozu_report_store_daily", store, r.getId());
        StoreDailyDimDO d = dim();
        storeDailyDimMapper.insert(d);
        put("moozu_report_store_daily_dim", store, d.getId());
        AiDailyReportDO ai = ai();
        aiDailyReportMapper.insert(ai);
        put("moozu_report_ai_daily", store, ai.getId());
        AiReportUsageDO u = aiUsage();
        aiReportUsageMapper.insert(u);
        put("moozu_report_ai_usage", store, u.getId());
    }

    // ========== 工厂 ==========

    private AuthGrantDO grant() {
        AuthGrantDO g = new AuthGrantDO();
        g.setGrantType(AuthGrantDO.TYPE_CODE);
        g.setOpTypes("DISCOUNT");
        g.setMaxAmount(10000L);
        g.setCodeDigest(DIGEST); // 每家门店同一摘要：只能靠 tenant_id / store_id 区分
        g.setStatus(AuthGrantDO.ACTIVE);
        g.setIssuerUserId(1L);
        g.setBusinessDate(DAY);
        g.setCreatedAtUtc(T0);
        g.setExpiresAtUtc(T0.plusMinutes(5));
        return g;
    }

    private SensitiveOpLogDO opLog() {
        SensitiveOpLogDO o = new SensitiveOpLogDO();
        o.setBusinessDate(DAY);
        o.setOccurredAtUtc(T0);
        o.setOpType("DISCOUNT");
        o.setAmount(100L);
        o.setAuthMethod(SensitiveOpLogDO.METHOD_CODE);
        o.setGrantId(1L);
        o.setResult(SensitiveOpLogDO.ALLOWED);
        return o;
    }

    private AnomalyEventDO anomaly() {
        AnomalyEventDO a = new AnomalyEventDO();
        a.setBusinessDate(DAY);
        a.setAnomalyType(AnomalyEventDO.POWER_NO_SESSION);
        a.setLevel(AnomalyEventDO.MEDIUM);
        a.setDedupKey(DEDUP);
        a.setTitle("通电无会话");
        a.setAmount(0L);
        a.setMinutes(10L);
        a.setStatus(AnomalyEventDO.OPEN);
        a.setDetectedAtUtc(T0);
        a.setLastDetectedAtUtc(T0);
        return a;
    }

    private StoreDailyReportDO report() {
        StoreDailyReportDO r = new StoreDailyReportDO();
        r.setBusinessDate(DAY);
        r.setCurrency("CNY");
        r.setRevenue(1000L);
        r.setDayStartUtc(T0);
        r.setDayEndUtc(T0.plusDays(1));
        r.setGeneration(1);
        r.setGeneratedAtUtc(T0);
        return r;
    }

    private StoreDailyDimDO dim() {
        StoreDailyDimDO d = new StoreDailyDimDO();
        d.setBusinessDate(DAY);
        d.setDimType(StoreDailyDimDO.PAY_METHOD);
        d.setDimCode("CASH");
        d.setAmount(1000L);
        d.setQty(1);
        d.setMinutes(0L);
        d.setExtraAmount(0L);
        d.setRatioBps(0);
        return d;
    }

    private AiDailyReportDO ai() {
        AiDailyReportDO a = new AiDailyReportDO();
        a.setBusinessDate(DAY);
        a.setGenerator("TEMPLATE");
        a.setTitle("日报");
        a.setContent("正文");
        a.setContentHash("h".repeat(64));
        a.setGeneratedAtUtc(T0);
        a.setPushStatus(AiDailyReportDO.PUSH_PENDING);
        a.setPushCount(0);
        return a;
    }

    private AiReportUsageDO aiUsage() {
        AiReportUsageDO u = new AiReportUsageDO();
        u.setBusinessDate(DAY);
        u.setGenerationMode(AiDailyReportDO.MODE_LLM_FALLBACK);
        u.setApiCalled(1);
        u.setInputTokens(100L);
        u.setOutputTokens(20L);
        u.setCacheReadTokens(0L);
        u.setCacheCreationTokens(0L);
        u.setFallbackReason("数字校验不过");
        u.setCreatedAtUtc(T0);
        return u;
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
        return rows.get("moozu_audit_auth_grant").keySet().stream().filter(s -> s != own).toList();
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
        }
        for (long other : others(own)) {
            Map<String, Object> before = raw(table, row(table, other));
            T update = level.factory().get();
            level.setId().accept(update, row(table, other));
            assertEquals(0, in(T1, own, () -> level.mapper().updateById(update)), table + " 跨店 updateById");
            assertEquals(before, raw(table, row(table, other)), table);
        }
        assertEquals(1, in(T1, own, () -> level.mapper().update(new UpdateWrapper<T>().set("creator", "hacked").in("id", allIds(table)))), table);
        for (long other : others(own)) {
            assertEquals(0, in(T1, own, () -> level.mapper().deleteById(row(table, other))), table + " 跨店 deleteById");
            assertFalse(deleted(raw(table, row(table, other))), table);
        }
        T entity = level.factory().get();
        entity.setStoreId(s(T2, 2));
        in(T1, s(T1, 2), () -> level.mapper().insert(entity));
        Map<String, Object> inserted = raw(table, level.id().apply(entity));
        assertEquals(s(T1, 2), ((Number) inserted.get("store_id")).longValue(), table + " store_id 必须来自上下文");
        assertEquals(T1, ((Number) inserted.get("tenant_id")).longValue(), table + " tenant_id 必须来自上下文");
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> level.mapper().selectList()), table);
    }

    // ========== 授权码：手写 @Update 只动本店 ==========

    @Test
    void grantCustomMethods() {
        long own = s(T2, 1);
        Long ownId = row("moozu_audit_auth_grant", own);
        assertEquals(ownId, in(T2, own, () -> authGrantMapper.selectByDigest(DIGEST)).getId(), "同一摘要只拿到本店的");
        assertEquals(1, in(T2, own, () -> authGrantMapper.selectListByBusinessDate(DAY)).size());
        assertEquals(1, in(T2, own, () -> authGrantMapper.selectListByStatus(AuthGrantDO.TYPE_CODE, AuthGrantDO.ACTIVE)).size());
        for (long other : others(own)) {
            Long otherId = row("moozu_audit_auth_grant", other);
            assertEquals(0, in(T2, own, () -> authGrantMapper.consume(otherId, AuthGrantDO.ACTIVE, T0, 9L, "DISCOUNT", 1, null, null)),
                    "跨店使用授权码");
            assertEquals(0, in(T2, own, () -> authGrantMapper.revoke(otherId)));
            assertEquals(AuthGrantDO.ACTIVE, raw("moozu_audit_auth_grant", otherId).get("status"));
        }
        // 过期标记只动本店
        assertEquals(1, in(T2, own, () -> authGrantMapper.expireStale(T0.plusHours(1))));
        for (long other : others(own)) {
            assertEquals(AuthGrantDO.ACTIVE, raw("moozu_audit_auth_grant", row("moozu_audit_auth_grant", other)).get("status"));
        }
        // 使用：只能一次
        long store2 = s(T1, 2);
        Long id2 = row("moozu_audit_auth_grant", store2);
        assertEquals(1, in(T1, store2, () -> authGrantMapper.consume(id2, AuthGrantDO.ACTIVE, T0, 9L, "DISCOUNT", 100, "SESSION", 5L)));
        assertEquals(0, in(T1, store2, () -> authGrantMapper.consume(id2, AuthGrantDO.ACTIVE, T0, 9L, "DISCOUNT", 100, "SESSION", 5L)));
        assertEquals(AuthGrantDO.USED, raw("moozu_audit_auth_grant", id2).get("status"));
        // 远程审批：只审本店
        AuthGrantDO remote = grant();
        remote.setGrantType(AuthGrantDO.TYPE_REMOTE);
        remote.setCodeDigest(null);
        remote.setStatus(AuthGrantDO.PENDING);
        in(T1, s(T1, 1), () -> authGrantMapper.insert(remote));
        assertEquals(0, in(T2, s(T2, 2), () -> authGrantMapper.decide(remote.getId(), AuthGrantDO.APPROVED, 2L, T0, T0.plusMinutes(9), 1, null)));
        assertEquals(0, in(T1, s(T1, 2), () -> authGrantMapper.decide(remote.getId(), AuthGrantDO.APPROVED, 2L, T0, T0.plusMinutes(9), 1, null)));
        assertEquals(1, in(T1, s(T1, 1), () -> authGrantMapper.decide(remote.getId(), AuthGrantDO.APPROVED, 2L, T0, T0.plusMinutes(9), 1, null)));
    }

    // ========== 异常事件、审计 ==========

    @Test
    void anomalyAndOpLogCustomMethods() {
        long own = s(T1, 1);
        Long ownId = row("moozu_audit_anomaly", own);
        assertEquals(ownId, in(T1, own, () -> anomalyEventMapper.selectByDedupKey(DEDUP)).getId());
        assertEquals(1, in(T1, own, () -> anomalyEventMapper.selectListByBusinessDate(DAY, null, null)).size());
        assertEquals(1, in(T1, own, () -> sensitiveOpLogMapper.selectListByBusinessDate(DAY)).size());
        assertEquals(1, in(T1, own, () -> sensitiveOpLogMapper.selectListByGrantId(1L)).size());
        for (long other : others(own)) {
            Long otherId = row("moozu_audit_anomaly", other);
            Map<String, Object> before = raw("moozu_audit_anomaly", otherId);
            assertEquals(0, in(T1, own, () -> anomalyEventMapper.refresh(otherId, "HIGH", "x", "{}", 1, 1, T0)));
            assertEquals(0, in(T1, own, () -> anomalyEventMapper.handle(otherId, AnomalyEventDO.CONFIRMED, 1L, T0, "x")));
            assertEquals(before, raw("moozu_audit_anomaly", otherId), "跨店异常事件不能被改");
        }
        assertEquals(1, in(T1, own, () -> anomalyEventMapper.handle(ownId, AnomalyEventDO.CONFIRMED, 1L, T0, "确认")));
        assertEquals(AnomalyEventDO.CONFIRMED, raw("moozu_audit_anomaly", ownId).get("status"));
    }

    // ========== 日报：物理删除只删本店；多门店汇总只在本租户 ==========

    @Test
    void reportCustomMethods() {
        long own = s(T2, 2);
        assertEquals(row("moozu_report_store_daily", own), in(T2, own, () -> storeDailyReportMapper.selectByBusinessDate(DAY)).getId());
        assertEquals(1, in(T2, own, () -> storeDailyReportMapper.selectListByRange(DAY, DAY)).size());
        assertEquals(row("moozu_report_ai_daily", own), in(T2, own, () -> aiDailyReportMapper.selectByBusinessDate(DAY)).getId());
        assertEquals(1, in(T2, own, () -> aiDailyReportMapper.selectListByRange(DAY, DAY)).size());
        assertEquals(1, in(T2, own, () -> storeDailyDimMapper.selectListByBusinessDate(DAY, null)).size());
        // 重跑删除维度：只删本店本日
        assertEquals(1, in(T2, own, () -> storeDailyDimMapper.deleteByBusinessDate(DAY)));
        assertNull(raw("moozu_report_store_daily_dim", row("moozu_report_store_daily_dim", own)));
        for (long other : rows.get("moozu_report_store_daily_dim").keySet()) {
            if (other != own) {
                assertNotNull(raw("moozu_report_store_daily_dim", row("moozu_report_store_daily_dim", other)), "门店 " + other);
            }
        }
        // 多门店汇总：executeIgnore 下按门店编号过滤；即便传入别的租户的门店编号也查不到
        for (long tenant : List.of(T1, T2)) {
            long other = tenant == T1 ? T2 : T1;
            List<Long> ask = new ArrayList<>(stores.get(tenant));
            ask.addAll(stores.get(other));
            List<StoreDailyReportDO> got = TenantUtils.execute(tenant, () -> StoreUtils.executeIgnore(
                    () -> storeDailyReportMapper.selectListByStoresAndRange(ask, DAY, DAY)));
            assertEquals(new HashSet<>(stores.get(tenant)), got.stream().map(StoreDailyReportDO::getStoreId)
                    .collect(java.util.stream.Collectors.toSet()), "租户 " + tenant);
            List<StoreDailyReportDO> one = TenantUtils.execute(tenant, () -> StoreUtils.executeIgnore(
                    () -> storeDailyReportMapper.selectListByStoresAndRange(List.of(s(tenant, 1)), DAY, DAY)));
            assertEquals(List.of(s(tenant, 1)), one.stream().map(StoreDailyReportDO::getStoreId).toList());
        }
        // 不忽略门店时，传别的门店编号也只能看到本店
        assertTrue(in(T1, s(T1, 1), () -> storeDailyReportMapper.selectListByStoresAndRange(List.of(s(T1, 2)), DAY, DAY)).isEmpty());
    }

}
