package cn.iocoder.yudao.module.store.controller.admin;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 配置注册表接口（品牌级；带 store-id 请求头时同时读写该门店的覆盖值，门店访问权限由门店上下文拦截器校验）。
 * 权限：品牌层 store:config:update（总部），门店层 store:config:update-store（店长）。
 */
@Tag(name = "管理后台 - 配置项（品牌 / 门店覆盖）")
@RestController
@RequestMapping("/store/config")
@Validated
public class StoreConfigController {

    public static final String PERM_UPDATE_BRAND = "store:config:update";
    public static final String PERM_UPDATE_STORE = "store:config:update-store";

    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private PermissionCommonApi permissionApi;

    @Data
    public static class SetReq {
        @NotBlank @Size(max = 128) private String key;
        /** BRAND / STORE（STORE 需带 store-id 请求头） */
        @NotNull private ConfigLevel level;
        @NotNull @Size(max = 512) private String value;
    }

    @GetMapping("/list")
    @Operation(summary = "列出配置项：类型、默认值、可覆盖层级、品牌值、门店值、生效值及来源")
    @PreAuthorize("@ss.hasPermission('store:config:query')")
    public CommonResult<List<MoozuConfigService.Item>> list() {
        return success(moozuConfigService.list());
    }

    @PostMapping("/set")
    @Operation(summary = "设置品牌级或门店级的值（门店级与品牌值相同时自动删除覆盖）")
    @PreAuthorize("@ss.hasAnyPermissions('store:config:update', 'store:config:update-store')")
    public CommonResult<MoozuConfigService.Resolved> set(@Valid @RequestBody SetReq req) {
        checkLevelPermission(req.getLevel());
        return success(moozuConfigService.set(req.getKey(), req.getLevel(), req.getValue()));
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除品牌级或门店级的覆盖，回落到上一层")
    @PreAuthorize("@ss.hasAnyPermissions('store:config:update', 'store:config:update-store')")
    public CommonResult<MoozuConfigService.Resolved> delete(@RequestParam("key") String key,
                                                       @RequestParam("level") ConfigLevel level) {
        checkLevelPermission(level);
        return success(moozuConfigService.delete(key, level));
    }

    private void checkLevelPermission(ConfigLevel level) {
        String perm = level == ConfigLevel.STORE ? PERM_UPDATE_STORE : PERM_UPDATE_BRAND;
        if (!permissionApi.hasAnyPermissions(getLoginUserId(), perm)) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "没有修改该层级配置的权限：" + perm);
        }
    }

}
