package cn.iocoder.yudao.module.audit.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.module.audit.service.ai.AiReportUsageService;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/** AI 日报大模型用量（品牌级，不带 store-id）：只统计当前用户可访问的门店 */
@Tag(name = "管理后台 - 报表：AI 日报用量")
@RestController
@RequestMapping("/report/ai-usage")
@Validated
@RequireFeature(FeatureKeys.AI_REPORT)
public class AiReportUsageController {

    @Resource
    private AiReportUsageService aiReportUsageService;
    @Resource
    private StoreAccessChecker storeAccessChecker;

    @GetMapping("/summary")
    @Operation(summary = "我可访问的门店在区间内的大模型用量（按门店 × 营业日、按门店、合计；最多 92 天）")
    @PreAuthorize("@ss.hasPermission('report:ai:query')")
    public CommonResult<AiReportUsageService.UsageSummary> summary(
            @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(value = "storeIds", required = false) List<Long> storeIds) {
        return success(aiReportUsageService.summary(storeAccessChecker.getAccessibleStoreIds(getLoginUserId()), storeIds,
                from, to));
    }

}
