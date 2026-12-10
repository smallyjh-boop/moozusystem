package cn.iocoder.yudao.module.platform.isolation;

import cn.iocoder.yudao.framework.store.config.MoozuStoreAutoConfiguration;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.config.YudaoTenantAutoConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * 与生产一致的隔离拦截器（租户拦截器 + 写入守卫 + 门店拦截器），同 moozu-module-store 的 IsolationDbTestConfiguration。
 * 单元测试开启了懒加载，这里必须 @Lazy(false)。
 */
@TestConfiguration(proxyBeanMethods = false)
public class PlatformIsolationDbTestConfiguration {

    @Bean
    @Lazy(false)
    public TenantLineInnerInterceptor tenantLineInnerInterceptor(MybatisPlusInterceptor interceptor) {
        return new YudaoTenantAutoConfiguration().tenantLineInnerInterceptor(new TenantProperties(), interceptor);
    }

    @Bean
    @Lazy(false)
    public TenantLineInnerInterceptor storeLineInnerInterceptor(MybatisPlusInterceptor interceptor,
                                                                @Qualifier("tenantLineInnerInterceptor") TenantLineInnerInterceptor tenantLine) {
        return new MoozuStoreAutoConfiguration().storeLineInnerInterceptor(interceptor);
    }

}
