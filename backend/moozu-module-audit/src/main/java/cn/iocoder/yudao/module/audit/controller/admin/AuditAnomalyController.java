package cn.iocoder.yudao.module.audit.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.service.anomaly.AnomalyDetectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/** 账实核对异常事件（门店级，需 store-id） */
@Tag(name = "管理后台 - 防飞单：账实核对异常")
@RestController
@RequestMapping("/audit/anomaly")
@Validated
@StoreRequired
public class AuditAnomalyController {

    @Resource
    private AnomalyDetectionService anomalyDetectionService;

    @Data
    public static class HandleReq {
        @NotNull private Long id;
        /** CONFIRMED 确认飞单 / DISMISSED 误报 / RESOLVED 已处理 / OPEN 重新打开 */
        @NotBlank private String status;
        @Size(max = 255) private String note;
    }

    @PostMapping("/run")
    @Operation(summary = "运行账实核对（幂等，可重跑；日终任务也会自动运行）")
    @PreAuthorize("@ss.hasPermission('audit:anomaly:run')")
    public CommonResult<AnomalyDetectionService.RunResult> run(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(anomalyDetectionService.run(businessDate));
    }

    @GetMapping("/list")
    @Operation(summary = "按营业日查询异常事件（可按类型、处理状态过滤）")
    @PreAuthorize("@ss.hasPermission('audit:anomaly:query')")
    public CommonResult<List<AnomalyEventDO>> list(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "status", required = false) String status) {
        return success(anomalyDetectionService.list(businessDate, type, status));
    }

    @PostMapping("/handle")
    @Operation(summary = "处理异常事件：确认飞单 / 误报 / 已处理")
    @PreAuthorize("@ss.hasPermission('audit:anomaly:handle')")
    public CommonResult<AnomalyEventDO> handle(@Valid @RequestBody HandleReq req) {
        return success(anomalyDetectionService.handle(req.getId(), req.getStatus(), req.getNote(), getLoginUserId()));
    }

}
