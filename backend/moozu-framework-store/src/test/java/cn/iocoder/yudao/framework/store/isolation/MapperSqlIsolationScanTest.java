package cn.iocoder.yudao.framework.store.isolation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 租户 / 门店隔离静态扫描（进 CI）：扫描 backend 下所有模块的源码、Mapper 注解 SQL、XML Mapper、Wrapper SQL 片段。
 *
 * 白名单：src/test/resources/isolation-allowlist.txt，每行 "类#方法 理由"（类级为 类#*，字段初始化为 类#&lt;init&gt;）。
 * 新增逃生口、手写 SQL 缺条件、动态拼接 SQL 都必须登记；登记了但代码里已不存在的条目也会报错，保持白名单与代码一致。
 */
class MapperSqlIsolationScanTest {

    static final String ALLOWLIST = "isolation-allowlist.txt";

    private static IsolationCodebase codebase;
    private static List<IsolationScanner.Finding> findings;
    private static Allowlist allowlist;

    @BeforeAll
    static void scan() {
        codebase = IsolationCodebase.get();
        findings = new IsolationScanner(codebase).scanAll();
        allowlist = Allowlist.load(ALLOWLIST);
        printReport();
    }

    @Test
    void allowlistIsWellFormed() {
        assertTrue(allowlist.errors.isEmpty(), String.join("\n", allowlist.errors));
    }

    @Test
    void everyEscapeHatchIsRegistered() {
        assertAllRegistered(IsolationScanner.Type.ESCAPE,
                "新增的 @TenantIgnore / @StoreIgnore / @InterceptorIgnore / executeIgnore / setIgnore(true) 必须登记到 "
                        + ALLOWLIST + "（格式：类#方法 理由）");
    }

    @Test
    void handwrittenSqlOnIsolatedTablesHasConditionOrIsRegistered() {
        assertAllRegistered(IsolationScanner.Type.SQL_UNFILTERED,
                "手写 SQL 引用了带 tenant_id / store_id 的表，但拦截器不会生效、SQL 也没写条件");
    }

    @Test
    void dynamicSqlIsRegistered() {
        assertAllRegistered(IsolationScanner.Type.DYNAMIC_SQL, "动态拼接的 SQL 无法静态检查隔离条件，必须登记并说明");
    }

    @Test
    void tenantTablesIgnoredByEntityAreExplicitlyAcknowledged() {
        List<String> problems = new ArrayList<>();
        for (IsolationScanner.Finding f : byType(IsolationScanner.Type.IGNORED_TENANT_ENTITY)) {
            String reason = allowlist.reason(f.key());
            if (reason == null || !reason.contains("租户表")) {
                problems.add(f + "\n    → 白名单理由必须包含\"租户表\"字样，明确确认这张表不做租户过滤");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void noStaleAllowlistEntries() {
        Set<String> keys = findings.stream().map(IsolationScanner.Finding::key).collect(Collectors.toSet());
        List<String> stale = allowlist.entries.values().stream()
                .filter(e -> !keys.contains(e.key()))
                .map(e -> ALLOWLIST + ":" + e.line() + " " + e.key())
                .toList();
        assertTrue(stale.isEmpty(), "白名单里有代码中已不存在的条目，请删除：\n" + String.join("\n", stale));
    }

    @Test
    void scannerSeesTheCodebase() {
        // 防止扫描路径配错导致"什么都没扫到所以全部通过"
        assertTrue(codebase.sources.size() > 500, "源文件数量异常：" + codebase.sources.size());
        assertTrue(codebase.schema.tables.containsKey("moozu_room"), "没解析到 Flyway 表结构");
        assertTrue(codebase.entitiesByTable.containsKey("moozu_room"), "没解析到实体");
        assertFalse(byType(IsolationScanner.Type.ESCAPE).isEmpty(), "没扫描到任何逃生口，扫描器可能失效");
    }

    private void assertAllRegistered(IsolationScanner.Type type, String message) {
        List<String> missing = byType(type).stream()
                .filter(f -> !allowlist.contains(f.key()))
                .map(IsolationScanner.Finding::toString)
                .distinct()
                .toList();
        assertTrue(missing.isEmpty(), message + "：\n" + String.join("\n", missing));
    }

    private static List<IsolationScanner.Finding> byType(IsolationScanner.Type type) {
        return findings.stream().filter(f -> f.type() == type).toList();
    }

    private static void printReport() {
        Map<IsolationScanner.Type, Long> counts = findings.stream()
                .collect(Collectors.groupingBy(IsolationScanner.Finding::type, TreeMap::new, Collectors.counting()));
        System.out.println("[隔离扫描] 源文件 " + codebase.sources.size() + "，表 " + codebase.schema.tables.size()
                + "，实体 " + codebase.entitiesByTable.size() + "，白名单条目 " + allowlist.entries.size() + "，发现 " + counts);
        if (Boolean.getBoolean("isolation.scan.verbose")) {
            findings.forEach(f -> System.out.println("  " + f));
        }
    }

}
