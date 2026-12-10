package cn.iocoder.yudao.framework.store.isolation;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 白名单文件：每行 "键 理由"，# 开头为注释。键的格式由使用方决定（如 类#方法、表名）。
 */
final class Allowlist {

    record Entry(String key, String reason, int line) {
    }

    final String resource;
    final Map<String, Entry> entries = new LinkedHashMap<>();
    final List<String> errors = new ArrayList<>();

    private Allowlist(String resource) {
        this.resource = resource;
    }

    static Allowlist load(String resource) {
        Allowlist list = new Allowlist(resource);
        try (InputStream in = Allowlist.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("找不到白名单文件 " + resource);
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            int no = 0;
            while ((line = reader.readLine()) != null) {
                no++;
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                String[] parts = trimmed.split("\\s+", 2);
                String reason = parts.length > 1 ? parts[1].trim() : "";
                if (reason.isEmpty()) {
                    list.errors.add(resource + ":" + no + " 缺少理由：" + parts[0]);
                }
                if (list.entries.put(parts[0], new Entry(parts[0], reason, no)) != null) {
                    list.errors.add(resource + ":" + no + " 重复登记：" + parts[0]);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return list;
    }

    boolean contains(String key) {
        return entries.containsKey(key);
    }

    String reason(String key) {
        Entry e = entries.get(key);
        return e == null ? null : e.reason();
    }

}
