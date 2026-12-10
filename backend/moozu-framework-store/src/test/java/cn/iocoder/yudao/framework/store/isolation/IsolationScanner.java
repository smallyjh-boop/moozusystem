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
 * 租户 / 门店隔离的静态扫描：
 * <ol>
 *     <li>逃生口：@TenantIgnore、@StoreIgnore、@InterceptorIgnore、TenantUtils.executeIgnore、StoreUtils.executeIgnore、
 *     XxxContextHolder.setIgnore(true)，每一处都必须登记在白名单</li>
 *     <li>手写 SQL（Mapper 注解、XML、Wrapper 的 apply/last/inSql/exists 等片段、其它源码里的 SQL 字符串）：
 *     引用了带 tenant_id / store_id 的表，但拦截器不会生效（表没有实体、实体 @TenantIgnore、所在方法或类忽略租户 / 门店、
 *     不走 MyBatis 的原生 SQL），且 SQL 自己没写 tenant_id / store_id 条件</li>
 *     <li>动态拼接 SQL（字符串 + 变量、${}）</li>
 *     <li>表有 tenant_id 但实体标了 @TenantIgnore（且没继承 TenantBaseDO）：整张表的租户过滤被关掉</li>
 * </ol>
 */
final class IsolationScanner {

    enum Type {
        ESCAPE("隔离逃生口"),
        SQL_UNFILTERED("手写 SQL 缺隔离条件"),
        DYNAMIC_SQL("动态拼接 SQL"),
        IGNORED_TENANT_ENTITY("租户表的实体被 @TenantIgnore");

        final String label;

        Type(String label) {
            this.label = label;
        }
    }

    record Finding(Type type, String key, String detail, String location) {
        @Override
        public String toString() {
            return "[" + type.label + "] " + key + "  —  " + detail + "  (" + location + ")";
        }
    }

    private static final Pattern ESCAPE_ANNOTATION = Pattern.compile("@\\s*(?:[\\w.]*\\.)?(TenantIgnore|StoreIgnore|InterceptorIgnore)\\b");
    private static final Pattern EXECUTE_IGNORE = Pattern.compile("\\b(TenantUtils|StoreUtils)\\s*\\.\\s*executeIgnore\\s*\\(");
    private static final Pattern BARE_EXECUTE_IGNORE = Pattern.compile("(?<![.\\w])executeIgnore\\s*\\(");
    private static final Pattern SET_IGNORE_TRUE = Pattern.compile(
            "\\b(TenantContextHolder|StoreContextHolder)\\s*\\.\\s*setIgnore\\s*\\(\\s*(true|Boolean\\.TRUE)\\s*\\)");
    private static final Set<String> SQL_ANNOTATIONS = Set.of("Select", "Update", "Delete", "Insert");
    private static final Pattern WRAPPER_SQL_CALL = Pattern.compile(
            "\\.\\s*(apply|last|inSql|notInSql|exists|notExists|having|eqSql|neSql|gtSql|geSql|ltSql|leSql|first)\\s*\\(");
    private static final Pattern SQL_LIKE = Pattern.compile(
            "(?is)^\\s*(select\\s.+\\sfrom\\s|update\\s+\\S+\\s+set\\s|delete\\s+from\\s|insert\\s+into\\s).*");
    private static final Pattern TABLE_REF = Pattern.compile("(?i)\\b(?:from|join|update|into)\\s+[`\"]?(\\w+)");
    private static final Pattern QUOTED_IDENT = Pattern.compile("'(\\w+)'");
    private static final Pattern CONCAT_WITH_LITERAL = Pattern.compile("\"\\d+\"\\s*\\+|\\+\\s*\"\\d+\"");
    private static final Pattern XML_STATEMENT = Pattern.compile(
            "<(select|update|delete|insert)\\b[^>]*\\bid\\s*=\\s*\"(\\w+)\"[^>]*>(.*?)</\\1>", Pattern.DOTALL);
    private static final Pattern XML_NAMESPACE = Pattern.compile("<mapper\\b[^>]*\\bnamespace\\s*=\\s*\"([\\w.]+)\"");

    private final IsolationCodebase model;

    IsolationScanner(IsolationCodebase model) {
        this.model = model;
    }

    List<Finding> scanAll() {
        List<Finding> findings = new ArrayList<>();
        for (JavaSourceIndex src : model.sources) {
            findings.addAll(scan(src));
        }
        findings.addAll(scanXmlMappers());
        findings.addAll(ignoredTenantEntities());
        return findings;
    }

