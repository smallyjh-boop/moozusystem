package cn.iocoder.yudao.framework.store.core.rls;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;

import javax.sql.DataSource;
import java.sql.Connection;

/**
 * 包装主数据源（dynamic-datasource 的 DynamicRoutingDataSource），让借出的每个连接都经过 {@link TenantRlsConnections}。
 *
 * 使用 CGLIB 子类代理而不是另写一个 DataSource 实现：保持 bean 类型仍是 DynamicRoutingDataSource，
 * 芋道 JdbcUtils 等按类型取 bean 的代码不受影响；@DS 切换、事务资源绑定也都在同一个 bean 上。
 */
public class TenantRlsDataSourcePostProcessor implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof DataSource) || !"dataSource".equals(beanName)) {
            return bean;
        }
        ProxyFactory factory = new ProxyFactory(bean);
        factory.setProxyTargetClass(true);
        factory.addAdvice((MethodInterceptor) invocation -> {
            Object result = invocation.proceed();
            if (invocation.getMethod().getName().equals("getConnection") && result instanceof Connection) {
                return TenantRlsConnections.wrap((Connection) result);
            }
            return result;
        });
        return factory.getProxy(bean.getClass().getClassLoader());
    }

}
