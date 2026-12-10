package cn.iocoder.yudao.module.platform.framework;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.web.core.util.WebFrameworkUtils;
import cn.iocoder.yudao.module.platform.api.entitlement.FundOperation;
import cn.iocoder.yudao.module.platform.dal.dataobject.ImpersonationDO;
import cn.iocoder.yudao.module.platform.service.impersonation.ImpersonationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.IMPERSONATION_DENIED;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.IMPERSONATION_EXPIRED;

/**
 * 代登录守卫：识别 scope 为 moozu-impersonation:&lt;编号&gt; 的受限令牌。
 * <ul>
 *     <li>申请不是 ACTIVE、已过期、租户不符 → 拒绝（过期时把申请标为 EXPIRED）</li>
 *     <li>写请求（非 GET）命中禁止前缀（默认含 /admin-api/trade/ 交易与资金、/admin-api/platform/ 防止自我授权、账号权限）
 *     或接口标了 {@link FundOperation} → 拒绝</li>
 *     <li>每个请求（含被拒绝的）写审计到被代登录品牌的审计表（品牌可查）</li>
 * </ul>
 * 手机号脱敏由 {@link ImpersonationResponseAdvice} 处理。
 */
@Slf4j
public class ImpersonationGuardInterceptor implements HandlerInterceptor {

    public static final String ATTR_IMPERSONATION = "moozu.platform.impersonation";
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final ImpersonationService impersonationService;
    private final PlatformProperties properties;
    private final PlatformClock clock;

    public ImpersonationGuardInterceptor(ImpersonationService impersonationService, PlatformProperties properties,
                                         PlatformClock clock) {
        this.impersonationService = impersonationService;
        this.properties = properties;
        this.clock = clock;
    }

    /** 当前登录令牌对应的代登录编号，不是代登录令牌返回 null */
    public static Long impersonationId(LoginUser user) {
        if (user == null || user.getScopes() == null) {
            return null;
        }
        for (String scope : user.getScopes()) {
            if (scope != null && scope.startsWith(ImpersonationService.SCOPE_PREFIX)) {
                try {
                    return Long.valueOf(scope.substring(ImpersonationService.SCOPE_PREFIX.length()));
                } catch (NumberFormatException e) {
                    return -1L; // 伪造的 scope：按不存在处理
                }
            }
        }
        return null;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Long id = impersonationId(SecurityFrameworkUtils.getLoginUser());
        if (id == null) {
            return true;
        }
        ImpersonationDO imp = impersonationService.get(id);
        if (imp == null) {
            throw exception(IMPERSONATION_EXPIRED);
        }
        LocalDateTime now = clock.nowUtc();
        boolean expired = imp.getExpiresAtUtc() == null || !now.isBefore(imp.getExpiresAtUtc());
        if (!ImpersonationService.ACTIVE.equals(imp.getStatus()) || expired
                || !Objects.equals(imp.getBrandTenantId(), TenantContextHolder.getTenantId())) {
            if (ImpersonationService.ACTIVE.equals(imp.getStatus()) && expired) {
                impersonationService.finish(imp, ImpersonationService.EXPIRED, "到达限时");
            }
            audit(request, imp, IMPERSONATION_EXPIRED.getCode(), true, "代登录已结束或已过期");
            throw exception(IMPERSONATION_EXPIRED);
        }
        // 用解码、规范化后的路径（与路由一致）：原始 URI 里 /admin-api/%74rade/... 会绕过前缀黑名单
        String uri = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        if (!READ_METHODS.contains(request.getMethod().toUpperCase())) {
            String reason = null;
            if (SubscriptionGuardInterceptor.startsWithAny(uri, properties.getImpersonation().getDeniedWritePrefixes())) {
                reason = "禁止的写接口前缀";
            } else if (handler instanceof HandlerMethod hm && (hm.hasMethodAnnotation(FundOperation.class)
                    || AnnotatedElementUtils.hasAnnotation(hm.getBeanType(), FundOperation.class))) {
                reason = "资金类操作";
            }
            if (reason != null) {
                audit(request, imp, IMPERSONATION_DENIED.getCode(), true, reason);
                throw exception(IMPERSONATION_DENIED, uri);
            }
        }
        request.setAttribute(ATTR_IMPERSONATION, imp);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        Object attr = request.getAttribute(ATTR_IMPERSONATION);
        if (!(attr instanceof ImpersonationDO imp)) {
            return;
        }
        CommonResult<?> result = WebFrameworkUtils.getCommonResult(request);
        Integer code = result != null ? result.getCode() : (ex != null ? 500 : response.getStatus());
        audit(request, imp, code, false, null);
    }

    private void audit(HttpServletRequest request, ImpersonationDO imp, Integer code, boolean denied, String reason) {
        try {
            impersonationService.audit(imp, request.getMethod(), request.getRequestURI(), request.getQueryString(),
                    StoreContextHolder.getStoreId(), code, denied, reason, ServletUtils.getClientIP(request));
        } catch (RuntimeException e) {
            // 审计失败要报警；这里不吞掉被拒绝的结果，只记录日志
            log.error("[audit][代登录 {} 审计写入失败]", imp.getId(), e);
        }
    }

}