    /** 单个源文件的逃生口、手写 SQL、动态 SQL */
    List<Finding> scan(JavaSourceIndex src) {
        List<Finding> findings = new ArrayList<>();
        findEscapes(src, findings);
        findSql(src, findings);
        return findings;
    }

    // ========== 逃生口 ==========

    private void findEscapes(JavaSourceIndex src, List<Finding> out) {
        String code = src.code;
        Matcher m = ESCAPE_ANNOTATION.matcher(code);
        while (m.find()) {
            // 跳过注解类型本身的声明（@interface TenantIgnore）
            if (code.startsWith("@interface", m.start())) {
                continue;
            }
            out.add(new Finding(Type.ESCAPE, src.ownerKey(m.start()), "@" + m.group(1), location(src, m.start())));
        }
        m = EXECUTE_IGNORE.matcher(code);
        while (m.find()) {
            out.add(new Finding(Type.ESCAPE, src.ownerKey(m.start()), m.group(1) + ".executeIgnore", location(src, m.start())));
        }
        String staticOwner = staticOwnerOfExecuteIgnore(src);
        if (staticOwner != null) {
            m = BARE_EXECUTE_IGNORE.matcher(code);
            while (m.find()) {
                if (isDeclaration(code, m.start())) {
                    continue;
                }
                out.add(new Finding(Type.ESCAPE, src.ownerKey(m.start()), staticOwner + ".executeIgnore（静态导入）",
                        location(src, m.start())));
            }
        }
        m = SET_IGNORE_TRUE.matcher(code);
        while (m.find()) {
            out.add(new Finding(Type.ESCAPE, src.ownerKey(m.start()), m.group(1) + ".setIgnore(true)", location(src, m.start())));
        }
    }

    private static String staticOwnerOfExecuteIgnore(JavaSourceIndex src) {
        for (String owner : List.of("TenantUtils", "StoreUtils")) {
            if (owner.equals(src.staticImports.get("executeIgnore")) || src.staticImports.containsKey(owner + ".*")) {
                return owner;
            }
        }
        return null;
    }

    /** executeIgnore( 前面是返回类型（方法声明），不是调用 */
    private static boolean isDeclaration(String code, int pos) {
        String before = code.substring(Math.max(0, pos - 40), pos).trim();
        return before.endsWith("void") || before.endsWith(">") || before.matches("(?s).*\\b(public|static|private)\\s+\\w+$");
    }

    // ========== 手写 SQL ==========

    private void findSql(JavaSourceIndex src, List<Finding> out) {
        Set<Integer> consumedLiterals = new HashSet<>();
        // 1. Mapper 注解上的 SQL（走 MyBatis，拦截器会改写）
        for (JavaSourceIndex.Decl decl : src.decls) {
            for (JavaSourceIndex.Annotation a : decl.annotations) {
                if (!SQL_ANNOTATIONS.contains(a.simpleName()) && !a.simpleName().endsWith("Provider")) {
                    continue;
                }
                if (a.simpleName().endsWith("Provider")) {
                    // @SelectProvider 等：SQL 在别处动态生成，无法静态检查
                    out.add(new Finding(Type.DYNAMIC_SQL, src.ownerKey(a.position()), "@" + a.simpleName(),
                            location(src, a.position())));
                    continue;
                }
                markLiterals(a.args(), consumedLiterals);
                String sql = src.literalText(a.args());
                checkSql(src, a.position(), sql, true, out);
                if (sql.contains("${")) {
                    out.add(new Finding(Type.DYNAMIC_SQL, src.ownerKey(a.position()), "${} 字符串替换：" + abbreviate(sql),
                            location(src, a.position())));
                }
            }
        }
        // 2. Wrapper 的 SQL 片段（走 MyBatis）
        Matcher m = WRAPPER_SQL_CALL.matcher(src.code);
        while (m.find()) {
            String args = src.balancedArgs(m.end() - 1);
            if (!args.contains("\"")) {
                continue;
            }
            markLiterals(args, consumedLiterals);
            String sql = src.literalText(args);
            checkSql(src, m.start(), sql, true, out);
            if (CONCAT_WITH_LITERAL.matcher(args).find()) {
                out.add(new Finding(Type.DYNAMIC_SQL, src.ownerKey(m.start()), "." + m.group(1) + "(...) 字符串拼接："
                        + abbreviate(args.trim()), location(src, m.start())));
            }
        }
        // 3. 其它位置的 SQL 字符串：视为不经过 MyBatis 拦截器的原生 SQL（JdbcTemplate 等）
        Matcher lit = Pattern.compile("\"(\\d+)\"").matcher(src.code);
        while (lit.find()) {
            int idx = Integer.parseInt(lit.group(1));
            if (consumedLiterals.contains(idx)) {
                continue;
            }
            String text = src.literals.get(idx);
            if (SQL_LIKE.matcher(text).matches()) {
                checkSql(src, lit.start(), text, false, out);
            }
        }
    }

