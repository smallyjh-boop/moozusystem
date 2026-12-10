package cn.iocoder.yudao.framework.store.config;

import cn.iocoder.yudao.framework.mybatis.core.util.MyBatisUtils;
import cn.iocoder.yudao.framework.store.core.aop.StoreIgnoreAspect;
import cn.iocoder.yudao.framework.store.core.db.StoreDatabaseInterceptor;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.framework.store.core.web.StoreContextInterceptor;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@AutoConfiguration(afterName = "cn.iocoder.yudao.framework.tenant.config.YudaoTenantAutoConfiguration")
public class MoozuStoreAutoConfiguration {

    /**
     * 门店拦截器放在租户拦截器（下标 0）之后、分页插件之前
     */
    @Bean
    public TenantLineInnerInterceptor storeLineInnerInterceptor(MybatisPlusInterceptor interceptor) {
        TenantLineInnerInterceptor inner = new TenantLineInnerInterceptor(new StoreDatabaseInterceptor());
        // 插在分页插件之前（MyBatis Plus 要求改写 SQL 的拦截器在分页之前）；没有分页插件则放最后
        int index = interceptor.getInterceptors().size();
        for (int i = 0; i < interceptor.getInterceptors().size(); i++) {
            if (interceptor.getInterceptors().get(i) instanceof PaginationInnerInterceptor) {
                index = i;
                break;
            }
        }
        MyBatisUtils.addInterceptor(interceptor, inner, index);
        return inner;
    }

    @Bean
    public MybatisExceptionTranslatorWarmup mybatisExceptionTranslatorWarmup(
            org.springframework.beans.factory.ObjectProvider<org.mybatis.spring.SqlSessionTemplate> templates) {
        return new MybatisExceptionTranslatorWarmup(templates);
    }

    /**
     * PostgreSQL 行级安全：把租户上下文同步到会话变量 app.tenant_id（数据库层第二道防线，见 V2.4.2 迁移）。
     * static：BeanPostProcessor 要尽早注册。
     */
    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "moozu.rls", name = "enable", havingValue = "true")
    public static cn.iocoder.yudao.framework.store.core.rls.TenantRlsDataSourcePostProcessor tenantRlsDataSourcePostProcessor() {
        return new cn.iocoder.yudao.framework.store.core.rls.TenantRlsDataSourcePostProcessor();
    }

    /**
     * 定时任务多实例互斥锁（Redis；没有 StringRedisTemplate 时退化为进程内锁）
     */
    @Bean(destroyMethod = "shutdown")
    public cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock moozuJobLock(
            org.springframework.beans.factory.ObjectProvider<org.springframework.data.redis.core.StringRedisTemplate> redis) {
        return new cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock(redis.getIfAvailable());
    }

    @Bean
    public StoreIgnoreAspect storeIgnoreAspect() {
        return new StoreIgnoreAspect();
    }

    @Bean
    @ConditionalOnBean(StoreAccessChecker.class)
    public StoreContextInterceptor storeContextInterceptor(StoreAccessChecker storeAccessChecker) {
        return new StoreContextInterceptor(storeAccessChecker);
    }

    @Bean
    @ConditionalOnBean(StoreContextInterceptor.class)
    public WebMvcConfigurer storeWebMvcConfigurer(StoreContextInterceptor storeContextInterceptor) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(storeContextInterceptor);
            }
        };
    }

}
