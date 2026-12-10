package cn.iocoder.yudao.framework.store.isolation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 隔离规范扫描用的代码库模型：全部模块源码 + Flyway 表结构 + 实体与表、Mapper 与实体的对应关系。
 */
final class IsolationCodebase {

    static final String TENANT_BASE_DO = "TenantBaseDO";
    static final String STORE_BASE_DO = "StoreBaseDO";

    record Entity(String simpleName, String fqn, String table, String superName, boolean tenantIgnore,
                  JavaSourceIndex source) {
    }

    final Path backendRoot;
    final List<JavaSourceIndex> sources;
    final SchemaModel schema;
    /** 表名 → 实体 */
    final Map<String, Entity> entitiesByTable = new LinkedHashMap<>();
    /** 实体简单名 → 实体 */
    final Map<String, Entity> entitiesByName = new LinkedHashMap<>();
    /** 类简单名 → 父类简单名（用于判断是否继承 TenantBaseDO / StoreBaseDO） */
    final Map<String, String> superOf = new HashMap<>();
    /** Mapper 简单名 → 实体简单名 */
    final Map<String, String> mapperEntity = new HashMap<>();
    /** yudao.tenant.ignore-tables 配置 */
    final Set<String> configuredIgnoreTables = new HashSet<>();

    private static final Pattern EXTENDS = Pattern.compile("\\bextends\\s+([\\w.]+)");
    private static final Pattern MAPPER_EXTENDS = Pattern.compile("\\bextends\\s+(?:[\\w.]*\\.)?(?:BaseMapperX|BaseMapper|MPJBaseMapper)\\s*<\\s*([\\w.]+)\\s*>");

    private static IsolationCodebase instance;

    static synchronized IsolationCodebase get() {
        if (instance == null) {
            instance = new IsolationCodebase(locateBackendRoot());
        }
        return instance;
    }

    static Path locateBackendRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (Path p = dir; p != null; p = p.getParent()) {
            if (Files.isDirectory(p.resolve("yudao-server")) && Files.isDirectory(p.resolve("moozu-framework-store"))) {
                return p;
            }
            if (Files.isDirectory(p.resolve("backend/yudao-server"))) {
                return p.resolve("backend");
            }
        }
        throw new IllegalStateException("找不到 backend 根目录，当前目录：" + dir);
    }

    static Path migrationDir(Path backendRoot) {
        return backendRoot.resolve("yudao-server/src/main/resources/db/migration/postgresql");
    }

    Path migrationDir() {
        return migrationDir(backendRoot);
    }

    IsolationCodebase(Path backendRoot) {
        this.backendRoot = backendRoot;
        this.sources = JavaSourceIndex.scanBackend(backendRoot);
        this.schema = SchemaModel.load(migrationDir(backendRoot));
        for (JavaSourceIndex src : sources) {
            for (JavaSourceIndex.Decl type : src.types()) {
                String bareHeader = type.header.replaceAll("@[\\w.]+\\s*(\\([^)]*\\))?", " ");
                Matcher em = EXTENDS.matcher(bareHeader);
                String superName = null;
                if (em.find()) {
                    superName = simple(em.group(1));
                    superOf.put(type.name, superName);
                }
                Matcher mm = MAPPER_EXTENDS.matcher(bareHeader);
                if (mm.find()) {
                    mapperEntity.put(type.name, simple(mm.group(1)));
                }
                JavaSourceIndex.Annotation tableName = type.annotation("TableName");
                if (tableName != null) {
                    String table = src.literalText(tableName.args()).trim().toLowerCase(Locale.ROOT);
                    if (!table.isEmpty()) {
                        Entity entity = new Entity(type.name, type.typeFqn, table, superName,
                                type.hasAnnotation("TenantIgnore"), src);
                        entitiesByTable.put(table, entity);
                        entitiesByName.put(type.name, entity);
                    }
                }
            }
        }
        loadIgnoreTables();
    }

    boolean extendsBase(String simpleName, String base) {
        Set<String> seen = new HashSet<>();
        for (String s = simpleName; s != null && seen.add(s); s = superOf.get(s)) {
            if (s.equals(base)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 租户拦截器是否会给该表加 tenant_id 条件（与 TenantDatabaseInterceptor#computeIgnoreTable 一致）：
     * 配置忽略的表不加；非 MyBatis Plus 管理（没有实体）的表不加；继承 TenantBaseDO 的加；其余带 @TenantIgnore 的不加
     */
    boolean tenantInterceptorApplies(String table) {
        if (configuredIgnoreTables.contains(table)) {
            return false;
        }
        Entity entity = entitiesByTable.get(table);
        if (entity == null) {
            return false;
        }
        if (extendsBase(entity.simpleName(), TENANT_BASE_DO)) {
            return true;
        }
        return !entity.tenantIgnore();
    }

    /** 门店拦截器是否会给该表加 store_id 条件（与 StoreDatabaseInterceptor#isStoreTable 一致） */
    boolean storeInterceptorApplies(String table) {
        Entity entity = entitiesByTable.get(table);
        return entity != null && extendsBase(entity.simpleName(), STORE_BASE_DO);
    }

    boolean hasTenantColumn(String table) {
        SchemaModel.Table t = schema.tables.get(table);
        return t != null && t.hasColumn("tenant_id");
    }

    boolean hasStoreColumn(String table) {
        SchemaModel.Table t = schema.tables.get(table);
        return t != null && t.hasColumn("store_id");
    }

    private void loadIgnoreTables() {
        Path resources = backendRoot.resolve("yudao-server/src/main/resources");
        try (Stream<Path> files = Files.list(resources)) {
            for (Path yaml : files.filter(p -> p.getFileName().toString().matches("application.*\\.ya?ml")).toList()) {
                List<String> lines = Files.readAllLines(yaml, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).trim().startsWith("ignore-tables:")) {
                        int indent = lines.get(i).indexOf("ignore-tables");
                        for (int j = i + 1; j < lines.size(); j++) {
                            String line = lines.get(j);
                            String trimmed = line.trim();
                            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                                continue;
                            }
                            int lineIndent = line.indexOf(trimmed);
                            if (!trimmed.startsWith("-") || lineIndent < indent) {
                                break;
                            }
                            configuredIgnoreTables.add(trimmed.substring(1).split("#")[0].trim().toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String simple(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    String relative(Path p) {
        return backendRoot.relativize(p).toString().replace('\\', '/');
    }

}
