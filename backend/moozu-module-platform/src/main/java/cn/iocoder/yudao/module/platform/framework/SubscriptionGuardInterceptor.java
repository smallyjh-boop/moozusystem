package cn.iocoder.yudao.module.platform.framework;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import cn.iocoder.yudao.module.platform.dal.mysql.SubscriptionMapper;
import cn.iocoder.yudao.module.platform.service.billing.SubscriptionStates;
import cn.iocoder.yudao.module.platform.service.billing.SubscriptionStatusService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.SUBSCRIPTION_READONLY;

/**
 * 订阅守卫（接口层，排在门店上下文拦截器之后）：
 * <ol>
 *     <li>按接口前缀映射的功能开关（moozu.platform.entitlement.path-features），给没加 {@code @RequireFeature} 的老接口用</li>
 *     <li>只读：到期且超过宽限期后，写请求（非 GET）被拒绝。门店级请求（带 store-id）在<b>该门店营业日结束后</b>才只读，
 *     不在晚高峰切断营业中的门店；品牌级请求在最后一家门店转只读后才只读。续费后立即恢复。
 *     放行前缀：登录登出、平台接口（续费、看账单、授权代登录）</li>
 * </ol>
 * 平台租户与没有租户上下文的请求不经过这些检查。
 */
public class SubscriptionGuardInterceptor implements HandlerInterceptor {

    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final PlatformProperties properties;
    private final PlatformTenantGuard tenantGuard;
    private final EntitlementApi entitlementApi;
    private final SubscriptionMapper subscriptionMapper;
    private final SubscriptionStatusService statusService;
    private final PlatformClock clock;

    public SubscriptionGuardInterceptor(PlatformProperties properties, PlatformTenantGuard tenantGuard,
                                        EntitlementApi entitlementApi, SubscriptionMapper subscriptionMapper,
                                        SubscriptionStatusService statusService, PlatformClock clock) {
        this.properties = properties;
        this.tenantGuard = tenantGuard;
        this.entitlementApi = entitlementApi;
        this.subscriptionMapper = subscriptionMapper;
        this.statusService = statusService;
        this.clock = clock;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Long tenantId = TenantContextHolder.getTenantId();
        if (tenantId == null || tenantGuard.isPlatformTenant(tenantId)) {
            return true;
        }
        // 用解码、规范化后的路径（与路由一致）：原始 URI 里 /admin-api/%6Baraoke/... 会绕过按前缀的功能键与只读判断
        String uri = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        for (Map.Entry<String, String> e : properties.getEntitlement().getPathFeatures().entrySet()) {
            if (uri.startsWith(e.getKey())) {
                entitlementApi.checkFeature(e.getValue());
            }
        }
        if (READ_METHODS.contains(request.getMethod().toUpperCase()) || startsWithAny(uri,
                properties.getBilling().getReadonlyAllowedPrefixes())) {
            return true;
        }
        SubscriptionDO sub = subscriptionMapper.selectByBrand(tenantId);
        if (sub == null) {
            return true; // 没有订阅就没有到期（功能与配额按 unsubscribed-policy 处理）
        }
        Instant now = clock.now();
        if (now.isBefore(sub.getPaidUntilUtc().toInstant(java.time.ZoneOffset.UTC))
                && !SubscriptionStates.CANCELLED.equals(sub.getStatus())) {
            return true; // 快速路径：未到期
        }
        Long storeId = StoreContextHolder.getStoreId();
        boolean readonly = storeId != null ? statusService.isStoreReadonly(sub, storeId, now)
                : statusService.isBrandReadonly(sub, now);
        if (readonly) {
            throw exception(SUBSCRIPTION_READONLY);
        }
        return true;
    }

    static boolean startsWithAny(String uri, Iterable<String> prefixes) {
        for (String p : prefixes) {
            if (uri.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

}
