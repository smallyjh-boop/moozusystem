package cn.iocoder.yudao.module.edge.framework;

import jakarta.annotation.Resource;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 注册租约守卫：排在最后，保证门店上下文拦截器（默认顺序 0）先执行 */
@Configuration(proxyBeanMethods = false)
public class EdgeWebConfiguration implements WebMvcConfigurer {

    @Resource
    private EdgeLeaseGuardInterceptor leaseGuardInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(leaseGuardInterceptor).order(Ordered.LOWEST_PRECEDENCE);
    }

}
