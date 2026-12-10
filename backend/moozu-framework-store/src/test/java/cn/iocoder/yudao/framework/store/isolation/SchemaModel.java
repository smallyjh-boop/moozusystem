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
 * 解析 Flyway MySQL 脚本得到的表结构（只解析隔离规范需要的部分：列、索引、表注释）。
 *
 * 支持（PostgreSQL / MySQL 写法）：CREATE TABLE、COMMENT ON TABLE、DROP TABLE、ALTER TABLE ADD [COLUMN] / ADD [UNIQUE] KEY|INDEX / DROP COLUMN / RENAME COLUMN、CREATE [UNIQUE] INDEX ... ON。
 */
final class SchemaModel {

    record Key(String name, boolean unique, List<String> columns, String script) {
    }

    static final class Table {
        final String name;
        /** 建表所在脚本 */
        final String script;
        final int majorVersion;
        final LinkedHashSet<String> columns = new LinkedHashSet<>();
        final List<Key> keys = new ArrayList<>();
        String comment = "";

        Table(String name, String script, int majorVersion) {
            this.name = name;
            this.script = script;
            this.majorVersion = majorVersion;
        }

        boolean hasColumn(String column) {
            return columns.contains(column);
        }
    }

    final Map<String, Table> tables = new LinkedHashMap<>();
    /** V2 及以后脚本里新增的索引（包括加到 V1 表上的） */
    final List<Map.Entry<Table, Key>> keysAddedSinceV2 = new ArrayList<>();

    private static final Pattern SCRIPT_VERSION = Pattern.compile("^V(\\d+)(?:[._]\\d+)*__.*\\.sql$");
    private static final Pattern CREATE_TABLE = Pattern.compile(
            "CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?[`\"]?(\\w+)[`\"]?\\s*\\(", Pattern.CASE_INSENSITIVE);
    private static final Pattern DROP_TABLE = Pattern.compile(
            "DROP\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?[`\"]?(\\w+)[`\"]?", Pattern.CASE_INSENSITIVE);
    private static final Pattern ALTER_TABLE = Pattern.compile(
            "ALTER\\s+TABLE\\s+[`\"]?(\\w+)[`\"]?\\s+(.*?);", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern COMMENT_ON_TABLE = Pattern.compile(
            "COMMENT\\s+ON\\s+TABLE\\s+[`\"]?(\\w+)[`\"]?\\s+IS\\s+'((?:[^']|'')*)'", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREATE_INDEX = Pattern.compile(
            "CREATE\\s+(UNIQUE\\s+)?INDEX\\s+[`\"]?(\\w+)[`\"]?\\s+ON\\s+[`\"]?(\\w+)[`\"]?\\s*(?:USING\\s+\\w+\\s*)?\\(([^)]*)\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TABLE_COMMENT = Pattern.compile("COMMENT\\s*=?\\s*'((?:[^']|'')*)'", Pattern.CASE_INSENSITIVE);

    static int majorVersion(String fileName) {
        Matcher m = SCRIPT_VERSION.matcher(fileName);
        return m.matches() ? Integer.parseInt(m.group(1)) : -1;
    }

