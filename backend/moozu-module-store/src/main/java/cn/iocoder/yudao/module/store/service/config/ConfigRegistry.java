package cn.iocoder.yudao.module.store.service.config;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 配置注册表：汇总各模块登记的配置项；键重复直接启动失败 */
public class ConfigRegistry {

    private final Map<String, ConfigDefinition> definitions = new LinkedHashMap<>();

    public ConfigRegistry(Collection<? extends ConfigDefinitionProvider> providers) {
        for (ConfigDefinitionProvider provider : providers) {
            for (ConfigDefinition def : provider.configDefinitions()) {
                String invalid = def.validate(def.defaultValue());
                if (invalid != null) {
                    throw new IllegalStateException("配置项 " + def.key() + " 的默认值不合法：" + invalid);
                }
                if (definitions.putIfAbsent(def.key(), def) != null) {
                    throw new IllegalStateException("配置项重复登记：" + def.key());
                }
            }
        }
    }

    /** 未登记返回 null */
    public ConfigDefinition get(String key) {
        return definitions.get(key);
    }

    public List<ConfigDefinition> all() {
        return List.copyOf(definitions.values());
    }

}
