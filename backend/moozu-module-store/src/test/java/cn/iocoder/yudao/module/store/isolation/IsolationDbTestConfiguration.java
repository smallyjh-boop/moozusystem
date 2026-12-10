package cn.iocoder.yudao.module.store.isolation;

import cn.iocoder.yudao.framework.mybatis.core.util.MyBatisUtils;
import cn.iocoder.yudao.framework.store.config.MoozuStoreAutoConfiguration;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.core.db.TenantDatabaseInterceptor;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;

/**
 * 隔离集成测试的 MyBatis 拦截器：与生产一致——租户拦截器在下标 0（同 YudaoTenantAutoConfiguration），
 * 门店拦截器由 MoozuStoreAutoConfiguration 的同一段代码插到分页插件之前。
 *
 * 单元测试开启了懒加载，这里必须 @Lazy(false)，否则拦截器不会注册，测试会在"没有隔离"的情况下空跑。
 */
@TestConfiguration(proxyBeanMethods = false)
public class IsolationDbTestConfiguration {

    @Bean
    @Lazy(false)
    public TenantLineInnerInterceptor tenantLineInnerInterceptor(MybatisPlusInterceptor interceptor) {
        TenantLineInnerInterceptor inner = new TenantLineInnerInterceptor(new TenantDatabaseInterceptor(new TenantProperties()));
        MyBatisUtils.addInterceptor(interceptor, inner, 0);
        return inner;
    }

    @Bean
    @Lazy(false)
    public TenantLineInnerInterceptor storeLineInnerInterceptor(MybatisPlusInterceptor interceptor,
                                                                @Qualifier("tenantLineInnerInterceptor") TenantLineInnerInterceptor tenantLine) {
        // 依赖租户拦截器，保证注册顺序：租户 → 门店 → 分页
        return new MoozuStoreAutoConfiguration().storeLineInnerInterceptor(interceptor);
    }

}
