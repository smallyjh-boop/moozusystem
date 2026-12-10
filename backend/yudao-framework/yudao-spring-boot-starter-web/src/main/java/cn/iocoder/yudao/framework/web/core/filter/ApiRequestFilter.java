package cn.iocoder.yudao.framework.web.core.filter;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.web.config.WebProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 过滤 /admin-api、/app-api 等 API 请求的过滤器
 *
 * @author 芋道源码
 */
@RequiredArgsConstructor
public abstract class ApiRequestFilter extends OncePerRequestFilter {

    protected final WebProperties webProperties;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // 只过滤 API 请求的地址。
        // moozu 补丁：必须用解码、规范化后的路径判断（与 Spring MVC 路由一致）。原来用 getRequestURI()（未解码），
        // 请求 /%61dmin-api/... 能路由到 /admin-api/... 的接口，却被这里判为"不是 API"，从而绕过租户越权校验（TenantSecurityWebFilter）
        String apiUri = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        return !StrUtil.startWithAny(apiUri, webProperties.getAdminApi().getPrefix(), webProperties.getAppApi().getPrefix());
    }

}
