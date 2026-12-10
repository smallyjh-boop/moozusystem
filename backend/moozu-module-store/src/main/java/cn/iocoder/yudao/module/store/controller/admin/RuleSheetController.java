package cn.iocoder.yudao.module.store.controller.admin;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.RuleSheetService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 规则确认单（docs/PRODUCT-DECISIONS.md 的可调整规则）：查看、确认整单、确认记录、导出可打印 HTML。
 * 修改规则值用配置接口 /store/config/set、/store/config/delete（品牌层 store:config:update，门店层 store:config:update-store）。
 * 带 store-id 请求头时同时显示该门店的覆盖值和生效值；门店访问权限由门店上下文拦截器校验。
 */
@Tag(name = "管理后台 - 规则确认单")
@RestController
@RequestMapping("/store/rule-sheet")
@Validated
public class RuleSheetController {

    public static final String PERM_CONFIRM_BRAND = "store:rule-sheet:confirm-brand";
    public static final String PERM_CONFIRM_STORE = "store:rule-sheet:confirm-store";

    @Resource
    private RuleSheetService ruleSheetService;
    @Resource
    private PermissionCommonApi permissionApi;

    @Data
    public static class ConfirmReq {
        /** BRAND 品牌确认 / STORE 门店确认（需 store-id 请求头） */
        @NotNull private ConfigLevel level;
        /** 查看时的摘要（Sheet.brandDigest / storeDigest），规则已被改过则拒绝 */
        @Size(max = 64) private String digest;
        @Size(max = 250) private String remark;
    }

    @GetMapping("/get")
    @Operation(summary = "当前整张确认单：按分类列出规则（平台默认、品牌值、门店值、生效值及来源）和最近确认")
    @PreAuthorize("@ss.hasPermission('store:rule-sheet:query')")
    public CommonResult<RuleSheetService.Sheet> get() {
        return success(ruleSheetService.sheet());
    }

    @PostMapping("/confirm")
    @Operation(summary = "确认整单（品牌 / 门店负责人签字，记录每条规则当时的生效值快照，只追加）")
    @PreAuthorize("@ss.hasAnyPermissions('store:rule-sheet:confirm-brand', 'store:rule-sheet:confirm-store')")
    public CommonResult<RuleSheetService.ConfirmView> confirm(@Valid @RequestBody ConfirmReq req) {
        String perm = req.getLevel() == ConfigLevel.STORE ? PERM_CONFIRM_STORE : PERM_CONFIRM_BRAND;
        if (!permissionApi.hasAnyPermissions(getLoginUserId(), perm)) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "没有该层级的确认权限：" + perm);
        }
        return success(ruleSheetService.confirm(req.getLevel(), req.getDigest(), req.getRemark(), getLoginUserId(),
                SecurityFrameworkUtils.getLoginUserNickname()));
    }

    @GetMapping("/confirm/list")
    @Operation(summary = "确认记录：品牌确认 + 当前门店的确认（最近 200 条）")
    @PreAuthorize("@ss.hasPermission('store:rule-sheet:query')")
    public CommonResult<List<RuleSheetService.ConfirmView>> listConfirms() {
        return success(ruleSheetService.listConfirms());
    }

    @GetMapping("/confirm/get")
    @Operation(summary = "确认记录详情（含每条规则的快照）")
    @PreAuthorize("@ss.hasPermission('store:rule-sheet:query')")
    public CommonResult<RuleSheetService.ConfirmView> getConfirm(@RequestParam("id") Long id) {
        return success(ruleSheetService.getConfirm(id));
    }

    @GetMapping("/export")
    @Operation(summary = "导出可打印的 HTML：带 confirmId 导出确认记录，否则导出当前整张单（level=BRAND / STORE）")
    @PreAuthorize("@ss.hasPermission('store:rule-sheet:query')")
    public void export(@RequestParam(value = "confirmId", required = false) Long confirmId,
                       @RequestParam(value = "level", defaultValue = "BRAND") ConfigLevel level,
                       HttpServletResponse response) throws IOException {
        String html = ruleSheetService.exportHtml(confirmId, level);
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }

}