    private static void markLiterals(String fragment, Set<Integer> consumed) {
        Matcher m = Pattern.compile("\"(\\d+)\"").matcher(fragment);
        while (m.find()) {
            consumed.add(Integer.parseInt(m.group(1)));
        }
    }

    /**
     * @param viaMybatis SQL 是否经过 MyBatis（经过时，有实体的表会被拦截器自动加条件）
     */
    private void checkSql(JavaSourceIndex src, int position, String sql, boolean viaMybatis, List<Finding> out) {
        Set<String> tables = referencedTables(sql);
        if (tables.isEmpty()) {
            return;
        }
        JavaSourceIndex.Decl owner = src.owner(position);
        JavaSourceIndex.Decl type = src.enclosingType(position);
        boolean tenantIgnored = ignoresTenant(owner) || ignoresTenant(type);
        boolean storeIgnored = tenantIgnored || hasAnnotation(owner, "StoreIgnore") || hasAnnotation(type, "StoreIgnore");
        for (String table : tables) {
            if (model.hasTenantColumn(table) && !hasCondition(sql, "tenant_id")) {
                boolean filtered = viaMybatis && !tenantIgnored && model.tenantInterceptorApplies(table);
                if (!filtered) {
                    out.add(new Finding(Type.SQL_UNFILTERED, src.ownerKey(position),
                            "表 " + table + " 有 tenant_id，但" + reason(viaMybatis, tenantIgnored, model.tenantInterceptorApplies(table), "租户")
                                    + "：" + abbreviate(sql), location(src, position)));
                }
            }
            if (model.hasStoreColumn(table) && !hasCondition(sql, "store_id")) {
                boolean filtered = viaMybatis && !storeIgnored && model.storeInterceptorApplies(table);
                if (!filtered) {
                    out.add(new Finding(Type.SQL_UNFILTERED, src.ownerKey(position),
                            "表 " + table + " 有 store_id，但" + reason(viaMybatis, storeIgnored, model.storeInterceptorApplies(table), "门店")
                                    + "：" + abbreviate(sql), location(src, position)));
                }
            }
        }
    }

    /**
     * SQL 是否对该列写了条件（只出现在 select 列表里不算）；INSERT 语句出现该列即可
     */
    static boolean hasCondition(String sql, String column) {
        String s = sql.toLowerCase(Locale.ROOT);
        if (s.trim().startsWith("insert")) {
            return Pattern.compile("\\b" + column + "\\b").matcher(s).find();
        }
        String col = "(?:[\\w`\"]+\\.)?[`\"]?" + column + "[`\"]?";
        return Pattern.compile(col + "\\s*(=|<>|!=|<=|>=|<|>|\\bin\\b|\\bis\\b|\\bbetween\\b)").matcher(s).find()
                || Pattern.compile("(=|\\bin\\s*\\()\\s*" + col + "\\b").matcher(s).find();
    }

    private static String reason(boolean viaMybatis, boolean ignored, boolean interceptorApplies, String what) {
        if (!viaMybatis) {
            return "SQL 不经过 MyBatis 拦截器且没写 " + (what.equals("租户") ? "tenant_id" : "store_id") + " 条件";
        }
        if (ignored) {
            return "所在方法 / 类忽略了" + what + "隔离且 SQL 没写条件";
        }
        return what + "拦截器不作用于该表（无实体或实体被忽略）且 SQL 没写条件";
    }

    private static boolean ignoresTenant(JavaSourceIndex.Decl decl) {
        if (decl == null) {
            return false;
        }
        if (decl.hasAnnotation("TenantIgnore")) {
            return true;
        }
        // @InterceptorIgnore(tenantLine = "true") 同时关掉租户、门店两个 TenantLineInnerInterceptor
        JavaSourceIndex.Annotation ii = decl.annotation("InterceptorIgnore");
        return ii != null && ii.args().contains("tenantLine");
    }

    private static boolean hasAnnotation(JavaSourceIndex.Decl decl, String name) {
        return decl != null && decl.hasAnnotation(name);
    }

