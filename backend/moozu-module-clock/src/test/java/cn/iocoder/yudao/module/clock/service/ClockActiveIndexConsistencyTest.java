package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V4.5.0 的部分索引 idx_moozu_clock_order_tech_active 只收"进行中"状态的钟单（技师端轮询用）。
 * 它的状态集合必须与 {@link ClockOrderDO#ACTIVE} 一致：代码里新增进行中状态而索引没跟上，查询会退回扫历史（不报错、只变慢）。
 */
class ClockActiveIndexConsistencyTest {

    @Test
    void partialIndexStatusesMatchActive() throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("yudao-server"))) {
            dir = dir.getParent();
        }
        assertNotNull(dir, "找不到 backend 目录");
        String sql = Files.readString(dir.resolve(
                "yudao-server/src/main/resources/db/migration/postgresql/V4.5.0__moozu_perf_index.sql"));
        Matcher m = Pattern.compile("idx_moozu_clock_order_tech_active[^;]*status IN \\(([^)]*)\\)").matcher(sql);
        assertTrue(m.find(), "没找到部分索引定义");
        Set<String> statuses = Arrays.stream(m.group(1).split(","))
                .map(s -> s.trim().replace("'", "")).collect(Collectors.toSet());
        assertEquals(ClockOrderDO.ACTIVE, statuses);
    }

}
