package cn.iocoder.yudao.module.system.controller.admin.tenant;

import cn.iocoder.yudao.framework.ratelimiter.core.annotation.RateLimiter;
import cn.iocoder.yudao.framework.ratelimiter.core.keyresolver.impl.ClientIpRateLimiterKeyResolver;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import jakarta.annotation.security.PermitAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/**
 * moozu 补丁：登录前不能枚举租户。
 *
 * getSimpleTenantList 原来 @PermitAll + @TenantIgnore（登录前返回全部租户名），改为需登录 + 平台租户查询权限；
 * getTenantIdByName 登录页依赖，保留匿名但按客户端 IP 限流。
 */
class TenantControllerSecurityTest {

    private static Method method(String name, Class<?>... types) throws NoSuchMethodException {
        return TenantController.class.getMethod(name, types);
    }

    @Test
    void simpleTenantListRequiresLoginAndPlatformPermission() throws Exception {
        Method m = method("getSimpleTenantList");
        assertNull(m.getAnnotation(PermitAll.class), "租户列表不能登录前可用");
        assertNull(m.getAnnotation(TenantIgnore.class), "租户列表不能忽略租户校验");
        PreAuthorize preAuthorize = m.getAnnotation(PreAuthorize.class);
        assertNotNull(preAuthorize, "租户列表必须校验权限");
        assertEquals("@ss.hasPermission('system:tenant:query')", preAuthorize.value());
    }

    @Test
    void tenantIdByNameIsRateLimitedPerClientIp() throws Exception {
        Method m = method("getTenantIdByName", String.class);
        RateLimiter rateLimiter = m.getAnnotation(RateLimiter.class);
        assertNotNull(rateLimiter, "登录前按租户名查询必须限流");
        assertEquals(ClientIpRateLimiterKeyResolver.class, rateLimiter.keyResolver());
        assertTrue(rateLimiter.timeUnit().toSeconds(rateLimiter.time()) / rateLimiter.count() >= 6,
                "限流不能比每分钟 10 次更宽松");
    }

}
