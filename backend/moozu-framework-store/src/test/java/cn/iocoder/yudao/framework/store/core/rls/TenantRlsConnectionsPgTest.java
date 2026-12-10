package cn.iocoder.yudao.framework.store.core.rls;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import com.alibaba.druid.pool.DruidDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 PostgreSQL 上验证：RLS 会话变量不会因连接池复用而泄漏。
 * 需要环境变量 MOOZU_PG_URL、MOOZU_PG_USER / MOOZU_PG_PASSWORD（应用角色 moozu_app）、
 * MOOZU_PG_PLATFORM_USER / MOOZU_PG_PLATFORM_PASSWORD（平台角色 moozu_platform，platform_all 策略放行）。
 * 库已由 Flyway 迁移到最新（V2.4.2 对 moozu 租户表开启 RLS），且 moozu_legal_entity 里至少有两个租户的数据
 * （本地跑过端到端验收即可；CI 里由测试自己用平台角色插入）。
 */
@EnabledIfEnvironmentVariable(named = "MOOZU_PG_URL", matches = ".+")
class TenantRlsConnectionsPgTest {

    private static DruidDataSource pool;          // 应用角色，maxActive 很小，强制复用物理连接
    private static Map<Long, Long> expected;      // 平台角色（BYPASSRLS）看到的每租户行数
    private static List<Long> TENANTS;

    @BeforeAll
    static void init() throws Exception {
        pool = newPool(System.getenv("MOOZU_PG_USER"), System.getenv("MOOZU_PG_PASSWORD"), 2);
        expected = new HashMap<>();
        // 数据不足两个租户时（如 CI 新库），用平台角色补两行测试数据
        try (Connection c = DriverManager.getConnection(System.getenv("MOOZU_PG_URL"),
                System.getenv("MOOZU_PG_PLATFORM_USER"), System.getenv("MOOZU_PG_PLATFORM_PASSWORD"));
             Statement st = c.createStatement()) {
            st.execute("insert into moozu_legal_entity (id, tenant_id, name, entity_type, country_code, status) "
                    + "select v.id, v.t, 'rls-seed', 1, 'CN', 0 from (values (9000000001, 990001), (9000000002, 990002)) v(id, t) "
                    + "where (select count(distinct tenant_id) from moozu_legal_entity) < 2 on conflict do nothing");
        }
        try (Connection c = DriverManager.getConnection(System.getenv("MOOZU_PG_URL"),
                System.getenv("MOOZU_PG_PLATFORM_USER"), System.getenv("MOOZU_PG_PLATFORM_PASSWORD"));
             ResultSet rs = c.createStatement().executeQuery("select tenant_id, count(*) from moozu_legal_entity group by tenant_id")) {
            while (rs.next()) {
                expected.put(rs.getLong(1), rs.getLong(2));
            }
        }
        assertTrue(expected.size() >= 2, "需要至少两个租户的数据");
        TENANTS = new ArrayList<>(expected.keySet());
    }

    @AfterAll
    static void close() {
        pool.close();
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
    }

    private static DruidDataSource newPool(String user, String password, int maxActive) throws SQLException {
        DruidDataSource ds = new DruidDataSource();
        ds.setUrl(System.getenv("MOOZU_PG_URL"));
        ds.setUsername(user);
        ds.setPassword(password);
        ds.setInitialSize(1);
        ds.setMinIdle(1);
        ds.setMaxActive(maxActive);
        ds.setPoolPreparedStatements(true);
        ds.setMaxPoolPreparedStatementPerConnectionSize(20);
        ds.init();
        return ds;
    }

    private static Connection borrow() throws SQLException {
        return TenantRlsConnections.wrap(pool.getConnection());
    }

    private static Map<Long, Long> countByTenant(Connection c) throws SQLException {
        Map<Long, Long> r = new TreeMap<>();
        try (PreparedStatement ps = c.prepareStatement("select tenant_id, count(*) from moozu_legal_entity group by tenant_id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                r.put(rs.getLong(1), rs.getLong(2));
            }
        }
        return r;
    }

    private static String rawGuc(Connection physical) throws SQLException {
        try (Statement st = physical.createStatement();
             ResultSet rs = st.executeQuery("select current_setting('app.tenant_id', true), pg_backend_pid()")) {
            rs.next();
            return rs.getString(1) + "@" + rs.getInt(2);
        }
    }

    @Test
    void nonTransactional_resetOnReturn() throws Exception {
        try (DruidDataSource one = newPool(System.getenv("MOOZU_PG_USER"), System.getenv("MOOZU_PG_PASSWORD"), 1)) {
            TenantContextHolder.setTenantId(TENANTS.get(0));
            int pid;
            try (Connection c = TenantRlsConnections.wrap(one.getConnection())) {
                assertEquals(Map.of(TENANTS.get(0), expected.get(TENANTS.get(0))), countByTenant(c));
                pid = c.unwrap(org.postgresql.PGConnection.class).getBackendPID();
            }
            TenantContextHolder.clear();
            // 绕过包装、直接从池里拿同一个物理连接（模拟不经过包装的代码路径），检查变量已被重置
            try (Connection raw = one.getConnection()) {
                String guc = rawGuc(raw);
                System.out.println("[RLS-LEAK] after return, raw physical connection: " + guc);
                assertEquals("@" + pid, guc, "归还后变量未重置: " + guc);
                assertEquals(Map.of(), countByTenant(raw));
            }
            // 没有租户上下文：RLS 拒绝（0 行），而不是沿用上一个租户
            try (Connection c = TenantRlsConnections.wrap(one.getConnection())) {
                assertEquals(Map.of(), countByTenant(c));
            }
        }
    }

