package cn.iocoder.yudao.module.platform.framework;

import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.dal.mysql.SubscriptionMapper;
import cn.iocoder.yudao.module.platform.service.billing.SubscriptionStatusService;
import cn.iocoder.yudao.module.platform.service.impersonation.ImpersonationService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 平台模块装配：时钟、平台租户判断、权益切面、代登录守卫与订阅守卫（都排在门店上下文拦截器之后、租约守卫之前）。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PlatformProperties.class)
public class PlatformModuleConfiguration {

    @Bean
    public PlatformClock platformClock() {
        return new PlatformClock();
    }

    @Bean
    public PlatformTenantGuard platformTenantGuard(PlatformProperties properties) {
        return new PlatformTenantGuard(properties);
    }

    @Bean
    public RequireFeatureAspect requireFeatureAspect(EntitlementApi entitlementApi) {
        return new RequireFeatureAspect(entitlementApi);
    }

    @Bean
    public WebMvcConfigurer platformGuardWebMvcConfigurer(PlatformProperties properties, PlatformTenantGuard tenantGuard,
                                                          ObjectProvider<EntitlementApi> entitlementApi,
                                                          ObjectProvider<SubscriptionMapper> subscriptionMapper,
                                                          ObjectProvider<SubscriptionStatusService> statusService,
                                                          ObjectProvider<ImpersonationService> impersonationService,
                                                          PlatformClock clock) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                // 代登录守卫先于订阅守卫：受限令牌的禁止操作先被拒绝并审计
                registry.addInterceptor(new ImpersonationGuardInterceptor(impersonationService.getObject(), properties, clock))
                        .order(Ordered.LOWEST_PRECEDENCE - 20);
                registry.addInterceptor(new SubscriptionGuardInterceptor(properties, tenantGuard, entitlementApi.getObject(),
                        subscriptionMapper.getObject(), statusService.getObject(), clock))
                        .order(Ordered.LOWEST_PRECEDENCE - 10);
            }
        };
    }

}
