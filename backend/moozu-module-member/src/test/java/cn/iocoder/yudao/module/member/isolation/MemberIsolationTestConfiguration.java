package cn.iocoder.yudao.module.member.isolation;

import cn.iocoder.yudao.framework.store.config.MoozuStoreAutoConfiguration;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.config.YudaoTenantAutoConfiguration;
import cn.iocoder.yudao.module.member.service.BrandMemberLevelService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.member.service.BrandMemberVisitService;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountServiceImpl;
import cn.iocoder.yudao.module.store.service.identity.MobileCrypto;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;

import java.util.Base64;

/**
 * 会员隔离集成测试：与生产一致的租户拦截器（下标 0）+ 租户写入守卫 + 门店拦截器（同 moozu-module-store 的
 * IsolationDbTestConfiguration），加上会员服务与全局身份服务。懒加载下拦截器必须 @Lazy(false)。
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({BrandMemberService.class, BrandMemberLevelService.class, BrandMemberVisitService.class,
        GlobalAccountServiceImpl.class})
public class MemberIsolationTestConfiguration {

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

    @Bean
    public MobileCrypto mobileCrypto() {
        byte[] aes = new byte[32];
        byte[] hmac = new byte[32];
        for (int i = 0; i < 32; i++) {
            aes[i] = (byte) i;
            hmac[i] = (byte) (31 - i);
        }
        return new MobileCrypto(Base64.getEncoder().encodeToString(aes), Base64.getEncoder().encodeToString(hmac));
    }

}
