package cn.iocoder.yudao.module.clock.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.RotationDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.service.ClockBoardService;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.clock.service.RotationService;
import cn.iocoder.yudao.module.clock.service.TechnicianService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 技师端（门店级，需 store-id；登录用户必须有技师档案，只能操作自己的钟）：我的当前钟、排队位置、业绩与提成、报钟、上下班。
 */
@Tag(name = "管理后台 - 技师端（我的钟、排队、业绩、报钟）")
@RestController
@RequestMapping("/clock/tech")
@Validated
@StoreRequired
public class ClockTechController {

    @Resource
    private TechnicianService technicianService;
    @Resource
    private RotationService rotationService;
    @Resource
    private ClockOrderService orderService;
    @Resource
    private ClockBoardService boardService;

    @Data
    public static class WorkStatusReq {
        /** IDLE 上班 / 休息回来；RESTING 休息；OFF 下班 */
        @NotBlank private String workStatus;
    }

    @Data
    public static class ExtensionReq {
        @NotNull private Long orderId;
        @Min(1) @Max(10) private int units = 1;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    private TechnicianDO me() {
        return technicianService.validateByUser(getLoginUserId());
    }

    @GetMapping("/my")
    @Operation(summary = "我的状态：工作状态、排队位置（空闲时）、当前钟与剩余时间")
    @PreAuthorize("@ss.hasPermission('clock:tech:self')")
    public CommonResult<ClockBoardService.MyStatus> my() {
        return success(boardService.myStatus(me()));
    }

    @GetMapping("/performance")
    @Operation(summary = "我的今日 / 本月业绩与提成（本门店，按营业日）")
    @PreAuthorize("@ss.hasPermission('clock:tech:self')")
    public CommonResult<ClockBoardService.MyPerformance> performance() {
        return success(boardService.myPerformance(me().getId()));
    }

    @PostMapping("/work-status")
    @Operation(summary = "上班签到 / 休息 / 下班")
    @PreAuthorize("@ss.hasPermission('clock:tech:self')")
    public CommonResult<RotationDO> workStatus(@Valid @RequestBody WorkStatusReq req) {
        return success(rotationService.setWorkStatus(me().getId(), req.getWorkStatus()));
    }

    @PostMapping("/report-start")
    @Operation(summary = "报钟开始（上钟）")
    @PreAuthorize("@ss.hasPermission('clock:tech:self')")
    public CommonResult<ClockOrderDO> reportStart(@RequestParam("orderId") Long orderId) {
        return success(orderService.start(orderId, me().getId()));
    }

    @PostMapping("/report-finish")
    @Operation(summary = "报钟结束（下钟写账单）")
    @PreAuthorize("@ss.hasPermission('clock:tech:self')")
    public CommonResult<ClockOrderDO> reportFinish(@RequestParam("orderId") Long orderId) {
        return success(orderService.finish(orderId, getLoginUserId(), me().getId()));
    }

    @PostMapping("/request-extension")
    @Operation(summary = "发起加钟（顾客确认后才计费）")
    @PreAuthorize("@ss.hasPermission('clock:tech:self')")
    public CommonResult<ClockOrderService.ExtensionRequest> requestExtension(@Valid @RequestBody ExtensionReq req) {
        TechnicianDO me = me();
        return success(orderService.requestExtension(req.getOrderId(), req.getUnits(), req.getIdempotencyKey(),
                getLoginUserId(), me.getId()));
    }

}