    Set<String> referencedTables(String sql) {
        Set<String> tables = new LinkedHashSet<>();
        Matcher m = TABLE_REF.matcher(sql);
        while (m.find()) {
            String t = m.group(1).toLowerCase(Locale.ROOT);
            if (model.schema.tables.containsKey(t)) {
                tables.add(t);
            }
        }
        // ${@SqlDialectUtils@deleteBatchByLessThan('表名', ...)} 这类 OGNL 里用单引号传表名
        Matcher q = QUOTED_IDENT.matcher(sql);
        while (q.find()) {
            String t = q.group(1).toLowerCase(Locale.ROOT);
            if (model.schema.tables.containsKey(t)) {
                tables.add(t);
            }
        }
        return tables;
    }

    // ========== XML Mapper ==========

    private List<Finding> scanXmlMappers() {
        List<Finding> out = new ArrayList<>();
        Map<String, JavaSourceIndex.Decl> declsByKey = new HashMap<>();
        Map<String, JavaSourceIndex> sourceByType = new HashMap<>();
        for (JavaSourceIndex src : model.sources) {
            for (JavaSourceIndex.Decl d : src.decls) {
                declsByKey.putIfAbsent(d.key(), d);
                if (d.kind == JavaSourceIndex.Kind.TYPE) {
                    sourceByType.put(d.typeFqn, src);
                }
            }
        }
        try (Stream<Path> files = Files.walk(model.backendRoot)) {
            for (Path xml : files.filter(p -> p.toString().endsWith(".xml"))
                    .filter(p -> p.toString().replace('\\', '/').contains("/src/main/resources/"))
                    .filter(p -> !p.toString().replace('\\', '/').contains("/target/")).toList()) {
                String content = Files.readString(xml, StandardCharsets.UTF_8).replaceAll("(?s)<!--.*?-->", "");
                Matcher ns = XML_NAMESPACE.matcher(content);
                if (!ns.find()) {
                    continue;
                }
                String namespace = ns.group(1);
                JavaSourceIndex.Decl typeDecl = declsByKey.get(namespace + "#*");
                Matcher st = XML_STATEMENT.matcher(content);
                while (st.find()) {
                    String key = namespace + "#" + st.group(2);
                    JavaSourceIndex.Decl method = declsByKey.get(key);
                    String sql = st.group(3).replaceAll("<[^>]+>", " ");
                    boolean tenantIgnored = ignoresTenant(method) || ignoresTenant(typeDecl);
                    boolean storeIgnored = tenantIgnored || hasAnnotation(method, "StoreIgnore") || hasAnnotation(typeDecl, "StoreIgnore");
                    String location = model.relative(xml);
                    for (String table : referencedTables(sql)) {
                        if (model.hasTenantColumn(table) && !hasCondition(sql, "tenant_id")
                                && (tenantIgnored || !model.tenantInterceptorApplies(table))) {
                            out.add(new Finding(Type.SQL_UNFILTERED, key, "XML：表 " + table + " 有 tenant_id 但不受租户过滤：" + abbreviate(sql), location));
                        }
                        if (model.hasStoreColumn(table) && !hasCondition(sql, "store_id")
                                && (storeIgnored || !model.storeInterceptorApplies(table))) {
                            out.add(new Finding(Type.SQL_UNFILTERED, key, "XML：表 " + table + " 有 store_id 但不受门店过滤：" + abbreviate(sql), location));
                        }
                    }
                    if (sql.contains("${")) {
                        out.add(new Finding(Type.DYNAMIC_SQL, key, "XML ${} 字符串替换：" + abbreviate(sql), location));
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    // ========== 实体 ==========

    List<Finding> ignoredTenantEntities() {
        List<Finding> out = new ArrayList<>();
        for (IsolationCodebase.Entity entity : model.entitiesByTable.values()) {
            if (entity.tenantIgnore() && model.hasTenantColumn(entity.table())
                    && !model.extendsBase(entity.simpleName(), IsolationCodebase.TENANT_BASE_DO)) {
                out.add(new Finding(Type.IGNORED_TENANT_ENTITY, entity.fqn() + "#*",
                        "表 " + entity.table() + " 有 tenant_id，实体却 @TenantIgnore：整张表不做租户过滤",
                        model.relative(entity.source().path)));
            }
        }
        return out;
    }

    // ========== 工具 ==========

    private String location(JavaSourceIndex src, int position) {
        String file = src.path.isAbsolute() ? model.relative(src.path) : src.path.toString();
        return file + ":" + src.lineOf(position);
    }

    private static String abbreviate(String s) {
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() > 120 ? one.substring(0, 117) + "..." : one;
    }

}
