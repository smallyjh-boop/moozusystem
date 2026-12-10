package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationAuditDO;
import cn.iocoder.yudao.module.roomsvc.service.ReservationService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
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
import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 预订（门店级，需 store-id）：登记（指定包房或房型）、定金（现金 / 线上通道）、到店转开台、取消、定金抵扣账单、爽约查询。
 * 时间入参为门店当地时间。
 */
@Tag(name = "管理后台 - 预订")
@RestController
@RequestMapping("/service/reservation")
@Validated
@StoreRequired
public class SvcReservationController {

    @Resource
    private ReservationService reservationService;
    @Resource
    private PermissionCommonApi permissionApi;

    public static final String PERMISSION_NO_SHOW_FORCE = "service:reservation:no-show-force";

    @Data
    public static class NoShowReq {
        @NotNull private Long reservationId;
        @NotBlank @Size(max = 200) private String reason;
        /** 未过保留时间时经理强制标记（需 service:reservation:no-show-force） */
        private boolean force;
    }

    @Data
    public static class CreateReq {
        /** 指定包房（与 roomType 二选一，指定包房时以包房房型为准） */
        private Long roomId;
        private String roomType;
        /** 门店当地时间 */
        @NotNull private LocalDateTime startLocal;
        @NotNull private LocalDateTime endLocal;
        @NotBlank @Size(max = 64) private String guestName;
        @Min(1) @Max(200) private int guestCount = 1;
        @Pattern(regexp = "^\\d{1,4}$") private String countryCode;
        @Pattern(regexp = "^\\d{5,15}$") private String mobile;
        private Long memberId;
        @PositiveOrZero private long depositAmount;
        @Size(max = 255) private String remark;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class ArriveReq {
        @NotNull private Long reservationId;
        /** 只订房型的必须指定；指定包房的可改派同房型包房 */
        private Long roomId;
        private Integer guestCount;
    }

    @Data
    public static class CancelReq {
        @NotNull private Long reservationId;
        @Size(max = 200) private String reason;
        /** 已收定金是否退还（false = 没收）；不填按门店配置 service.reservation.freeCancelMinutes（默认一律退） */
        private Boolean refundDeposit;
    }

    @Data
    public static class DepositReq {
        @NotNull private Long reservationId;
        /** CASH 门店现金 / ONLINE 线上支付通道 */
        @NotBlank private String method;
    }

    @Data
    public static class ApplyDepositReq {
        @NotNull private Long reservationId;
        @NotNull private Long billId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @PostMapping("/create")
    @Operation(summary = "登记预订（同一包房同一时段不能重叠；房型按容量）")
    @PreAuthorize("@ss.hasPermission('service:reservation:operate')")
    public CommonResult<ReservationService.ReservationView> create(@Valid @RequestBody CreateReq req) {
        return success(reservationService.create(new ReservationService.CreateCmd(req.getRoomId(), req.getRoomType(),
                req.getStartLocal(), req.getEndLocal(), req.getGuestName(), req.getGuestCount(), req.getCountryCode(),
                req.getMobile(), req.getMemberId(), req.getDepositAmount(), req.getRemark()), getLoginUserId(), req.getIdempotencyKey()));
    }

    @PostMapping("/arrive")
    @Operation(summary = "到店转开台")
    @PreAuthorize("@ss.hasPermission('service:reservation:operate')")
    public CommonResult<ReservationService.ReservationView> arrive(@Valid @RequestBody ArriveReq req) {
        return success(reservationService.arrive(req.getReservationId(), req.getRoomId(), req.getGuestCount()));
    }

    @PostMapping("/cancel")
    @Operation(summary = "取消预订（定金退还或没收）")
    @PreAuthorize("@ss.hasPermission('service:reservation:operate')")
    public CommonResult<ReservationService.ReservationView> cancel(@Valid @RequestBody CancelReq req) {
        return success(reservationService.cancel(req.getReservationId(), req.getReason(), req.getRefundDeposit()));
    }

    @PostMapping("/no-show")
    @Operation(summary = "手动标记爽约（必填原因；须已过保留时间，否则需经理强制权限；定金按配置没收或退回；写审计）")
    @PreAuthorize("@ss.hasAnyPermissions('service:reservation:no-show', 'service:reservation:no-show-force')")
    public CommonResult<ReservationService.ReservationView> noShow(@Valid @RequestBody NoShowReq req) {
        Long userId = getLoginUserId();
        boolean canForce = permissionApi.hasAnyPermissions(userId, PERMISSION_NO_SHOW_FORCE);
        return success(reservationService.markNoShow(req.getReservationId(), req.getReason(), req.isForce(), userId, canForce));
    }

    @GetMapping("/audit/list")
    @Operation(summary = "预订人工操作审计（手动 / 强制标记爽约），可按预订或营业日")
    @PreAuthorize("@ss.hasPermission('service:reservation:query')")
    public CommonResult<List<ReservationAuditDO>> audits(
            @RequestParam(value = "reservationId", required = false) Long reservationId,
            @RequestParam(value = "businessDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(reservationService.audits(reservationId, businessDate));
    }

    @PostMapping("/deposit/collect")
    @Operation(summary = "收定金：现金直接记已收；线上返回支付链接，回调后记已收")
    @PreAuthorize("@ss.hasPermission('service:reservation:deposit')")
    public CommonResult<ReservationService.DepositResult> collect(@Valid @RequestBody DepositReq req) {
        return success(reservationService.collectDeposit(req.getReservationId(), req.getMethod()));
    }

    @PostMapping("/deposit/apply")
    @Operation(summary = "定金抵扣账单（以 RSV_DEPOSIT 方式收款）")
    @PreAuthorize("@ss.hasPermission('service:reservation:deposit')")
    public CommonResult<BillPaymentDO> apply(@Valid @RequestBody ApplyDepositReq req) {
        return success(reservationService.applyDeposit(req.getReservationId(), req.getBillId(), req.getIdempotencyKey()));
    }

    @GetMapping("/list")
    @Operation(summary = "预订列表（按营业日 / 状态 / 手机号）；会先释放超时未到店的预订")
    @PreAuthorize("@ss.hasPermission('service:reservation:query')")
    public CommonResult<List<ReservationService.ReservationView>> list(
            @RequestParam(value = "businessDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "countryCode", required = false) String countryCode,
            @RequestParam(value = "mobile", required = false) String mobile) {
        return success(reservationService.list(businessDate, status, countryCode, mobile));
    }

    @GetMapping("/get")
    @Operation(summary = "预订详情")
    @PreAuthorize("@ss.hasPermission('service:reservation:query')")
    public CommonResult<ReservationService.ReservationView> get(@RequestParam("id") Long id) {
        return success(reservationService.get(id));
    }

    @GetMapping("/no-show-count")
    @Operation(summary = "该手机号在本店的爽约次数")
    @PreAuthorize("@ss.hasPermission('service:reservation:query')")
    public CommonResult<Long> noShowCount(@RequestParam(value = "countryCode", required = false) String countryCode,
                                          @RequestParam("mobile") String mobile) {
        return success(reservationService.noShowCount(countryCode, mobile));
    }

    @GetMapping("/no-show-stats")
    @Operation(summary = "该手机号的爽约次数：本店 + 本品牌所有门店")
    @PreAuthorize("@ss.hasPermission('service:reservation:query')")
    public CommonResult<ReservationService.NoShowStats> noShowStats(
            @RequestParam(value = "countryCode", required = false) String countryCode,
            @RequestParam("mobile") String mobile) {
        return success(reservationService.noShowStats(countryCode, mobile));
    }

}
