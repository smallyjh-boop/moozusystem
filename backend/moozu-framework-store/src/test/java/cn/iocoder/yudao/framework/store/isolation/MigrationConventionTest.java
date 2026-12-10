package cn.iocoder.yudao.framework.store.isolation;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 建表规范检查（进 CI）：解析 yudao-server 下 db/migration/postgresql 的 V2 及以后脚本（V1 为芋道基线，不检查）。
 * <ul>
 *     <li>有 store_id 的表必须有 tenant_id</li>
 *     <li>非平台级表必须有 tenant_id；UNIQUE KEY 和普通 KEY 必须以 tenant_id 开头</li>
 *     <li>继承 StoreBaseDO 的实体对应的表必须有 store_id；有 store_id 的表必须有继承 StoreBaseDO 的实体（否则门店拦截器不生效）</li>
 *     <li>继承 TenantBaseDO 的实体对应的表必须有 tenant_id</li>
 * </ul>
 * 平台级表：表注释含"平台级"，或登记在 schema-conventions.txt。
 */
class MigrationConventionTest {

    static final String CONVENTIONS = "schema-conventions.txt";

    private static IsolationCodebase codebase;
    private static SchemaModel schema;
    private static Allowlist conventions;

    @BeforeAll
    static void load() {
        codebase = IsolationCodebase.get();
        schema = codebase.schema;
        conventions = Allowlist.load(CONVENTIONS);
    }

    private static List<SchemaModel.Table> ownTables() {
        return schema.tables.values().stream().filter(t -> t.majorVersion >= 2).toList();
    }

