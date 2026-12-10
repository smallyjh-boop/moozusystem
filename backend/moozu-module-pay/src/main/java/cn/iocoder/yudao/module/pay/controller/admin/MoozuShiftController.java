package cn.iocoder.yudao.module.pay.controller.admin;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayShiftDO;
import cn.iocoder.yudao.module.pay.service.MoozuCashierShiftService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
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

/** 收银交班（门店级）：上班、当班汇总、交班（现金实点与差额）、修正、营业日汇总（含交易每日对账） */
@Tag(name = "管理后台 - 收银交班")
@RestController
@RequestMapping("/pay/shift")
@Validated
@StoreRequired
public class MoozuShiftController {

    public static final String PERMISSION_AUDIT = "pay:shift:audit";

    @Resource
    private MoozuCashierShiftService moozuCashierShiftService;
    @Resource
    private PermissionCommonApi permissionApi;

    @Data
    public static class OpenReq {
        @PositiveOrZero private long openingFloat;
    }

    @Data
    public static class CloseReq {
        @NotNull private Long shiftId;
        @PositiveOrZero private long countedCash;
        @Size(max = 255) private String diffReason;
    }

    @Data
    public static class AdjustReq {
        @NotNull private Long shiftId;
        @PositiveOrZero private long countedCash;
        @NotBlank @Size(max = 255) private String reason;
    }

    @PostMapping("/open")
    @Operation(summary = "上班（备用金）")
    @PreAuthorize("@ss.hasPermission('pay:shift:operate')")
    public CommonResult<MoozuPayShiftDO> open(@Valid @RequestBody OpenReq req) {
        return success(moozuCashierShiftService.open(req.getOpeningFloat()));
    }

    @GetMapping("/current")
    @Operation(summary = "我的当班与实时汇总")
    @PreAuthorize("@ss.hasPermission('pay:shift:operate')")
    public CommonResult<MoozuCashierShiftService.ShiftView> current() {
        return success(moozuCashierShiftService.current());
    }

    @GetMapping("/get")
    @Operation(summary = "班次详情与汇总")
    @PreAuthorize("@ss.hasPermission('pay:shift:query')")
    public CommonResult<MoozuCashierShiftService.ShiftView> get(@RequestParam("id") Long id) {
        return success(moozuCashierShiftService.get(id));
    }

    @PostMapping("/close")
    @Operation(summary = "交班（实点现金；有差额必填说明，写审计）")
    @PreAuthorize("@ss.hasPermission('pay:shift:operate')")
    public CommonResult<MoozuCashierShiftService.ShiftView> close(@Valid @RequestBody CloseReq req) {
        boolean canAudit = permissionApi.hasAnyPermissions(getLoginUserId(), PERMISSION_AUDIT);
        return success(moozuCashierShiftService.close(req.getShiftId(), req.getCountedCash(), req.getDiffReason(), canAudit));
    }

    @PostMapping("/adjust-cash")
    @Operation(summary = "交班后修正实点现金（店长，写审计前后值）")
    @PreAuthorize("@ss.hasPermission('pay:shift:audit')")
    public CommonResult<MoozuPayShiftDO> adjustCash(@Valid @RequestBody AdjustReq req) {
        return success(moozuCashierShiftService.adjustCash(req.getShiftId(), req.getCountedCash(), req.getReason()));
    }

    @GetMapping("/list")
    @Operation(summary = "营业日的班次")
    @PreAuthorize("@ss.hasPermission('pay:shift:query')")
    public CommonResult<List<MoozuPayShiftDO>> list(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(moozuCashierShiftService.list(businessDate));
    }

    @GetMapping("/daily")
    @Operation(summary = "营业日收银汇总：各班次、按方式合计、未交班收款、交易每日对账")
    @PreAuthorize("@ss.hasPermission('pay:shift:query')")
    public CommonResult<MoozuCashierShiftService.DailySummary> daily(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(moozuCashierShiftService.daily(businessDate));
    }

}
