package cn.iocoder.yudao.module.member.isolation;

import cn.iocoder.yudao.module.member.api.MemberOpeningBalanceWriter;
import cn.iocoder.yudao.module.member.framework.MemberBenefitConfigKeys;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.member.service.imports.BrandMemberImportService;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 会员补全集成测试：在会员隔离测试配置（生产同款租户 / 门店拦截器）之上加次卡、积分、导入服务；
 * 配置注册表用桩（积分 ROLLING_DAYS 30 天），储值期初流水用记录调用的桩（可切换为失败，演练断点续传）。
 */
@TestConfiguration(proxyBeanMethods = false)
@Import({MemberIsolationTestConfiguration.class, BrandMemberCardService.class, BrandMemberPointsService.class,
        BrandMemberImportService.class})
public class MemberBenefitTestConfiguration {

    /** 储值期初流水桩：记录调用；failing = true 时抛异常 */
    public static class RecordingOpeningWriter implements MemberOpeningBalanceWriter {
        public final List<String> calls = new CopyOnWriteArrayList<>();
        public final AtomicBoolean failing = new AtomicBoolean(false);

        @Override
        public Long writeOpeningInTransaction(Long memberId, long principal, long bonus, String idempotencyKey) {
            if (failing.get()) {
                throw new IllegalStateException("储值服务不可用（演练）");
            }
            calls.add(memberId + ":" + principal + ":" + bonus + ":" + idempotencyKey);
            return 1L;
        }
    }

    @Bean
    public RecordingOpeningWriter recordingOpeningWriter() {
        return new RecordingOpeningWriter();
    }

    @Bean
    public TransactionTemplate transactionTemplate(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

    @Bean
    public MoozuConfigService moozuConfigService() {
        MoozuConfigService config = mock(MoozuConfigService.class);
        when(config.getEnum(MemberBenefitConfigKeys.POINTS_EXPIRY_POLICY, MemberBenefitConfigKeys.PointsExpiryPolicy.class))
                .thenReturn(MemberBenefitConfigKeys.PointsExpiryPolicy.ROLLING_DAYS);
        when(config.getInt(MemberBenefitConfigKeys.POINTS_EXPIRY_DAYS)).thenReturn(30);
        when(config.getEnum(any(), any())).thenAnswer(inv -> {
            if (MemberBenefitConfigKeys.POINTS_EXPIRY_POLICY.equals(inv.getArgument(0))) {
                return MemberBenefitConfigKeys.PointsExpiryPolicy.ROLLING_DAYS;
            }
            return null;
        });
        return config;
    }

}
