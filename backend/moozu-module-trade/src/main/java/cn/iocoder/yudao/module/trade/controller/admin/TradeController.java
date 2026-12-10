package cn.iocoder.yudao.module.trade.controller.admin;

import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillQueryService;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.cancel.SessionCancelService;
import cn.iocoder.yudao.module.trade.service.reconcile.ReconcileService;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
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
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 营业接口（门店级，需 store-id 请求头）。所有写操作必须带 idempotencyKey（客户端生成，重试时复用）。
 */
@Tag(name = "管理后台 - 营业（开台、账单、收款、储值、对账）")
@RestController
@RequestMapping("/trade")
@Validated
@StoreRequired
public class TradeController {

    @Resource
    private RoomSessionService sessionService;
    @Resource
    private BillService billService;
    @Resource
    private StoredValueService storedValueService;
    @Resource
    private ReconcileService reconcileService;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private SessionCancelService cancelService;
    @Resource
    private PermissionCommonApi permissionApi;
    @Resource
    private BillQueryService billQueryService;

    @Data
    public static class OpenReq {
        @NotNull private Long roomId;
        @Min(1) private int guestCount = 1;
        /** 可选：开台即绑定会员 */
        private Long memberId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class BindMemberReq {
        @NotNull private Long sessionId;
        /** 为空即解绑 */
        private Long memberId;
    }

    @Data
    public static class TransferReq {
        @NotNull private Long sessionId;
        @NotNull private Long toRoomId;
    }

    @Data
    public static class MergeReq {
        @NotNull private Long targetSessionId;
        @NotNull private Long sourceSessionId;
    }

