package cn.iocoder.yudao.module.store.service.config;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.store.dal.dataobject.BrandConfigDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreConfigDO;
import cn.iocoder.yudao.module.store.dal.mysql.BrandConfigMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreConfigMapper;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 配置注册表：解析顺序（门店 → 品牌 → 默认值）、层级限制、取值校验、门店只存差异、删除覆盖。
 * Mapper 用内存 Map 模拟（品牌层一份、门店层按门店分份）。
 */
class MoozuConfigServiceTest {

    enum Strategy { A, B, C }

    static final String GRACE = "t.grace";
    static final String STRATEGY = "t.strategy";
    static final String FIXED = "t.fixed";

    private final Map<String, String> brand = new HashMap<>();
    private final Map<Long, Map<String, String>> stores = new HashMap<>();
    private MoozuConfigService service;

    private Map<String, String> currentStore() {
        Long storeId = cn.iocoder.yudao.framework.store.core.context.StoreContextHolder.getRequiredStoreId();
        return stores.computeIfAbsent(storeId, k -> new HashMap<>());
    }

    @BeforeEach
    void setUp() {
        ConfigRegistry registry = new ConfigRegistry(List.of(() -> List.of(
                ConfigDefinition.ofInt(GRACE, 5, 0, 60, Set.of(ConfigLevel.BRAND, ConfigLevel.STORE), "交易", "宽限分钟"),
                ConfigDefinition.ofEnum(STRATEGY, Strategy.A, Set.of(ConfigLevel.BRAND), "交易", "策略"),
                ConfigDefinition.ofInt(FIXED, 1, 0, 10, Set.of(), "平台", "不可覆盖"))));

        BrandConfigMapper brandMapper = mock(BrandConfigMapper.class);
        when(brandMapper.selectByKey(anyString())).thenAnswer(inv -> {
            String v = brand.get(inv.<String>getArgument(0));
            if (v == null) {
                return null;
            }
            BrandConfigDO row = new BrandConfigDO();
            row.setId((long) inv.<String>getArgument(0).hashCode());
            row.setConfigKey(inv.getArgument(0));
            row.setConfigValue(v);
            return row;
        });
        when(brandMapper.insert(any(BrandConfigDO.class))).thenAnswer(inv -> {
            BrandConfigDO row = inv.getArgument(0);
            brand.put(row.getConfigKey(), row.getConfigValue());
            return 1;
        });
        when(brandMapper.updateById(any(BrandConfigDO.class))).thenAnswer(inv -> {
            BrandConfigDO row = inv.getArgument(0);
            brand.replaceAll((k, v) -> k.hashCode() == row.getId() ? row.getConfigValue() : v);
            return 1;
        });
        when(brandMapper.deleteByKey(anyString())).thenAnswer(inv -> brand.remove(inv.<String>getArgument(0)) != null ? 1 : 0);

        StoreConfigMapper storeMapper = mock(StoreConfigMapper.class);
        when(storeMapper.selectByKey(anyString())).thenAnswer(inv -> {
            String v = currentStore().get(inv.<String>getArgument(0));
            if (v == null) {
                return null;
            }
            StoreConfigDO row = new StoreConfigDO();
            row.setId((long) inv.<String>getArgument(0).hashCode());
            row.setConfigKey(inv.getArgument(0));
            row.setConfigValue(v);
            return row;
        });
        when(storeMapper.insert(any(StoreConfigDO.class))).thenAnswer(inv -> {
            StoreConfigDO row = inv.getArgument(0);
            currentStore().put(row.getConfigKey(), row.getConfigValue());
            return 1;
        });
        when(storeMapper.updateById(any(StoreConfigDO.class))).thenAnswer(inv -> {
            StoreConfigDO row = inv.getArgument(0);
            currentStore().replaceAll((k, v) -> k.hashCode() == row.getId() ? row.getConfigValue() : v);
            return 1;
        });
        when(storeMapper.deleteByKey(anyString())).thenAnswer(inv -> currentStore().remove(inv.<String>getArgument(0)) != null ? 1 : 0);

        service = new MoozuConfigService(registry, brandMapper, storeMapper);
    }

    private static int code(Runnable r) {
        return assertThrows(ServiceException.class, r::run).getCode();
    }

    @Test
    void defaultWhenNothingSet() {
        assertEquals(new MoozuConfigService.Resolved("5", ConfigLevel.PLATFORM), service.resolve(GRACE));
        assertEquals(5, StoreUtils.execute(1L, () -> service.getInt(GRACE)));
        assertEquals(Strategy.A, service.getEnum(STRATEGY, Strategy.class));
    }

    @Test
    void resolutionOrderStoreThenBrandThenDefault() {
        service.set(GRACE, ConfigLevel.BRAND, "10");
        assertEquals(new MoozuConfigService.Resolved("10", ConfigLevel.BRAND), service.resolve(GRACE), "无门店上下文：品牌值");
        StoreUtils.execute(1L, () -> {
            assertEquals(ConfigLevel.BRAND, service.resolve(GRACE).source(), "门店未覆盖：继承品牌");
            service.set(GRACE, ConfigLevel.STORE, "3");
            assertEquals(new MoozuConfigService.Resolved("3", ConfigLevel.STORE), service.resolve(GRACE));
        });
        StoreUtils.execute(2L, () -> assertEquals(10, service.getInt(GRACE), "其他门店不受影响"));
        assertEquals(10, service.getInt(GRACE), "品牌层不受门店覆盖影响");

        service.delete(GRACE, ConfigLevel.BRAND);
        StoreUtils.execute(1L, () -> assertEquals(3, service.getInt(GRACE), "删品牌值后门店覆盖仍生效"));
        StoreUtils.execute(2L, () -> assertEquals(new MoozuConfigService.Resolved("5", ConfigLevel.PLATFORM), service.resolve(GRACE)));
        StoreUtils.execute(1L, () -> {
            service.delete(GRACE, ConfigLevel.STORE);
            assertEquals(ConfigLevel.PLATFORM, service.resolve(GRACE).source(), "删门店覆盖后回落默认值");
        });
    }