    @Test
    void transactional_setLocalClearedAtCommitAndRollback() throws Exception {
        TenantContextHolder.setTenantId(TENANTS.get(0));
        try (Connection c = borrow()) {
            c.setAutoCommit(false);
            assertEquals(Map.of(TENANTS.get(0), expected.get(TENANTS.get(0))), countByTenant(c));
            c.commit();
            try (Statement st = c.unwrap(com.alibaba.druid.pool.DruidPooledConnection.class).createStatement();
                 ResultSet rs = st.executeQuery("select current_setting('app.tenant_id', true)")) {
                rs.next();
                String v = rs.getString(1);
                assertTrue(v == null || v.isEmpty(), "SET LOCAL 在提交后应失效: " + v);
            }
            c.rollback();
            // 事务中途切换租户（对应 TenantUtils.execute），下一条语句前必须跟随
            TenantContextHolder.setTenantId(TENANTS.get(1));
            assertEquals(Map.of(TENANTS.get(1), expected.get(TENANTS.get(1))), countByTenant(c));
            c.rollback();
            c.setAutoCommit(true);
        }
    }

    @Test
    void concurrent_noCrossTenantRows() throws Exception {
        int threads = 16, iterations = 500;
        AtomicInteger violations = new AtomicInteger(), checks = new AtomicInteger();
        ExecutorService es = Executors.newFixedThreadPool(threads);
        List<Future<?>> fs = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            fs.add(es.submit(() -> {
                Random rnd = new Random();
                for (int i = 0; i < iterations; i++) {
                    Long tenant = rnd.nextInt(5) == 0 ? null : TENANTS.get(rnd.nextInt(TENANTS.size()));
                    TenantContextHolder.clear();
                    if (tenant != null) {
                        TenantContextHolder.setTenantId(tenant);
                    }
                    boolean tx = rnd.nextBoolean();
                    try (Connection c = borrow()) {
                        if (tx) {
                            c.setAutoCommit(false);
                        }
                        Map<Long, Long> got = countByTenant(c);
                        Map<Long, Long> want = tenant == null || !expected.containsKey(tenant) ? Map.of() : Map.of(tenant, expected.get(tenant));
                        if (!want.equals(got)) {
                            violations.incrementAndGet();
                        }
                        checks.incrementAndGet();
                        if (tx) {
                            if (rnd.nextBoolean()) c.commit(); else c.rollback();
                            c.setAutoCommit(true);
                        }
                    } catch (SQLException e) {
                        throw new RuntimeException(e);
                    }
                }
                TenantContextHolder.clear();
                return null;
            }));
        }
        for (Future<?> f : fs) {
            f.get();
        }
        es.shutdown();
        System.out.printf("[RLS-LEAK] threads=%d checks=%d violations=%d poolMaxActive=%d connectCount=%d%n",
                threads, checks.get(), violations.get(), pool.getMaxActive(), pool.getConnectCount());
        assertEquals(0, violations.get());
    }

    /** 反例：会话级 SET 但不重置，复用同一物理连接的下一个使用者会继承上一个租户 */
    @Test
    void negativeControl_sessionSetWithoutReset_leaks() throws Exception {
        try (DruidDataSource one = newPool(System.getenv("MOOZU_PG_USER"), System.getenv("MOOZU_PG_PASSWORD"), 1)) {
            try (Connection c = one.getConnection(); Statement st = c.createStatement()) {
                st.execute("select set_config('app.tenant_id', '" + TENANTS.get(0) + "', false)");
            }
            try (Connection c = one.getConnection()) { // 下一个"无租户"的使用者
                Map<Long, Long> got = countByTenant(c);
                System.out.println("[RLS-LEAK] negative control (no reset) sees: " + got);
                assertEquals(Map.of(TENANTS.get(0), expected.get(TENANTS.get(0))), got, "预期反例会泄漏");
            }
        }
    }


    /** 单线程 JDBC 微基准：每次"借连接 + 1 条点查 + 归还"的耗时（含 set_config 注入的额外往返） */
    // ==================== 策略本身（不经过 MyBatis 拦截器的手写 SQL） ====================

    @Test
    void policy_noTenantContext_seesNothing() throws Exception {
        try (Connection c = borrow()) {
            assertTrue(countByTenant(c).isEmpty(), "没有租户上下文时必须一行都看不到（默认拒绝）");
        }
    }

    @Test
    void policy_rawSqlSeesOnlyCurrentTenant() throws Exception {
        for (Long tenant : TENANTS) {
            TenantContextHolder.setTenantId(tenant);
            try (Connection c = borrow()) {
                assertEquals(Map.of(tenant, expected.get(tenant)), countByTenant(c),
                        "手写 SQL 不带 tenant_id 条件，也只能看到当前租户");
            }
        }
    }

    @Test
    void policy_writeIntoOtherTenantRejected() throws Exception {
        Long a = TENANTS.get(0);
        Long b = TENANTS.get(1);
        TenantContextHolder.setTenantId(a);
        try (Connection c = borrow()) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "insert into moozu_legal_entity (id, tenant_id, name, entity_type, country_code, status) values (?, ?, 'rls-probe', 1, 'CN', 0)")) {
                ps.setLong(1, System.nanoTime());
                ps.setLong(2, b);
                SQLException e = assertThrows(SQLException.class, ps::executeUpdate);
                assertTrue(e.getMessage().contains("row-level security"), e.getMessage());
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement("update moozu_legal_entity set tenant_id = ? where tenant_id = ?")) {
                ps.setLong(1, b);
                ps.setLong(2, a);
                SQLException e = assertThrows(SQLException.class, ps::executeUpdate, "把本租户的行挪到别的租户也必须被拒");
                assertTrue(e.getMessage().contains("row-level security"), e.getMessage());
            } finally {
                c.rollback();
                c.setAutoCommit(true);
            }
        }
    }

}
