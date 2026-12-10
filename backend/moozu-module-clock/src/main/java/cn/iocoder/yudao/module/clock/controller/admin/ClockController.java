package cn.iocoder.yudao.module.clock.controller.admin;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.clock.controller.admin.vo.ClockOrderPageItemVO;
import cn.iocoder.yudao.module.clock.controller.admin.vo.ClockOrderPageReqVO;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.clock.dal.dataobject.*;
import cn.iocoder.yudao.module.clock.service.ClockBoardService;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.clock.service.RotationService;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomSeatDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomSeatMapper;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 钟房营业接口（门店级，需 store-id 请求头）：排钟、派钟（轮钟 / 点钟）、上钟、加钟、下钟、退钟、看板、提成、审计。
 * 写操作带 idempotencyKey（客户端生成，重试时复用）。
 */
@Tag(name = "管理后台 - 钟房营业（排钟、派钟、加钟、下钟、看板）")
@RestController
@RequestMapping("/clock")
@Validated
@StoreRequired
public class ClockController {

    public static final String PERMISSION_REFUND_OVERRIDE = "clock:order:refund-override";

    @Resource
    private RotationService rotationService;
    @Resource
    private ClockOrderService orderService;
    @Resource
    private ClockBoardService boardService;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomSeatMapper seatMapper;
    @Resource
    private PermissionCommonApi permissionApi;

    @Data
    public static class WorkStatusReq {
        @NotNull private Long technicianId;
        /** IDLE 上班 / 休息回来；RESTING 休息；OFF 下班 */
        @NotBlank private String workStatus;
    }

