package cn.iocoder.yudao.module.device.isolation;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.device.dal.dataobject.*;
import cn.iocoder.yudao.module.device.dal.mysql.*;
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
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 设备模块跨租户、跨门店交叉测试（H2）：两个租户 × 两家门店，每家门店一台同编号的继电器（含影子、通电区间、升级任务）。
 * 在 A 的上下文里查不到、改不到 B 的数据（含手写 UPDATE：touch / revoke / rotateKey / markSent / close / markSuccess）；
 * 插入时 tenant_id / store_id 来自上下文。
 */
@Import(DeviceIsolationDbTestConfiguration.class)
class DeviceCrossStoreIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final long[][] STORES = {{11L, 12L}, {21L, 22L}};

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceShadowMapper shadowMapper;
    @Resource
    private DevicePowerIntervalMapper intervalMapper;
    @Resource
    private DeviceUpgradeBatchMapper batchMapper;
    @Resource
    private DeviceUpgradeTaskMapper taskMapper;
    @Resource
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    /** 门店 → 继电器 id / 影子 id / 区间 id / 任务 id */
    private final Map<Long, long[]> rows = new LinkedHashMap<>();
    private final Map<Long, Long> batchByTenant = new HashMap<>();

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        for (int t = 0; t < 2; t++) {
            long tenant = t == 0 ? T1 : T2;
            TenantUtils.execute(tenant, () -> {
                DeviceUpgradeBatchDO b = new DeviceUpgradeBatchDO();
                b.setDeviceType("RELAY");
                b.setTargetVersion("2.0.0");
                b.setPackageUrl("http://x");
                b.setPackageSha256("0".repeat(64));
                b.setGrayPercent(100);
                b.setStatus("ACTIVE");
                batchMapper.insert(b);
                batchByTenant.put(tenant, b.getId());
            });
            for (long store : STORES[t]) {
                rows.put(store, in(tenant, store, () -> seedStore(tenant)));
            }
        }
    }

    private long[] seedStore(long tenant) {
        LocalDateTime now = LocalDateTime.of(2026, 12, 10, 12, 0);
        DeviceDO d = new DeviceDO();
        d.setDeviceCode("relay-01"); // 每家门店同编号
        d.setDeviceType("RELAY");
        d.setStatus(DeviceDO.STATUS_ACTIVE);
        d.setSecretVersion(1);
        d.setCertRevoked(false);
        d.setRoomId(100L);
        d.setRegisteredAtUtc(now);
        d.setStoreId(999L); // 实体上填错门店也不会写进去
        deviceMapper.insert(d);
        DeviceShadowDO s = new DeviceShadowDO();
        s.setDeviceId(d.getId());
        s.setDesiredJson("{\"power\":true}");
        s.setDesiredVersion(1L);
        s.setReportedJson("{}");
        s.setReportedVersion(0L);
        s.setInSync(false);
        s.setLastSentVersion(0L);
        s.setSendCount(0);
        shadowMapper.insert(s);
        DevicePowerIntervalDO i = new DevicePowerIntervalDO();
        i.setDeviceId(d.getId());
        i.setRoomId(100L);
        i.setBusinessDate(LocalDate.of(2026, 12, 10));
        i.setOnAtUtc(now);
        i.setOnDesired(true);
        intervalMapper.insert(i);
        DeviceUpgradeTaskDO task = new DeviceUpgradeTaskDO();
        task.setBatchId(batchByTenant.get(tenant));
        task.setDeviceId(d.getId());
        task.setTargetVersion("2.0.0");
        task.setStatus(DeviceUpgradeTaskDO.STATUS_DISPATCHED);
        task.setDispatchedAtUtc(now);
        taskMapper.insert(task);
        return new long[]{d.getId(), s.getId(), i.getId(), task.getId()};
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private <R> R in(long tenant, long store, Supplier<R> fn) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, fn));
    }

    private Map<String, Object> raw(String table, long id) {
        return jdbc.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id);
    }

    @Test
    void insertTakesTenantAndStoreFromContext() {
        for (int t = 0; t < 2; t++) {
            for (long store : STORES[t]) {
                long[] ids = rows.get(store);
                for (String table : List.of("moozu_device", "moozu_device_shadow", "moozu_device_power_interval",
                        "moozu_device_upgrade_task")) {
                    long id = ids[List.of("moozu_device", "moozu_device_shadow", "moozu_device_power_interval",
                            "moozu_device_upgrade_task").indexOf(table)];
                    Map<String, Object> row = raw(table, id);
                    assertEquals(t == 0 ? T1 : T2, ((Number) row.get("tenant_id")).longValue(), table);
                    assertEquals(store, ((Number) row.get("store_id")).longValue(), table);
                }
            }
        }
    }

    @Test
    void selectsSeeOnlyCurrentStore() {
        long[] a = rows.get(11L);
        in(T1, 11L, () -> {
            assertEquals(1, deviceMapper.selectList().size());
            assertEquals(a[0], deviceMapper.selectByCode("relay-01").getId(), "同编号只命中本店");
            assertEquals(1, shadowMapper.selectListOutOfSync().size());
            assertEquals(1, intervalMapper.selectListByDate(LocalDate.of(2026, 12, 10), null).size());
            assertEquals(1, taskMapper.selectList().size());
            for (long other : List.of(12L, 21L, 22L)) {
                long[] b = rows.get(other);
                assertNull(deviceMapper.selectById(b[0]));
                assertNull(shadowMapper.selectByDeviceId(b[0]));
                assertNull(intervalMapper.selectOpenByDevice(b[0]));
                assertNull(taskMapper.selectById(b[3]));
            }
            return null;
        });
        // 品牌级批次：只看本租户
        TenantUtils.execute(T1, () -> assertEquals(List.of(batchByTenant.get(T1)),
                batchMapper.selectListLatest().stream().map(DeviceUpgradeBatchDO::getId).toList()));
    }

    @Test
    void handWrittenUpdatesCannotTouchOtherStores() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 10, 13, 0);
        for (long other : List.of(12L, 21L, 22L)) {
            long[] b = rows.get(other);
            in(T1, 11L, () -> {
                assertEquals(0, deviceMapper.touch(b[0], now, now.minusSeconds(3), "POLLING"));
                assertEquals(0, deviceMapper.revoke(b[0], "x", now));
                assertEquals(0, deviceMapper.rotateKey(b[0]));
                assertEquals(0, deviceMapper.updateFirmware(b[0], "9"));
                assertEquals(0, shadowMapper.markSent(b[1], 1, now));
                assertEquals(0, intervalMapper.close(b[2], now, 3600));
                assertEquals(0, taskMapper.markSuccess(b[0], "2.0.0", now));
                assertEquals(0, deviceMapper.deleteById(b[0]));
                return null;
            });
            Map<String, Object> dev = raw("moozu_device", b[0]);
            assertEquals("ACTIVE", dev.get("status"));
            assertNull(dev.get("last_seen_at_utc"));
            assertNull(raw("moozu_device_power_interval", b[2]).get("off_at_utc"));
            assertEquals("DISPATCHED", raw("moozu_device_upgrade_task", b[3]).get("status"));
        }
        // 本店自己的可以改
        long[] a = rows.get(11L);
        in(T1, 11L, () -> {
            assertEquals(1, deviceMapper.touch(a[0], now, now.minusSeconds(3), "POLLING"));
            assertEquals(1, intervalMapper.close(a[2], now, 3600));
            assertEquals(1, taskMapper.markSuccess(a[0], "2.0.0", now));
            assertEquals(1, deviceMapper.revoke(a[0], "丢失", now));
            assertEquals(0, deviceMapper.revoke(a[0], "再次", now), "吊销不可重复");
            assertEquals(0, deviceMapper.rotateKey(a[0]), "吊销后不能轮换密钥");
            return null;
        });
    }

}