    static boolean isPlatform(SchemaModel.Table table, Allowlist conventions) {
        if (table.comment.contains("平台级")) {
            return true;
        }
        for (String key : conventions.entries.keySet()) {
            if (!key.startsWith("platform:")) {
                continue;
            }
            String pattern = key.substring("platform:".length());
            if (pattern.endsWith("*") ? table.name.startsWith(pattern.substring(0, pattern.length() - 1))
                    : table.name.equals(pattern)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void conventionsFileIsWellFormed() {
        List<String> problems = new ArrayList<>(conventions.errors);
        for (Allowlist.Entry e : conventions.entries.values()) {
            if (!e.key().startsWith("platform:") && !e.key().startsWith("store-table-without-entity:")) {
                problems.add(CONVENTIONS + ":" + e.line() + " 未知类型：" + e.key());
            }
            // 登记的表必须存在（前缀匹配至少命中一张）
            String table = e.key().substring(e.key().indexOf(':') + 1);
            boolean exists = table.endsWith("*")
                    ? schema.tables.keySet().stream().anyMatch(t -> t.startsWith(table.substring(0, table.length() - 1)))
                    : schema.tables.containsKey(table);
            if (!exists) {
                problems.add(CONVENTIONS + ":" + e.line() + " 表不存在（已删除请同步删除条目）：" + table);
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void parsedOwnMigrations() {
        assertTrue(schema.tables.containsKey("system_users"), "V1 基线没解析到");
        assertFalse(ownTables().isEmpty(), "没解析到 V2 及以后的表");
        SchemaModel.Table room = schema.tables.get("moozu_room");
        // PostgreSQL：唯一索引是部分索引（WHERE deleted = 0），列里不再带 deleted
        assertEquals(List.of("tenant_id", "store_id", "room_no"),
                room.keys.stream().filter(k -> k.unique()).findFirst().orElseThrow().columns());
    }

    @Test
    void storeTablesHaveTenantId() {
        List<String> problems = new ArrayList<>();
        for (SchemaModel.Table t : ownTables()) {
            if (t.hasColumn("store_id") && !t.hasColumn("tenant_id")) {
                problems.add(t.name + "（" + t.script + "）有 store_id 但没有 tenant_id");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /**
     * PostgreSQL 行级安全：V2.4.2 的批量脚本覆盖了当时已有的 moozu 租户表；之后新建的带 tenant_id 的 moozu 表，
     * 必须在迁移里调用 moozu_enable_tenant_rls('表名')（数据库层第二道防线）。
     */
    @Test
    void newTenantTablesEnableRowLevelSecurity() throws java.io.IOException {
        java.nio.file.Path dir = codebase.migrationDir();
        StringBuilder all = new StringBuilder();
        try (var files = java.nio.file.Files.list(dir)) {
            for (java.nio.file.Path f : files.sorted().toList()) {
                all.append(java.nio.file.Files.readString(f)).append('\n');
            }
        }
        String sql = all.toString();
        List<String> problems = new ArrayList<>();
        for (SchemaModel.Table t : ownTables()) {
            if (!t.name.startsWith("moozu_") || !t.hasColumn("tenant_id") || !isAfterBulkRls(t.script)) {
                continue;
            }
            if (!sql.contains("moozu_enable_tenant_rls('" + t.name + "')")) {
                problems.add(t.name + "（" + t.script + "）有 tenant_id，但没有调用 moozu_enable_tenant_rls('" + t.name + "') 开启行级安全");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** 脚本版本是否晚于 V2.4.2（批量开启 RLS 的脚本） */
    static boolean isAfterBulkRls(String script) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^V(\\d+)\\.(\\d+)\\.(\\d+)__").matcher(script);
        if (!m.find()) {
            return false;
        }
        int[] v = {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
        int[] bulk = {2, 4, 2};
        for (int k = 0; k < 3; k++) {
            if (v[k] != bulk[k]) {
                return v[k] > bulk[k];
            }
        }
        return false;
    }

    @Test
    void nonPlatformTablesHaveTenantId() {
        List<String> problems = new ArrayList<>();
        for (SchemaModel.Table t : ownTables()) {
            boolean platform = isPlatform(t, conventions);
            if (!platform && !t.hasColumn("tenant_id")) {
                problems.add(t.name + "（" + t.script + "）没有 tenant_id；如确为平台级表，在表注释写\"平台级\"或登记到 " + CONVENTIONS);
            }
            if (platform && t.hasColumn("tenant_id")) {
                problems.add(t.name + " 登记为平台级却有 tenant_id 列（会被租户拦截器当成租户表），请改列名或取消登记");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void keysStartWithTenantId() {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<SchemaModel.Table, SchemaModel.Key> e : schema.keysAddedSinceV2) {
            SchemaModel.Table t = e.getKey();
            SchemaModel.Key k = e.getValue();
            if (isPlatform(t, conventions) || (t.majorVersion < 2 && !t.hasColumn("tenant_id"))) {
                continue;
            }
            if (k.columns().isEmpty() || !k.columns().get(0).equals("tenant_id")) {
                problems.add(t.name + " 的" + (k.unique() ? "唯一键" : "索引") + " " + k.name() + k.columns()
                        + "（" + k.script() + "）没有以 tenant_id 开头");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void storeEntitiesMapToTablesWithStoreId() {
        List<String> problems = new ArrayList<>();
        for (IsolationCodebase.Entity entity : codebase.entitiesByTable.values()) {
            SchemaModel.Table t = schema.tables.get(entity.table());
            boolean storeEntity = codebase.extendsBase(entity.simpleName(), IsolationCodebase.STORE_BASE_DO);
            boolean tenantEntity = codebase.extendsBase(entity.simpleName(), IsolationCodebase.TENANT_BASE_DO);
            if (t == null) {
                if (storeEntity) {
                    problems.add(entity.fqn() + " 继承 StoreBaseDO，但 Flyway 脚本里找不到表 " + entity.table());
                }
                continue;
            }
            if (storeEntity && !t.hasColumn("store_id")) {
                problems.add(entity.fqn() + " 继承 StoreBaseDO，但表 " + t.name + " 没有 store_id");
            }
            if (tenantEntity && !t.hasColumn("tenant_id")) {
                problems.add(entity.fqn() + " 继承 TenantBaseDO，但表 " + t.name + " 没有 tenant_id");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void tablesWithStoreIdHaveStoreEntity() {
        List<String> problems = new ArrayList<>();
        for (SchemaModel.Table t : ownTables()) {
            if (!t.hasColumn("store_id") || conventions.contains("store-table-without-entity:" + t.name)) {
                continue;
            }
            if (!codebase.storeInterceptorApplies(t.name)) {
                IsolationCodebase.Entity entity = codebase.entitiesByTable.get(t.name);
                problems.add(t.name + " 有 store_id，但" + (entity == null ? "没有对应实体" : "实体 " + entity.fqn() + " 没有继承 StoreBaseDO")
                        + "：门店拦截器不会生效。改为继承 StoreBaseDO，或登记 store-table-without-entity 并说明");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

}
