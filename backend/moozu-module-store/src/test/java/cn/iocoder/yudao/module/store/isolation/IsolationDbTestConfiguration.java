package cn.iocoder.yudao.module.store.isolation;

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
 * 隔离集成测试的 MyBatis 拦截器：与生产一致——租户拦截器在下标 0、租户写入守卫（直接调用 YudaoTenantAutoConfiguration 的注册代码），
 * 门店拦截器由 MoozuStoreAutoConfiguration 的同一段代码插到分页插件之前。
 *
 * 单元测试开启了懒加载，这里必须 @Lazy(false)，否则拦截器不会注册，测试会在"没有隔离"的情况下空跑。
 */
@TestConfiguration(proxyBeanMethods = false)
public class IsolationDbTestConfiguration {

    @Bean
    @Lazy(false)
    public TenantLineInnerInterceptor tenantLineInnerInterceptor(MybatisPlusInterceptor interceptor) {
        // 与生产同一段代码：租户拦截器（下标 0）+ 租户写入守卫
        return new YudaoTenantAutoConfiguration().tenantLineInnerInterceptor(new TenantProperties(), interceptor);
    }

    @Bean
    @Lazy(false)
    public TenantLineInnerInterceptor storeLineInnerInterceptor(MybatisPlusInterceptor interceptor,
                                                                @Qualifier("tenantLineInnerInterceptor") TenantLineInnerInterceptor tenantLine) {
        // 依赖租户拦截器，保证注册顺序：租户 → 门店 → 分页
        return new MoozuStoreAutoConfiguration().storeLineInnerInterceptor(interceptor);
    }

}
