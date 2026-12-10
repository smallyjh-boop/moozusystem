package cn.iocoder.yudao.module.audit.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiDailyReportDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiReportUsageDO;
import cn.iocoder.yudao.module.audit.service.ai.AiDailyReportService;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.REPORT_NOT_EXISTS;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.REPORT_RANGE_INVALID;

/** AI 日报（门店级，需 store-id；套餐功能键 ai-report） */
@Tag(name = "管理后台 - 报表：AI 日报")
@RestController
@RequestMapping("/report/ai")
@Validated
@StoreRequired
@RequireFeature(FeatureKeys.AI_REPORT)
public class AiReportController {

    @Resource
    private AiDailyReportService aiDailyReportService;

    @PostMapping("/generate")
    @Operation(summary = "生成 / 重跑 AI 日报并推送（需先有营业日报汇总；正文不变时不重复推送）")
    @PreAuthorize("@ss.hasPermission('report:ai:generate')")
    public CommonResult<AiDailyReportDO> generate(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(aiDailyReportService.generate(businessDate));
    }

    @PostMapping("/push")
    @Operation(summary = "重新推送某营业日的 AI 日报")
    @PreAuthorize("@ss.hasPermission('report:ai:generate')")
    public CommonResult<AiDailyReportDO> push(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        AiDailyReportDO row = aiDailyReportService.get(businessDate);
        if (row == null) {
            throw exception(REPORT_NOT_EXISTS, businessDate);
        }
        return success(aiDailyReportService.push(row));
    }

    @GetMapping("/get")
    @Operation(summary = "某营业日的 AI 日报")
    @PreAuthorize("@ss.hasPermission('report:ai:query')")
    public CommonResult<AiDailyReportDO> get(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(aiDailyReportService.get(businessDate));
    }

    @GetMapping("/usage-list")
    @Operation(summary = "某营业日的大模型用量逐次记录（生成方式、回退原因、token）")
    @PreAuthorize("@ss.hasPermission('report:ai:query')")
    public CommonResult<List<AiReportUsageDO>> usageList(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(aiDailyReportService.usageList(businessDate));
    }

    @GetMapping("/list")
    @Operation(summary = "区间内的 AI 日报（最多 92 天）")
    @PreAuthorize("@ss.hasPermission('report:ai:query')")
    public CommonResult<List<AiDailyReportDO>> list(
            @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= 92) {
            throw exception(REPORT_RANGE_INVALID, 92);
        }
        return success(aiDailyReportService.range(from, to));
    }

}
