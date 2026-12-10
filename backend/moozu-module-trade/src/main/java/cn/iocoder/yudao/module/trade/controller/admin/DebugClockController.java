package cn.iocoder.yudao.module.trade.controller.admin;

import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 调试时钟：仅本地开发（moozu.debug.clock-enabled=true）加载，仅平台超级管理员可用。生产配置绝不能开启。
 */
@Tag(name = "调试 - 交易时钟（仅本地开发）")
@RestController
@RequestMapping("/trade/debug/clock")
@ConditionalOnProperty(prefix = "moozu.debug", name = "clock-enabled", havingValue = "true")
public class DebugClockController {

    @Resource
    private TradeClock clock;

    @PostMapping("/advance")
    @Operation(summary = "时钟前拨（分钟）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> advance(@RequestParam("minutes") long minutes) {
        checkPlatform();
        clock.advance(Duration.ofMinutes(minutes));
        return success(clock.offsetMillis());
    }

    @PostMapping("/reset")
    @Operation(summary = "时钟复位")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Long> reset() {
        checkPlatform();
        clock.reset();
        return success(0L);
    }

    private static void checkPlatform() {
        if (!Long.valueOf(1L).equals(TenantContextHolder.getTenantId())) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "仅平台可用");
        }
    }

}
