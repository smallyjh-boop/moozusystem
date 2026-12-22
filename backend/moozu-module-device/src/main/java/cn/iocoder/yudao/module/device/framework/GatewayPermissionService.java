package cn.iocoder.yudao.module.device.framework;

import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import lombok.RequiredArgsConstructor;

/**
 * 权限判断包一层：网关身份没有员工角色，能访问哪些接口由 {@link GatewayIdentityFilter} 的白名单决定，到这里直接放行；
 * 其他用户照旧。
 */
@RequiredArgsConstructor
public class GatewayPermissionService implements SecurityFrameworkService {

    private final SecurityFrameworkService delegate;

    static boolean isGateway() {
        LoginUser user = SecurityFrameworkUtils.getLoginUser();
        return user != null && user.getInfo() != null && user.getInfo().containsKey(GatewayIdentityFilter.INFO_KEY_GATEWAY);
    }

    @Override
    public boolean hasPermission(String permission) {
        return isGateway() || delegate.hasPermission(permission);
    }

    @Override
    public boolean hasAnyPermissions(String... permissions) {
        return isGateway() || delegate.hasAnyPermissions(permissions);
    }

    @Override
    public boolean hasRole(String role) {
        return delegate.hasRole(role);
    }

    @Override
    public boolean hasAnyRoles(String... roles) {
        return delegate.hasAnyRoles(roles);
    }

    @Override
    public boolean hasScope(String scope) {
        return delegate.hasScope(scope);
    }

    @Override
    public boolean hasAnyScopes(String... scope) {
        return delegate.hasAnyScopes(scope);
    }

}
