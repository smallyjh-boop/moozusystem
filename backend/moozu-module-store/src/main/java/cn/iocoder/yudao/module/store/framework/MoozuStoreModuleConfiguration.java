package cn.iocoder.yudao.module.store.framework;

import cn.iocoder.yudao.module.store.service.identity.MobileCrypto;
import cn.iocoder.yudao.module.store.service.identity.MoozuIdentityProperties;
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

}
