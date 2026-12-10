package cn.iocoder.yudao.module.platform.framework;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;

import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.PLATFORM_ONLY;

/**
 * 平台租户判断：平台运营接口除了菜单权限，还要求当前租户就是平台租户（防止品牌套餐误含平台菜单时越权）。
 */
public class PlatformTenantGuard {

    private final PlatformProperties properties;

    public PlatformTenantGuard(PlatformProperties properties) {
        this.properties = properties;
    }

    public boolean isPlatformTenant() {
        return Objects.equals(TenantContextHolder.getTenantId(), properties.getPlatformTenantId());
    }

    public boolean isPlatformTenant(Long tenantId) {
        return Objects.equals(tenantId, properties.getPlatformTenantId());
    }

    public void requirePlatform() {
        if (!isPlatformTenant()) {
            throw exception(PLATFORM_ONLY);
        }
    }

    public Long platformTenantId() {
        return properties.getPlatformTenantId();
    }

}
