package cn.iocoder.yudao.module.platform.isolation;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.platform.dal.dataobject.*;
import cn.iocoder.yudao.module.platform.dal.mysql.*;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 平台模块的跨租户交叉测试（H2）：
 * <ul>
 *     <li>品牌级表（代登录审计、超额记录、用量计数）：A 品牌上下文查不到、改不到、删不到 B 的数据；显式写别的租户被写入守卫拒绝；
 *     没有租户上下文直接报错（失败关闭）</li>
 *     <li>平台级表（订阅、代登录申请）：不受租户拦截器影响，按 brand_tenant_id 显式过滤</li>
 *     <li>用量计数原子累加：并发累加不丢</li>
 * </ul>
 */
@Import(PlatformIsolationDbTestConfiguration.class)
class PlatformCrossTenantIsolationTest extends BaseDbUnitTest {

    static final long A = 11L;
    static final long B = 12L;
    static final LocalDateTime PERIOD = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Resource
    private ImpersonationAuditMapper auditMapper;
    @Resource
    private QuotaOverageMapper overageMapper;
    @Resource
    private UsageCounterMapper counterMapper;
    @Resource
    private SubscriptionMapper subscriptionMapper;
    @Resource
    private ImpersonationMapper impersonationMapper;

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
    }

    private ImpersonationAuditDO audit(long impId) {
        ImpersonationAuditDO a = new ImpersonationAuditDO();
        a.setImpersonationId(impId);
        a.setOperatorUserId(1L);
        a.setOperatorName("客服");
        a.setHttpMethod("GET");
        a.setPath("/admin-api/store/store/my-list");
        a.setDenied(false);
        a.setOccurredAtUtc(LocalDateTime.now());
        return a;
    }

    private QuotaOverageDO overage() {
        QuotaOverageDO o = new QuotaOverageDO();
        o.setQuotaKey("ROOMS");
        o.setQuota(10L);
        o.setActual(11L);
        o.setOccurredAtUtc(LocalDateTime.now());
        return o;
    }

    private UsageCounterDO counter() {
        UsageCounterDO c = new UsageCounterDO();
        c.setQuotaKey("SMS");
        c.setPeriodStartUtc(PERIOD);
        c.setUsed(0L);
        return c;
    }

    @Test
    void brandLevelTablesAreIsolated() {
        long[] ids = new long[6];
        TenantUtils.execute(A, () -> {
            auditMapper.insert(audit(100L));
            overageMapper.insert(overage());
            counterMapper.insert(counter());
        });
        TenantUtils.execute(B, () -> {
            ImpersonationAuditDO a = audit(200L);
            auditMapper.insert(a);
            ids[0] = a.getId();
            QuotaOverageDO o = overage();
            overageMapper.insert(o);
            ids[1] = o.getId();
            UsageCounterDO c = counter();
            counterMapper.insert(c);
            ids[2] = c.getId();
        });
        TenantUtils.execute(A, () -> {
            // 查
            assertEquals(1, auditMapper.selectListBySession(null).size());
            assertTrue(auditMapper.selectListBySession(200L).isEmpty(), "A 看到了 B 的代登录审计");
            assertNull(auditMapper.selectById(ids[0]));
            assertEquals(1, overageMapper.selectRecent().size());
            assertNull(overageMapper.selectById(ids[1]));
            assertEquals(0L, counterMapper.selectByKey("SMS", PERIOD).getUsed());
            // 改、删
            QuotaOverageDO upd = new QuotaOverageDO();
            upd.setId(ids[1]);
            upd.setNote("篡改");
            assertEquals(0, overageMapper.updateById(upd));
            assertEquals(0, auditMapper.deleteById(ids[0]));
            // 原子累加只作用于本品牌
            assertEquals(1, counterMapper.increment("SMS", PERIOD, 5));
        });
        TenantUtils.execute(B, () -> {
            assertEquals(0L, counterMapper.selectByKey("SMS", PERIOD).getUsed(), "A 的累加改到了 B");
            assertNull(overageMapper.selectById(ids[1]).getNote());
            assertNotNull(auditMapper.selectById(ids[0]));
        });
    }

    @Test
    void explicitForeignTenantWriteIsRejected() {
        TenantUtils.execute(A, () -> {
            ImpersonationAuditDO a = audit(1L);
            a.setTenantId(B);
            assertThrows(Exception.class, () -> auditMapper.insert(a), "显式写别的租户应被写入守卫拒绝");
        });
    }

    @Test
    void brandLevelTablesFailClosedWithoutTenant() {
        TenantContextHolder.clear();
        assertThrows(Exception.class, () -> overageMapper.selectRecent(), "没有租户上下文必须报错");
    }

    @Test
    void platformLevelTablesFilterByBrandColumnExplicitly() {
        for (long brand : new long[]{A, B}) {
            SubscriptionDO s = new SubscriptionDO();
            s.setBrandTenantId(brand);
            s.setPlanId(1L);
            s.setBillingCycle("MONTH");
            s.setCurrency("CNY");
            s.setStatus("ACTIVE");
            s.setInTrial(false);
            s.setPeriodStartUtc(PERIOD);
            s.setPaidUntilUtc(PERIOD.plusMonths(1));
            s.setGraceDays(7);
            s.setGraceEndUtc(PERIOD.plusMonths(1).plusDays(7));
            s.setExtraFeatures("");
            s.setDisabledFeatures("");
            subscriptionMapper.insert(s);

            ImpersonationDO imp = new ImpersonationDO();
            imp.setBrandTenantId(brand);
            imp.setRequesterUserId(1L);
            imp.setRequesterName("客服");
            imp.setReason("排障");
            imp.setApprovalMode("BRAND_ADMIN");
            imp.setStatus("PENDING");
            imp.setDurationMinutes(30);
            imp.setMaskMobile(true);
            impersonationMapper.insert(imp);
        }
        // 平台级表在任何租户上下文都不被租户拦截器改写，靠 brand_tenant_id 显式过滤
        TenantUtils.execute(A, () -> {
            assertEquals(B, subscriptionMapper.selectByBrand(B).getBrandTenantId());
            assertEquals(1, impersonationMapper.selectListByBrand(A).size());
            assertEquals(A, impersonationMapper.selectListByBrand(A).get(0).getBrandTenantId());
        });
        TenantContextHolder.clear();
        assertEquals(2, subscriptionMapper.selectListNotCancelled().size());
    }

    @Test
    void usageCounterIncrementIsAtomicUnderConcurrency() throws Exception {
        TenantUtils.execute(A, () -> {
            counterMapper.insert(counter());
        });
        int threads = 8;
        int perThread = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            for (int t = 0; t < threads; t++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        TenantUtils.execute(A, () -> {
                            counterMapper.increment("SMS", PERIOD, 2);
                        });
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        TenantUtils.execute(A, () -> assertEquals((long) threads * perThread * 2,
                counterMapper.selectByKey("SMS", PERIOD).getUsed()));
    }

}
