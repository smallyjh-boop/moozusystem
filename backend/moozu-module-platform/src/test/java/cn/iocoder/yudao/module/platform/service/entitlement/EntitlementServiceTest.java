package cn.iocoder.yudao.module.platform.service.entitlement;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.platform.api.entitlement.QuotaKey;
import cn.iocoder.yudao.module.platform.dal.dataobject.PlanDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.QuotaOverageDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import cn.iocoder.yudao.module.platform.dal.mysql.PlanMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.QuotaOverageMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.SubscriptionMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.UsageCounterMapper;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.framework.PlatformProperties;
import cn.iocoder.yudao.module.platform.framework.PlatformTenantGuard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Set;

import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 权益：功能 = 套餐 ∪ 单开 − 单关；管理类配额阻断；包房超配额不阻断只记超额；未订阅策略；平台租户不受限 */
class EntitlementServiceTest {

    static final long BRAND = 50L;

    private EntitlementServiceImpl service;
    private SubscriptionMapper subscriptionMapper;
    private QuotaOverageMapper overageMapper;
    private BrandUsageService usageService;
    private PlatformProperties properties;
    private SubscriptionDO sub;

    @BeforeEach
    void setUp() {
        service = new EntitlementServiceImpl();
        subscriptionMapper = mock(SubscriptionMapper.class);
        PlanMapper planMapper = mock(PlanMapper.class);
        overageMapper = mock(QuotaOverageMapper.class);
        usageService = mock(BrandUsageService.class);
        properties = new PlatformProperties();
        ReflectionTestUtils.setField(service, "subscriptionMapper", subscriptionMapper);
        ReflectionTestUtils.setField(service, "planMapper", planMapper);
        ReflectionTestUtils.setField(service, "usageCounterMapper", mock(UsageCounterMapper.class));
        ReflectionTestUtils.setField(service, "overageMapper", overageMapper);
        ReflectionTestUtils.setField(service, "usageService", usageService);
        ReflectionTestUtils.setField(service, "platformProperties", properties);
        ReflectionTestUtils.setField(service, "tenantGuard", new PlatformTenantGuard(properties));
        ReflectionTestUtils.setField(service, "platformClock", new PlatformClock());

        PlanDO plan = new PlanDO();
        plan.setId(7L);
        plan.setFeatures("clock,karaoke");
        when(planMapper.selectById(7L)).thenReturn(plan);
        sub = new SubscriptionDO();
        sub.setId(1L);
        sub.setBrandTenantId(BRAND);
        sub.setPlanId(7L);
        sub.setStatus("ACTIVE");
        sub.setStoreQuota(2);
        sub.setRoomQuota(10);
        sub.setExtraFeatures("ai-report");
        sub.setDisabledFeatures("karaoke");
        sub.setPeriodStartUtc(LocalDateTime.of(2026, 12, 1, 0, 0));
        TenantContextHolder.setTenantId(BRAND);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    void featuresArePlanPlusExtraMinusDisabled() {
        when(subscriptionMapper.selectByBrand(BRAND)).thenReturn(sub);
        assertEquals(Set.of("clock", "ai-report"), service.getFeatures());
        assertTrue(service.hasFeature("clock"));
        assertFalse(service.hasFeature("karaoke"));
        ServiceException e = assertThrows(ServiceException.class, () -> service.checkFeature("marketing"));
        assertEquals(FEATURE_NOT_ENABLED.getCode(), e.getCode());
    }

    @Test
    void storeQuotaBlocksManagementOperation() {
        when(subscriptionMapper.selectByBrand(BRAND)).thenReturn(sub);
        service.beforeCreateStore(1); // 第 2 家可以
        ServiceException e = assertThrows(ServiceException.class, () -> service.beforeCreateStore(2));
        assertEquals(QUOTA_EXCEEDED.getCode(), e.getCode());
    }

    @Test
    void roomOverQuotaNeverBlocksAndRecordsOverage() {
        when(subscriptionMapper.selectByBrand(BRAND)).thenReturn(sub);
        when(usageService.countRooms()).thenReturn(12L);
        when(usageService.countStores()).thenReturn(1L);
        assertDoesNotThrow(() -> service.afterRoomsAdded(99L, 2));
        ArgumentCaptor<QuotaOverageDO> captor = ArgumentCaptor.forClass(QuotaOverageDO.class);
        verify(overageMapper).insert(captor.capture());
        assertEquals("ROOMS", captor.getValue().getQuotaKey());
        assertEquals(10L, captor.getValue().getQuota());
        assertEquals(12L, captor.getValue().getActual());
        assertEquals(99L, captor.getValue().getOccurredStoreId());
        verify(usageService).upsertDaily(same(sub), eq(1), eq(12));
    }

    @Test
    void roomWithinQuotaRecordsNoOverage() {
        when(subscriptionMapper.selectByBrand(BRAND)).thenReturn(sub);
        when(usageService.countRooms()).thenReturn(10L);
        service.afterRoomsAdded(99L, 1);
        verify(overageMapper, never()).insert(any(QuotaOverageDO.class));
    }

    @Test
    void unsubscribedPolicy() {
        when(subscriptionMapper.selectByBrand(BRAND)).thenReturn(null);
        // 默认 DENY：功能全关、不能新增门店
        assertFalse(service.hasFeature("clock"));
        ServiceException e = assertThrows(ServiceException.class, () -> service.beforeCreateStore(0));
        assertEquals(SUBSCRIPTION_REQUIRED.getCode(), e.getCode());
        // ALLOW：不限制
        properties.getEntitlement().setUnsubscribedPolicy("ALLOW");
        assertTrue(service.hasFeature("clock"));
        assertDoesNotThrow(() -> service.beforeCreateStore(100));
        assertNull(service.getQuota(QuotaKey.ROOMS));
    }

    @Test
    void platformTenantIsUnrestricted() {
        TenantContextHolder.setTenantId(1L);
        assertTrue(service.hasFeature("marketing"));
        assertDoesNotThrow(() -> service.checkManagementQuota(QuotaKey.STORES, 1_000));
        verify(subscriptionMapper, never()).selectByBrand(anyLong());
    }

}
