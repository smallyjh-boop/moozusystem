package cn.iocoder.yudao.module.device.framework;

import cn.iocoder.yudao.framework.common.enums.WebFilterOrderEnum;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.web.core.handler.GlobalExceptionHandler;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 门店网关身份装配，见 {@link GatewayIdentityFilter} */
@Configuration(proxyBeanMethods = false)
public class GatewayIdentityConfiguration {

    /** 在租户上下文之后（验签要按租户查设备）、Spring Security（-100）之前 */
    @Bean
    public FilterRegistrationBean<GatewayIdentityFilter> gatewayIdentityFilter(DeviceSignatureVerifier verifier,
                                                                               GlobalExceptionHandler globalExceptionHandler) {
        FilterRegistrationBean<GatewayIdentityFilter> bean =
                new FilterRegistrationBean<>(new GatewayIdentityFilter(verifier, globalExceptionHandler));
        bean.setOrder(WebFilterOrderEnum.XSS_FILTER + 1);
        return bean;
    }

    @Bean
    public static BeanPostProcessor gatewayPermissionPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                return "ss".equals(beanName) && bean instanceof SecurityFrameworkService s
                        ? new GatewayPermissionService(s) : bean;
            }
        };
    }

}
