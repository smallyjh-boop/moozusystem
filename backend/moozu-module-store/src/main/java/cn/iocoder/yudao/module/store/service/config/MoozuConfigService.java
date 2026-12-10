package cn.iocoder.yudao.module.store.service.config;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.BrandConfigDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreConfigDO;
import cn.iocoder.yudao.module.store.dal.mysql.BrandConfigMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreConfigMapper;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;

/**
 * 配置读取与设置（架构方案 9.2 配置注册表，最小可用版）。
 *
 * 读取顺序：门店覆盖（有门店上下文且该项允许 STORE 层）→ 品牌值（允许 BRAND 层）→ 平台默认值。
 * 存储：品牌层 moozu_config_brand（租户级），门店层 moozu_config_store（门店级，只存与品牌层不同的值）。
 * 必须在租户上下文中调用；读门店层需要门店上下文（没有门店上下文时跳过门店层）。
 */
public class MoozuConfigService {

    private final ConfigRegistry registry;
    private final BrandConfigMapper brandMapper;
    private final StoreConfigMapper storeMapper;

    public MoozuConfigService(ConfigRegistry registry, BrandConfigMapper brandMapper, StoreConfigMapper storeMapper) {
        this.registry = registry;
        this.brandMapper = brandMapper;
        this.storeMapper = storeMapper;
    }

    /** 生效值及来源 */
    public record Resolved(String value, ConfigLevel source) {}

    @Data
    public static class Item {
        private String key;
        private String type;
        private String defaultValue;
        private List<String> overridableAt;
        private List<String> enumValues;
        private Long min;
        private Long max;
        private String owner;
        private String description;
        /** 规则确认单分类 */
        private String category;
        /** 中文名 */
        private String name;
        /** 对应 PRODUCT-DECISIONS.md 条目编号 */
        private String decisionRef;
        /** 取值的中文含义 */
        private java.util.Map<String, String> optionLabels;
        /** 品牌层设置的值（未设置为 null） */
        private String brandValue;
        /** 当前门店的覆盖值（未设置或请求未带门店时为 null） */
        private String storeValue;
        private String effectiveValue;
        /** 生效值来源：PLATFORM（默认值）/ BRAND / STORE */
        private String source;
    }

    // ==================== 读取 ====================

    public Resolved resolve(String key) {
        ConfigDefinition def = definition(key);
        return resolve(def, readStore(def), readBrand(def));
    }

    public long getLong(String key) {
        return Long.parseLong(resolve(key).value());
    }

    public int getInt(String key) {
        return Math.toIntExact(getLong(key));
    }

    public boolean getBool(String key) {
        return Boolean.parseBoolean(resolve(key).value());
    }

    public <E extends Enum<E>> E getEnum(String key, Class<E> type) {
        return Enum.valueOf(type, resolve(key).value());
    }

    public String getString(String key) {
        return resolve(key).value();
    }

    /** 列出全部配置项，含当前生效值和来源 */
    public List<Item> list() {
        List<Item> items = new ArrayList<>();
        for (ConfigDefinition def : registry.all()) {
            String brand = readBrand(def);
            String store = readStore(def);
            Resolved r = resolve(def, store, brand);
            Item item = new Item();
            item.setKey(def.key());
            item.setType(def.type().name());
            item.setDefaultValue(def.defaultValue());
            item.setOverridableAt(def.overridableAt().stream().map(Enum::name).sorted().toList());
            item.setEnumValues(def.enumValues());
            item.setMin(def.min());
            item.setMax(def.max());
            item.setOwner(def.owner());
            item.setDescription(def.description());
            item.setCategory(def.category());
            item.setName(def.name());
            item.setDecisionRef(def.decisionRef());
            item.setOptionLabels(def.optionLabels());
            item.setBrandValue(brand);
            item.setStoreValue(store);
            item.setEffectiveValue(r.value());
            item.setSource(r.source().name());
            items.add(item);
        }
        return items;
    }

    // ==================== 设置 ====================