    /** 按版本顺序解析目录下全部 V*.sql */
    static SchemaModel load(Path migrationDir) {
        SchemaModel model = new SchemaModel();
        try (Stream<Path> files = Files.list(migrationDir)) {
            List<Path> scripts = files.filter(p -> majorVersion(p.getFileName().toString()) >= 0)
                    .sorted(Comparator.comparing(SchemaModel::versionKey))
                    .toList();
            for (Path script : scripts) {
                model.apply(script.getFileName().toString(), Files.readString(script, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return model;
    }

    private static String versionKey(Path p) {
        String name = p.getFileName().toString();
        String version = name.substring(1, name.indexOf("__"));
        StringBuilder sb = new StringBuilder();
        for (String part : version.split("[._]")) {
            sb.append(String.format("%08d", Integer.parseInt(part)));
        }
        return sb.toString();
    }

    void apply(String scriptName, String sql) {
        int major = majorVersion(scriptName);
        String clean = stripSqlComments(sql);
        // 按出现顺序处理建表和删表
        Matcher create = CREATE_TABLE.matcher(clean);
        int pos = 0;
        while (create.find(pos)) {
            String name = create.group(1).toLowerCase();
            int open = create.end() - 1;
            int close = matchParen(clean, open);
            Table table = new Table(name, scriptName, major);
            for (String item : splitTopLevel(clean.substring(open + 1, close))) {
                parseItem(table, item.trim(), scriptName, major);
            }
            int stmtEnd = clean.indexOf(';', close);
            String options = clean.substring(close + 1, stmtEnd < 0 ? clean.length() : stmtEnd);
            Matcher cm = TABLE_COMMENT.matcher(options);
            if (cm.find()) {
                table.comment = cm.group(1);
            }
            tables.put(name, table);
            pos = close;
        }
        Matcher drop = DROP_TABLE.matcher(clean);
        while (drop.find()) {
            // V1 基线里有 "DROP TABLE IF EXISTS x; CREATE TABLE x"，只在 DROP 之后没有再建表时才删除
            String name = drop.group(1).toLowerCase();
            Matcher recreate = Pattern.compile("CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?[`\"]?" + name + "[`\"]?\\s*\\(",
                    Pattern.CASE_INSENSITIVE).matcher(clean);
            if (!recreate.find(drop.end())) {
                tables.remove(name);
            }
        }
        Matcher alter = ALTER_TABLE.matcher(clean);
        while (alter.find()) {
            Table table = tables.get(alter.group(1).toLowerCase());
            if (table == null) {
                continue;
            }
            for (String clause : splitTopLevel(alter.group(2))) {
                String c = clause.trim();
                if (c.regionMatches(true, 0, "ADD", 0, 3)) {
                    String rest = c.substring(3).trim();
                    if (rest.regionMatches(true, 0, "COLUMN", 0, 6)) {
                        rest = rest.substring(6).trim();
                    }
                    parseItem(table, rest, scriptName, major);
                } else if (c.regionMatches(true, 0, "DROP COLUMN", 0, 11)) {
                    table.columns.remove(unquote(c.substring(11).trim().split("\\s+")[0]));
                } else if (c.regionMatches(true, 0, "RENAME COLUMN", 0, 13)) {
                    // RENAME COLUMN a TO b：列和引用该列的索引一起改名
                    String[] parts = c.substring(13).trim().split("\\s+");
                    String from = unquote(parts[0]);
                    String to = unquote(parts[2]);
                    if (table.columns.remove(from)) {
                        table.columns.add(to);
                    }
                    table.keys.replaceAll(k -> new Key(k.name(), k.unique(),
                            k.columns().stream().map(col -> col.equals(from) ? to : col).toList(), k.script()));
                }
            }
        }
        // PostgreSQL：表注释写在 COMMENT ON TABLE 里
        Matcher tableComment = COMMENT_ON_TABLE.matcher(clean);
        while (tableComment.find()) {
            Table table = tables.get(tableComment.group(1).toLowerCase());
            if (table != null) {
                table.comment = tableComment.group(2);
            }
        }
        Matcher index = CREATE_INDEX.matcher(clean);
        while (index.find()) {
            Table table = tables.get(index.group(3).toLowerCase());
            if (table == null) {
                continue;
            }
            Key key = new Key(index.group(2), index.group(1) != null, parseColumns(index.group(4)), scriptName);
            table.keys.add(key);
            if (major >= 2) {
                keysAddedSinceV2.add(Map.entry(table, key));
            }
        }
    }

    private void parseItem(Table table, String item, String script, int major) {
        if (item.isEmpty()) {
            return;
        }
        String upper = item.toUpperCase(Locale.ROOT);
        if (upper.startsWith("PRIMARY KEY") || upper.startsWith("CONSTRAINT") || upper.startsWith("FOREIGN KEY")
                || upper.startsWith("CHECK")) {
            return;
        }
        boolean unique = upper.startsWith("UNIQUE");
        boolean key = unique || upper.startsWith("KEY") || upper.startsWith("INDEX") || upper.startsWith("FULLTEXT");
        if (key) {
            int open = item.indexOf('(');
            String head = item.substring(0, open);
            String[] words = head.trim().split("\\s+");
            String name = unquote(words[words.length - 1]);
            if (name.equalsIgnoreCase("KEY") || name.equalsIgnoreCase("INDEX")) {
                name = "";
            }
            Key k = new Key(name, unique, parseColumns(item.substring(open + 1, matchParen(item, open))), script);
            table.keys.add(k);
            if (major >= 2) {
                keysAddedSinceV2.add(Map.entry(table, k));
            }
            return;
        }
        table.columns.add(unquote(item.split("\\s+")[0]));
    }

    private static List<String> parseColumns(String text) {
        List<String> columns = new ArrayList<>();
        for (String part : splitTopLevel(text)) {
            String col = part.trim().split("[\\s(]+")[0];
            columns.add(unquote(col));
        }
        return columns;
    }

    private static String unquote(String s) {
        return s.replace("`", "").replace("\"", "").toLowerCase(Locale.ROOT);
    }

    static String stripSqlComments(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'') {
                // 字符串原样保留（处理 '' 转义）
                int j = i + 1;
                while (j < n) {
                    if (sql.charAt(j) == '\\') {
                        j += 2;
                        continue;
                    }
                    if (sql.charAt(j) == '\'') {
                        if (j + 1 < n && sql.charAt(j + 1) == '\'') {
                            j += 2;
                            continue;
                        }
                        break;
                    }
                    j++;
                }
                out.append(sql, i, Math.min(n, j + 1));
                i = j + 1;
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** open 指向 '('，返回配对 ')' 的下标（跳过单引号字符串） */
    static int matchParen(String s, int open) {
        int depth = 0;
        boolean inQuote = false;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuote) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inQuote = false;
                }
                continue;
            }
            if (c == '\'') {
                inQuote = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return s.length();
    }

    /** 按顶层逗号切分（忽略括号、单引号内的逗号） */
    static List<String> splitTopLevel(String s) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean inQuote = false;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inQuote) {
                if (c == '\\') {
                    i++;
                } else if (c == '\'') {
                    inQuote = false;
                }
                continue;
            }
            if (c == '\'') {
                inQuote = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(s.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(s.substring(start));
        return parts;
    }

}
