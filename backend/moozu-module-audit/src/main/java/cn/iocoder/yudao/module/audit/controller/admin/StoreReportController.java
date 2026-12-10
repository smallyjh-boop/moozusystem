package cn.iocoder.yudao.module.audit.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.service.report.DayEndService;
import cn.iocoder.yudao.module.audit.service.report.StoreDailyReportService;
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
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.REPORT_RANGE_INVALID;

/** 门店营业日报（门店级，需 store-id）：查询只读汇总表 */
@Tag(name = "管理后台 - 报表：门店营业日报")
@RestController
@RequestMapping("/report/daily")
@Validated
@StoreRequired
public class StoreReportController {

    @Resource
    private StoreDailyReportService storeDailyReportService;
    @Resource
    private DayEndService dayEndService;

    public record DailyView(StoreDailyReportDO report, List<StoreDailyDimDO> dims) {
    }

    @PostMapping("/generate")
    @Operation(summary = "生成 / 重跑营业日报汇总（营业日结束后；幂等）")
    @PreAuthorize("@ss.hasPermission('report:daily:generate')")
    public CommonResult<StoreDailyReportDO> generate(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(storeDailyReportService.generate(businessDate));
    }

    @PostMapping("/day-end/run")
    @Operation(summary = "手工运行日终：账实核对 → 营业日报 → AI 日报（开通 ai-report 时）→ 推送；幂等")
    @PreAuthorize("@ss.hasPermission('report:daily:generate')")
    public CommonResult<DayEndService.DayEndResult> dayEnd(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(dayEndService.run(businessDate));
    }

    @GetMapping("/get")
    @Operation(summary = "某营业日的日报：汇总 + 分维度（收款方式、品类、包房、技师、会员等级、异常类型）")
    @PreAuthorize("@ss.hasPermission('report:daily:query')")
    public CommonResult<DailyView> get(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "dimType", required = false) String dimType) {
        return success(new DailyView(storeDailyReportService.get(businessDate),
                storeDailyReportService.dims(businessDate, dimType)));
    }

    @GetMapping("/list")
    @Operation(summary = "区间内的日报汇总（最多 92 天）")
    @PreAuthorize("@ss.hasPermission('report:daily:query')")
    public CommonResult<List<StoreDailyReportDO>> list(
            @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= 92) {
            throw exception(REPORT_RANGE_INVALID, 92);
        }
        return success(storeDailyReportService.range(from, to));
    }

}