    @Test
    void storeOnlyKeepsDifferences() {
        service.set(GRACE, ConfigLevel.BRAND, "8");
        StoreUtils.execute(1L, () -> {
            service.set(GRACE, ConfigLevel.STORE, "6");
            assertEquals("6", stores.get(1L).get(GRACE));
            MoozuConfigService.Resolved r = service.set(GRACE, ConfigLevel.STORE, " 8 ");
            assertFalse(stores.get(1L).containsKey(GRACE), "与品牌值相同：删除门店覆盖");
            assertEquals(new MoozuConfigService.Resolved("8", ConfigLevel.BRAND), r);
        });
    }

    @Test
    void levelRestrictions() {
        assertEquals(CONFIG_LEVEL_NOT_ALLOWED.getCode(),
                code(() -> StoreUtils.execute(1L, () -> service.set(STRATEGY, ConfigLevel.STORE, "B"))),
                "储值拆分策略只允许品牌层");
        assertEquals(CONFIG_LEVEL_NOT_ALLOWED.getCode(), code(() -> service.set(FIXED, ConfigLevel.BRAND, "2")));
        assertEquals(CONFIG_LEVEL_NOT_ALLOWED.getCode(), code(() -> service.set(GRACE, ConfigLevel.PLATFORM, "2")));
        assertEquals(CONFIG_STORE_REQUIRED.getCode(), code(() -> service.set(GRACE, ConfigLevel.STORE, "2")),
                "门店层必须有门店上下文");
        assertEquals(CONFIG_KEY_NOT_EXISTS.getCode(), code(() -> service.set("nope", ConfigLevel.BRAND, "1")));
    }

    @Test
    void valueValidation() {
        assertEquals(CONFIG_VALUE_INVALID.getCode(), code(() -> service.set(GRACE, ConfigLevel.BRAND, "abc")));
        assertEquals(CONFIG_VALUE_INVALID.getCode(), code(() -> service.set(GRACE, ConfigLevel.BRAND, "61")));
        assertEquals(CONFIG_VALUE_INVALID.getCode(), code(() -> service.set(GRACE, ConfigLevel.BRAND, "-1")));
        assertEquals(CONFIG_VALUE_INVALID.getCode(), code(() -> service.set(STRATEGY, ConfigLevel.BRAND, "D")));
        service.set(STRATEGY, ConfigLevel.BRAND, "C");
        assertEquals(Strategy.C, service.getEnum(STRATEGY, Strategy.class));
        // 库里存了非法值（如手工改库、注册表收紧范围）：跳过该层，回落下一层
        brand.put(GRACE, "999");
        assertEquals(new MoozuConfigService.Resolved("5", ConfigLevel.PLATFORM), service.resolve(GRACE));
    }

    @Test
    void listShowsEffectiveValueAndSource() {
        service.set(GRACE, ConfigLevel.BRAND, "7");
        StoreUtils.execute(1L, () -> {
            service.set(GRACE, ConfigLevel.STORE, "2");
            Map<String, MoozuConfigService.Item> items = new HashMap<>();
            service.list().forEach(i -> items.put(i.getKey(), i));
            MoozuConfigService.Item grace = items.get(GRACE);
            assertEquals("7", grace.getBrandValue());
            assertEquals("2", grace.getStoreValue());
            assertEquals("2", grace.getEffectiveValue());
            assertEquals("STORE", grace.getSource());
            assertEquals(List.of("BRAND", "STORE"), grace.getOverridableAt());
            assertEquals("PLATFORM", items.get(STRATEGY).getSource());
            assertEquals(List.of("A", "B", "C"), items.get(STRATEGY).getEnumValues());
        });
        MoozuConfigService.Item graceNoStore = service.list().stream().filter(i -> i.getKey().equals(GRACE)).findFirst().orElseThrow();
        assertNull(graceNoStore.getStoreValue());
        assertEquals("BRAND", graceNoStore.getSource());
    }

    @Test
    void registryRejectsDuplicatesAndBadDefaults() {
        ConfigDefinition d = ConfigDefinition.ofInt("x", 1, 0, 9, Set.of(ConfigLevel.BRAND), "o", "d");
        assertThrows(IllegalStateException.class, () -> new ConfigRegistry(List.of(() -> List.of(d, d))));
        assertThrows(IllegalStateException.class, () -> new ConfigRegistry(List.of(() -> List.of(
                ConfigDefinition.ofInt("y", 99, 0, 9, Set.of(ConfigLevel.BRAND), "o", "d")))));
        assertThrows(IllegalArgumentException.class, () ->
                ConfigDefinition.ofInt("z", 1, 0, 9, Set.of(ConfigLevel.PLATFORM), "o", "d"));
    }
}
