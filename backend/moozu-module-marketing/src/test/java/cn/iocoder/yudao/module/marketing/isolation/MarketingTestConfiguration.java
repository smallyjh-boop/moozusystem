package cn.iocoder.yudao.module.marketing.isolation;

import cn.iocoder.yudao.framework.store.config.MoozuStoreAutoConfiguration;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.config.YudaoTenantAutoConfiguration;
import cn.iocoder.yudao.module.marketing.service.MktCouponService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.store.service.identity.GlobalAccountServiceImpl;
import cn.iocoder.yudao.module.store.service.identity.MobileCrypto;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Base64;

/**
 * 营销隔离集成测试：生产同款租户拦截器（下标 0，含写入守卫）+ 门店拦截器；会员服务 + 全局身份 + 优惠券服务。
 * 单元测试开启懒加载，拦截器必须 @Lazy(false)。
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({MktCouponService.class, BrandMemberService.class, GlobalAccountServiceImpl.class})
public class MarketingTestConfiguration {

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
            aes[i] = (byte) (i + 7);
            hmac[i] = (byte) (40 - i);
        }
        return new MobileCrypto(Base64.getEncoder().encodeToString(aes), Base64.getEncoder().encodeToString(hmac));
    }

    @Bean
    public TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

}
