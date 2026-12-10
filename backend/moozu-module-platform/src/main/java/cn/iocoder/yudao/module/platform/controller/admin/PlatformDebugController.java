package cn.iocoder.yudao.module.platform.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.api.entitlement.QuotaKey;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.framework.PlatformTenantGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 调试：平台时钟与用量模拟。仅本地开发（moozu.debug.clock-enabled=true）加载，仅平台超级管理员可用。生产绝不能开启。
 */
@Tag(name = "调试 - 平台时钟（仅本地开发）")
@RestController
@RequestMapping("/platform/debug")
@ConditionalOnProperty(prefix = "moozu.debug", name = "clock-enabled", havingValue = "true")
public class PlatformDebugController {

    @Resource
    private PlatformClock platformClock;
    @Resource
    private PlatformTenantGuard tenantGuard;
    @Resource
    private EntitlementApi entitlementApi;

    @GetMapping("/clock/now")
    @Operation(summary = "平台时钟当前时间（毫秒）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> now() {
        tenantGuard.requirePlatform();
        return success(platformClock.now().toEpochMilli());
    }

    @PostMapping("/clock/advance")
    @Operation(summary = "平台时钟前拨（分钟）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> advance(@RequestParam("minutes") long minutes) {
        tenantGuard.requirePlatform();
        platformClock.advance(Duration.ofMinutes(minutes));
        return success(platformClock.now().toEpochMilli());
    }

    @PostMapping("/clock/set")
    @Operation(summary = "平台时钟设为某时刻（毫秒）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> set(@RequestParam("epochMillis") long epochMillis) {
        tenantGuard.requirePlatform();
        platformClock.set(Instant.ofEpochMilli(epochMillis));
        return success(platformClock.now().toEpochMilli());
    }

    @PostMapping("/clock/reset")
    @Operation(summary = "平台时钟复位")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> reset() {
        tenantGuard.requirePlatform();
        platformClock.reset();
        return success(platformClock.now().toEpochMilli());
    }

    @PostMapping("/usage/consume")
    @Operation(summary = "模拟某品牌消耗计量配额（短信 / AI 调用）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> consume(@RequestParam("brandTenantId") Long brandTenantId,
                                      @RequestParam("key") QuotaKey key, @RequestParam("amount") long amount) {
        tenantGuard.requirePlatform();
        return success(TenantUtils.execute(brandTenantId, () -> entitlementApi.consume(key, amount)));
    }

}