    @Data
    public static class CancelReq {
        @NotNull private Long sessionId;
        /** 原因：宽限期内无明细时可不填；授权取消必填 */
        @Size(max = 255) private String reason;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class AddItemReq {
        @NotNull private Long sessionId;
        @NotBlank private String itemType;
        @NotBlank private String name;
        @Min(1) private int quantity = 1;
        private long unitPrice;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class VoidItemReq {
        @NotNull private Long itemId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class PayReq {
        @NotNull private Long billId;
        @NotBlank private String method;
        @Positive private long amount;
        private Long svAccountId;
        /** 储值代付：储值账户不属于会话绑定的会员时必须明确为 true（收款记录代付标记） */
        private boolean proxyPay;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class RechargeReq {
        @NotNull private Long memberId;
        @PositiveOrZero private long principal;
        @PositiveOrZero private long bonus;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @PostMapping("/session/open")
    @Operation(summary = "开台")
    @PreAuthorize("@ss.hasPermission('trade:session:operate')")
    public CommonResult<Long> open(@Valid @RequestBody OpenReq req) {
        return success(sessionService.open(req.getRoomId(), req.getGuestCount(), req.getMemberId(),
                req.getIdempotencyKey()));
    }

    @PostMapping("/session/bind-member")
    @Operation(summary = "绑定 / 解绑会员（消费中才能改；结账按会员等级计价，结清后计入会员到店统计）")
    @PreAuthorize("@ss.hasPermission('trade:session:operate')")
    public CommonResult<Boolean> bindMember(@Valid @RequestBody BindMemberReq req) {
        sessionService.bindMember(req.getSessionId(), req.getMemberId());
        return success(true);
    }

    @PostMapping("/session/transfer")
    @Operation(summary = "转房")
    @PreAuthorize("@ss.hasPermission('trade:session:operate')")
    public CommonResult<Boolean> transfer(@Valid @RequestBody TransferReq req) {
        sessionService.transfer(req.getSessionId(), req.getToRoomId());
        return success(true);
    }

    @PostMapping("/session/merge")
    @Operation(summary = "并房")
    @PreAuthorize("@ss.hasPermission('trade:session:operate')")
    public CommonResult<Boolean> merge(@Valid @RequestBody MergeReq req) {
        sessionService.merge(req.getTargetSessionId(), req.getSourceSessionId());
        return success(true);
    }

    @PostMapping("/session/cancel")
    @Operation(summary = "误开台取消：宽限期内且无明细直接取消；否则需店长授权（trade:session:cancel-override）并填原因。不计费，写防飞单审计")
    @PreAuthorize("@ss.hasAnyPermissions('trade:session:operate', 'trade:session:cancel-override')")
    public CommonResult<SessionCancelAuditDO> cancel(@Valid @RequestBody CancelReq req) {
        Long userId = getLoginUserId();
        boolean canOverride = permissionApi.hasAnyPermissions(userId, SessionCancelService.PERMISSION_OVERRIDE);
        return success(cancelService.cancel(req.getSessionId(), req.getReason(), req.getIdempotencyKey(), userId,
                canOverride));
    }

    @GetMapping("/session/cancel-audit/list")
    @Operation(summary = "按营业日查询开台取消记录（防飞单审计）")
    @PreAuthorize("@ss.hasPermission('trade:session:cancel-audit')")
    public CommonResult<List<SessionCancelAuditDO>> cancelAudits(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(cancelService.listByBusinessDate(businessDate));
    }

    @GetMapping("/session/get")
    @Operation(summary = "会话详情：会话、占用段、账单、明细（含并入）、支付")
    @PreAuthorize("@ss.hasPermission('trade:session:query')")
    public CommonResult<Map<String, Object>> get(@RequestParam("id") Long id) {
        RoomSessionDO session = sessionMapper.selectById(id);
        if (session == null) {
            return success(null);
        }
        BillDO bill = billService.getBillBySession(id);
        return success(Map.of(
                "session", session,
                "occupancies", occupancyMapper.selectListBySessions(List.of(id)),
                "bill", bill,
                "items", billService.getItems(id),
                "payments", billService.getPayments(bill.getId())));
    }

    @GetMapping("/bill/page")
    @Operation(summary = "本店按营业日分页列账单（可选状态 OPEN / SETTLING / PAID / CANCELLED / MERGED、包房）；收银各页选账单用")
    @PreAuthorize("@ss.hasAnyPermissions('trade:session:query', 'pay:order:query', 'pay:refund:query', 'pay:groupon:query', 'pay:print:query')")
    public CommonResult<PageResult<BillQueryService.BillRow>> billPage(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "roomId", required = false) Long roomId,
            @Valid PageParam page) {
        return success(billQueryService.page(businessDate, status == null || status.isBlank() ? null : status, roomId, page));
    }

    @PostMapping("/bill/add-item")
    @Operation(summary = "加单（酒水、技师钟、调整）")
    @PreAuthorize("@ss.hasPermission('trade:bill:item')")
    public CommonResult<BillItemDO> addItem(@Valid @RequestBody AddItemReq req) {
        return success(billService.addItem(req.getSessionId(), req.getItemType(), req.getName(),
                req.getQuantity(), req.getUnitPrice(), req.getIdempotencyKey()));
    }

    @PostMapping("/bill/void-item")
    @Operation(summary = "冲销明细（退单）")
    @PreAuthorize("@ss.hasPermission('trade:bill:item')")
    public CommonResult<BillItemDO> voidItem(@Valid @RequestBody VoidItemReq req) {
        return success(billService.voidItem(req.getItemId(), req.getIdempotencyKey()));
    }

    @PostMapping("/bill/start-settle")
    @Operation(summary = "开始结账（之后账单禁止改动）")
    @PreAuthorize("@ss.hasPermission('trade:bill:settle')")
    public CommonResult<BillDO> startSettle(@RequestParam("sessionId") Long sessionId) {
        return success(billService.startSettle(sessionId));
    }

    @PostMapping("/bill/cancel-settle")
    @Operation(summary = "取消结账（未收款时）")
    @PreAuthorize("@ss.hasPermission('trade:bill:settle')")
    public CommonResult<Boolean> cancelSettle(@RequestParam("billId") Long billId) {
        billService.cancelSettle(billId);
        return success(true);
    }

    @PostMapping("/bill/pay")
    @Operation(summary = "收款（现金、储值；可多次部分付款）")
    @PreAuthorize("@ss.hasPermission('trade:bill:settle')")
    public CommonResult<BillPaymentDO> pay(@Valid @RequestBody PayReq req) {
        return success(billService.pay(req.getBillId(), req.getMethod(), req.getAmount(), req.getSvAccountId(),
                req.isProxyPay(), req.getIdempotencyKey()));
    }

    @PostMapping("/sv/recharge")
    @Operation(summary = "储值充值")
    @PreAuthorize("@ss.hasPermission('trade:sv:recharge')")
    public CommonResult<SvLedgerDO> recharge(@Valid @RequestBody RechargeReq req) {
        return success(storedValueService.recharge(req.getMemberId(), req.getPrincipal(), req.getBonus(),
                req.getIdempotencyKey()));
    }

    @GetMapping("/sv/account")
    @Operation(summary = "储值账户")
    @PreAuthorize("@ss.hasPermission('trade:sv:query')")
    public CommonResult<SvAccountDO> account(@RequestParam("memberId") Long memberId) {
        return success(storedValueService.getAccount(memberId));
    }

    @GetMapping("/reconcile/daily")
    @Operation(summary = "每日对账")
    @PreAuthorize("@ss.hasPermission('trade:reconcile:query')")
    public CommonResult<ReconcileService.Report> reconcile(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(reconcileService.daily(businessDate));
    }

}
