package cn.iocoder.yudao.module.trade.controller.admin;

import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.trade.service.migration.StoreMigrationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 门店迁移：仅平台（租户 1）可用，权限 store:migration:execute 不放进任何租户套餐。
 */
@Tag(name = "平台 - 门店迁移")
@RestController
@RequestMapping("/store/migration")
@Validated
public class StoreMigrationController {

    private static final Long PLATFORM_TENANT_ID = 1L;

    @Resource
    private StoreMigrationService migrationService;

    @PostMapping("/preview")
    @Operation(summary = "预演：不落库，只出核对报告")
    @PreAuthorize("@ss.hasPermission('store:migration:execute')")
    public CommonResult<StoreMigrationService.Report> preview(@RequestBody StoreMigrationService.Request req) {
        checkPlatform();
        return success(migrationService.preview(req));
    }

    @PostMapping("/execute")
    @Operation(summary = "执行迁移（核对不一致则整体回滚）")
    @PreAuthorize("@ss.hasPermission('store:migration:execute')")
    public CommonResult<StoreMigrationService.Report> execute(@RequestBody StoreMigrationService.Request req) {
        checkPlatform();
        return success(migrationService.execute(req));
    }

    private static void checkPlatform() {
        if (!PLATFORM_TENANT_ID.equals(TenantContextHolder.getTenantId())) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "门店迁移只能由平台执行");
        }
    }

}
