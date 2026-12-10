package cn.iocoder.yudao.module.store.service.config;

import java.util.List;

/** 各业务模块登记自己的配置项：实现本接口并注册为 Spring Bean，由 {@link ConfigRegistry} 汇总 */
public interface ConfigDefinitionProvider {

    List<ConfigDefinition> configDefinitions();

}
