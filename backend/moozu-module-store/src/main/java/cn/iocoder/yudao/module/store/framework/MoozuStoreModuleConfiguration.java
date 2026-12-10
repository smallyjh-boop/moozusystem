package cn.iocoder.yudao.module.store.framework;

import cn.iocoder.yudao.module.store.dal.mysql.BrandConfigMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreConfigMapper;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.ConfigRegistry;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.identity.MobileCrypto;
import cn.iocoder.yudao.module.store.service.identity.MoozuIdentityProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MoozuIdentityProperties.class)
public class MoozuStoreModuleConfiguration {

    @Bean
    public MobileCrypto mobileCrypto(MoozuIdentityProperties properties) {
        return new MobileCrypto(properties.getMobileAesKey(), properties.getBlindIndexKey());
    }

    /** 配置注册表：汇总各模块的 ConfigDefinitionProvider */
    @Bean
    public ConfigRegistry configRegistry(ObjectProvider<ConfigDefinitionProvider> providers) {
        return new ConfigRegistry(providers.orderedStream().toList());
    }

    @Bean
    public MoozuConfigService moozuConfigService(ConfigRegistry registry, BrandConfigMapper brandMapper,
                                       StoreConfigMapper storeMapper) {
        return new MoozuConfigService(registry, brandMapper, storeMapper);
    }

}