    /**
     * 设置品牌层或门店层的值。门店层只存差异：值与品牌层生效值（品牌值或默认值）相同时删除门店覆盖。
     *
     * @return 设置后的生效值
     */
    public Resolved set(String key, ConfigLevel level, String value) {
        ConfigDefinition def = definition(key);
        checkLevel(def, level);
        String invalid = def.validate(value);
        if (invalid != null) {
            throw exception(CONFIG_VALUE_INVALID, key, invalid);
        }
        String normalized = def.normalize(value);
        if (level == ConfigLevel.BRAND) {
            upsertBrand(key, normalized);
        } else {
            String inherited = resolve(def, null, readBrand(def)).value();
            if (inherited.equals(normalized)) {
                storeMapper.deleteByKey(key);
            } else {
                upsertStore(key, normalized);
            }
        }
        return resolve(key);
    }

    /** 删除品牌层或门店层的覆盖（回落到上一层） */
    public Resolved delete(String key, ConfigLevel level) {
        ConfigDefinition def = definition(key);
        checkLevel(def, level);
        if (level == ConfigLevel.BRAND) {
            brandMapper.deleteByKey(key);
        } else {
            storeMapper.deleteByKey(key);
        }
        return resolve(key);
    }

    // ==================== 内部 ====================

    private ConfigDefinition definition(String key) {
        ConfigDefinition def = registry.get(key);
        if (def == null) {
            throw exception(CONFIG_KEY_NOT_EXISTS, key);
        }
        return def;
    }

    private void checkLevel(ConfigDefinition def, ConfigLevel level) {
        if (level == null || level == ConfigLevel.PLATFORM || !def.overridableAt().contains(level)) {
            throw exception(CONFIG_LEVEL_NOT_ALLOWED, def.key(), level);
        }
        if (level == ConfigLevel.STORE && StoreContextHolder.getStoreId() == null) {
            throw exception(CONFIG_STORE_REQUIRED);
        }
    }

    private static Resolved resolve(ConfigDefinition def, String store, String brand) {
        if (store != null && def.validate(store) == null) {
            return new Resolved(store, ConfigLevel.STORE);
        }
        if (brand != null && def.validate(brand) == null) {
            return new Resolved(brand, ConfigLevel.BRAND);
        }
        return new Resolved(def.defaultValue(), ConfigLevel.PLATFORM);
    }

    private String readBrand(ConfigDefinition def) {
        if (!def.overridableAt().contains(ConfigLevel.BRAND)) {
            return null;
        }
        BrandConfigDO row = brandMapper.selectByKey(def.key());
        return row == null ? null : row.getConfigValue();
    }

    private String readStore(ConfigDefinition def) {
        if (!def.overridableAt().contains(ConfigLevel.STORE) || StoreContextHolder.getStoreId() == null
                || StoreContextHolder.isIgnore()) {
            return null;
        }
        StoreConfigDO row = storeMapper.selectByKey(def.key());
        return row == null ? null : row.getConfigValue();
    }

    private void upsertBrand(String key, String value) {
        BrandConfigDO row = brandMapper.selectByKey(key);
        if (row != null) {
            if (!Objects.equals(row.getConfigValue(), value)) {
                BrandConfigDO update = new BrandConfigDO();
                update.setId(row.getId());
                update.setConfigValue(value);
                brandMapper.updateById(update);
            }
            return;
        }
        BrandConfigDO insert = new BrandConfigDO();
        insert.setConfigKey(key);
        insert.setConfigValue(value);
        try {
            brandMapper.insert(insert);
        } catch (DuplicateKeyException e) {
            // 并发设置同一键：对方先插入，改为更新
            upsertBrand(key, value);
        }
    }

    private void upsertStore(String key, String value) {
        StoreConfigDO row = storeMapper.selectByKey(key);
        if (row != null) {
            if (!Objects.equals(row.getConfigValue(), value)) {
                StoreConfigDO update = new StoreConfigDO();
                update.setId(row.getId());
                update.setConfigValue(value);
                storeMapper.updateById(update);
            }
            return;
        }
        StoreConfigDO insert = new StoreConfigDO();
        insert.setConfigKey(key);
        insert.setConfigValue(value);
        try {
            storeMapper.insert(insert);
        } catch (DuplicateKeyException e) {
            upsertStore(key, value);
        }
    }

}