    @Data
    public static class DispatchReq {
        @NotNull private Long sessionId;
        @NotNull private Long seatId;
        @NotNull private Long itemId;
        /** 为空 = 轮钟；非空 = 点钟 */
        private Long technicianId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class ExtensionReq {
        @NotNull private Long orderId;
        @Min(1) @Max(10) private int units = 1;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class CancelReq {
        @NotNull private Long orderId;
        @Size(max = 255) private String reason;
    }

    // ==================== 排钟 ====================

    @PostMapping("/rotation/work-status")
    @Operation(summary = "设置技师工作状态：IDLE 上班签到（进入队尾）/ RESTING 休息 / OFF 下班")
    @PreAuthorize("@ss.hasPermission('clock:rotation:manage')")
    public CommonResult<RotationDO> setWorkStatus(@Valid @RequestBody WorkStatusReq req) {
        return success(rotationService.setWorkStatus(req.getTechnicianId(), req.getWorkStatus()));
    }

    @GetMapping("/board")
    @Operation(summary = "钟房看板：每个技师状态、当前钟剩余时间、排队顺序")
    @PreAuthorize("@ss.hasPermission('clock:board:query')")
    public CommonResult<List<ClockBoardService.BoardEntry>> board() {
        return success(boardService.board());
    }

    @GetMapping("/session/seats")
    @Operation(summary = "会话当前包房的客位（派钟时选择）")
    @PreAuthorize("@ss.hasPermission('clock:board:query')")
    public CommonResult<List<RoomSeatDO>> seats(@RequestParam("sessionId") Long sessionId) {
        RoomOccupancyDO occ = occupancyMapper.selectActiveBySession(sessionId);
        if (occ == null) {
            return success(List.of());
        }
        return success(seatMapper.selectList(RoomSeatDO::getRoomId, occ.getRoomId()).stream()
                .sorted(Comparator.comparing(RoomSeatDO::getSeatNo)).toList());
    }

    // ==================== 钟单 ====================

    @PostMapping("/order/dispatch")
    @Operation(summary = "派钟：不带 technicianId 为轮钟（按队列派给会做该项目的空闲技师），带则为点钟")
    @PreAuthorize("@ss.hasPermission('clock:order:operate')")
    public CommonResult<ClockOrderDO> dispatch(@Valid @RequestBody DispatchReq req) {
        return success(orderService.dispatch(req.getSessionId(), req.getSeatId(), req.getItemId(), req.getTechnicianId(),
                req.getIdempotencyKey(), getLoginUserId()));
    }

    @PostMapping("/order/start")
    @Operation(summary = "上钟（开始计时）")
    @PreAuthorize("@ss.hasPermission('clock:order:operate')")
    public CommonResult<ClockOrderDO> start(@RequestParam("orderId") Long orderId) {
        return success(orderService.start(orderId, null));
    }

    @PostMapping("/order/finish")
    @Operation(summary = "下钟：按项目价 ×（1 + 已确认加钟）写账单，按规则计算提成；账单结账中时拒绝")
    @PreAuthorize("@ss.hasPermission('clock:order:operate')")
    public CommonResult<ClockOrderDO> finish(@RequestParam("orderId") Long orderId) {
        return success(orderService.finish(orderId, getLoginUserId(), null));
    }

    @PostMapping("/order/cancel")
    @Operation(summary = "退钟：未上钟或上钟宽限期内直接退；超过需 clock:order:refund-override 并填原因。不计费，写审计")
    @PreAuthorize("@ss.hasAnyPermissions('clock:order:operate', 'clock:order:refund-override')")
    public CommonResult<ClockOrderDO> cancel(@Valid @RequestBody CancelReq req) {
        Long userId = getLoginUserId();
        boolean canOverride = permissionApi.hasAnyPermissions(userId, PERMISSION_REFUND_OVERRIDE);
        return success(orderService.cancel(req.getOrderId(), req.getReason(), userId, canOverride));
    }

    @GetMapping("/order/list")
    @Operation(summary = "会话（含并入的会话）的钟单")
    @PreAuthorize("@ss.hasPermission('clock:board:query')")
    public CommonResult<List<ClockOrderDO>> listBySession(@RequestParam("sessionId") Long sessionId) {
        return success(orderService.listBySession(sessionId));
    }

    @GetMapping("/order/page")
    @Operation(summary = "钟单分页（当前门店）：按营业日区间 / 技师 / 状态（ACTIVE = 进行中）/ 包房筛选，附技师与房号")
    @PreAuthorize("@ss.hasAnyPermissions('clock:order:query', 'clock:board:query')")
    public CommonResult<PageResult<ClockOrderPageItemVO>> page(@Valid ClockOrderPageReqVO req) {
        return success(boardService.orderPage(req));
    }

    @GetMapping("/order/get")
    @Operation(summary = "钟单详情：钟单、加钟请求、提成、审计")
    @PreAuthorize("@ss.hasPermission('clock:board:query')")
    public CommonResult<Map<String, Object>> get(@RequestParam("id") Long id) {
        ClockOrderDO order = orderService.get(id);
        if (order == null) {
            return success(null);
        }
        ClockCommissionDO commission = orderService.getCommission(id);
        return success(Map.of(
                "order", order,
                "extensions", orderService.listExtensions(id),
                "commission", commission != null ? commission : Map.of(),
                "audits", boardService.auditsByOrder(id)));
    }

    // ==================== 加钟 ====================

    @PostMapping("/extension/request")
    @Operation(summary = "发起加钟：返回一次性确认令牌（生成包房二维码），顾客确认后才计费；超时作废")
    @PreAuthorize("@ss.hasPermission('clock:extension:request')")
    public CommonResult<ClockOrderService.ExtensionRequest> requestExtension(@Valid @RequestBody ExtensionReq req) {
        return success(orderService.requestExtension(req.getOrderId(), req.getUnits(), req.getIdempotencyKey(),
                getLoginUserId(), null));
    }

    @PostMapping("/extension/cancel")
    @Operation(summary = "撤回待确认的加钟")
    @PreAuthorize("@ss.hasPermission('clock:extension:request')")
    public CommonResult<Boolean> cancelExtension(@RequestParam("extensionId") Long extensionId) {
        orderService.cancelExtension(extensionId, getLoginUserId());
        return success(true);
    }

    // ==================== 提成与审计 ====================

    @GetMapping("/commission/list")
    @Operation(summary = "按营业日查提成存档（含规则版本与计价过程）")
    @PreAuthorize("@ss.hasPermission('clock:commission:query')")
    public CommonResult<List<ClockCommissionDO>> commissions(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(boardService.commissions(businessDate));
    }

    @GetMapping("/commission/performance")
    @Operation(summary = "技师业绩（本门店，按营业日区间）")
    @PreAuthorize("@ss.hasPermission('clock:commission:query')")
    public CommonResult<ClockBoardService.Performance> performance(
            @RequestParam("technicianId") Long technicianId,
            @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return success(boardService.performance(technicianId, from, to));
    }

    @GetMapping("/audit/list")
    @Operation(summary = "按营业日查钟房防飞单审计（加钟发起/确认/作废、退钟、超时未确认、提前下钟）")
    @PreAuthorize("@ss.hasPermission('clock:audit:query')")
    public CommonResult<List<ClockAuditDO>> audits(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(boardService.audits(businessDate));
    }

}
