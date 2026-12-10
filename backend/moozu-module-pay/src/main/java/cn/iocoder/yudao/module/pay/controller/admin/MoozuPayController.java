package cn.iocoder.yudao.module.pay.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.CouponInfo;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.ProfitShareReceiver;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import cn.iocoder.yudao.module.pay.service.*;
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

/**
 * 收银：通道收款（主扫 / 被扫）、补单、关单、分账，团购核销与撤销，退款，通道对账单差异，审计。门店级（store-id 请求头）。
 * 所有写操作带 idempotencyKey（客户端生成，重试复用）。
 */
@Tag(name = "管理后台 - 收银（支付通道、团购、退款）")
@RestController
@RequestMapping("/pay")
@Validated
@StoreRequired
public class MoozuPayController {

    @Resource
    private MoozuPayOrderService moozuPayOrderService;
    @Resource
    private MoozuGrouponService moozuGrouponService;
    @Resource
    private MoozuPayRefundService moozuPayRefundService;
    @Resource
    private MoozuPayReconcileService moozuPayReconcileService;
    @Resource
    private MoozuPayAuditService moozuPayAuditService;

    @Data
    public static class CreateOrderReq {
        @NotNull private Long billId;
        @NotBlank private String channel;
        /** NATIVE 主扫（返回二维码）/ MICROPAY 被扫（带顾客付款码） */
        @NotBlank private String payMode;
        @Positive private long amount;
        @Size(max = 64) private String authCode;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class ProfitShareReq {
        @NotBlank private String orderNo;
        @NotEmpty @Valid private List<Receiver> receivers;

        @Data
        public static class Receiver {
            @NotBlank @Size(max = 64) private String account;
            @Positive private long amount;
            @Size(max = 128) private String description;
        }
    }

    @Data
    public static class GrouponPrepareReq {
        @NotBlank private String platform;
        @NotBlank @Size(max = 64) private String code;
    }

    @Data
    public static class GrouponRedeemReq {
        @NotNull private Long billId;
        @NotBlank private String platform;
        @NotBlank @Size(max = 64) private String code;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class GrouponRevokeReq {
        @NotNull private Long grouponId;
        @NotBlank @Size(max = 255) private String reason;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class RefundReq {
        @NotNull private Long billId;
        /** 为空 = 整单（按收款从新到旧分摊） */
        private Long paymentId;
        /** 为空 = 全额（剩余可退全部） */
        @Positive private Long amount;
        @NotBlank @Size(max = 255) private String reason;
        @NotBlank @Size(max = 40) private String idempotencyKey; // 整单退款时每笔收款的幂等键 = 它 + ":" + 收款编号
    }

    public record OrderDetail(MoozuPayOrderDO order, List<MoozuPayNotifyLogDO> notifyLogs,
                              List<MoozuPayProfitShareDO> profitShares) {
    }

    public record RefundOverview(List<MoozuPayRefundDO> refunds, List<MoozuPayRefundableDO> refundable) {
    }

    // ==================== 支付单 ====================

    @PostMapping("/order/create")
    @Operation(summary = "发起通道收款（主扫返回二维码；被扫直接扣款）")
    @PreAuthorize("@ss.hasPermission('pay:order:create')")
    public CommonResult<MoozuPayOrderDO> createOrder(@Valid @RequestBody CreateOrderReq req) {
        return success(moozuPayOrderService.create(req.getBillId(), req.getChannel(), req.getPayMode(), req.getAmount(),
                req.getAuthCode(), req.getIdempotencyKey()));
    }

    @PostMapping("/order/sync")
    @Operation(summary = "主动查询（掉单补单）")
    @PreAuthorize("@ss.hasPermission('pay:order:create')")
    public CommonResult<MoozuPayOrderDO> sync(@RequestParam("orderNo") String orderNo) {
        return success(moozuPayOrderService.sync(orderNo));
    }

    @PostMapping("/order/sync-pending")
    @Operation(summary = "本店全部待补单：支付中 / 待入账的支付单、处理中的退款、待入账的团购核销")
    @PreAuthorize("@ss.hasPermission('pay:order:create')")
    public CommonResult<Map<String, Integer>> syncPending() {
        return success(Map.of("orders", moozuPayOrderService.syncPending(),
                "refunds", moozuPayRefundService.syncProcessing(),
                "groupons", moozuGrouponService.syncPending()));
    }

    @PostMapping("/order/close")
    @Operation(summary = "关单（通道已支付则按成功入账）")
    @PreAuthorize("@ss.hasPermission('pay:order:create')")
    public CommonResult<MoozuPayOrderDO> close(@RequestParam("orderNo") String orderNo) {
        return success(moozuPayOrderService.close(orderNo));
    }

    @GetMapping("/order/get")
    @Operation(summary = "支付单详情（含回调日志、分账）")
    @PreAuthorize("@ss.hasPermission('pay:order:query')")
    public CommonResult<OrderDetail> getOrder(@RequestParam("orderNo") String orderNo) {
        MoozuPayOrderDO order = moozuPayOrderService.requireOrder(orderNo);
        return success(new OrderDetail(order, moozuPayOrderService.notifyLogs(orderNo),
                moozuPayOrderService.profitShares(order.getId())));
    }

    @GetMapping("/order/list-by-bill")
    @Operation(summary = "账单的支付单")
    @PreAuthorize("@ss.hasPermission('pay:order:query')")
    public CommonResult<List<MoozuPayOrderDO>> listOrders(@RequestParam("billId") Long billId) {
        return success(moozuPayOrderService.listByBill(billId));
    }

    @GetMapping("/order/page")
    @Operation(summary = "本店支付单按营业日分页（可选状态 PAYING / SUCCESS / CLOSED / FAILED、通道）")
    @PreAuthorize("@ss.hasPermission('pay:order:query')")
    public CommonResult<PageResult<MoozuPayOrderDO>> pageOrders(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "channel", required = false) String channel,
            @Valid PageParam page) {
        return success(moozuPayOrderService.page(businessDate, blankToNull(status), blankToNull(channel), page));
    }

    @PostMapping("/order/profit-share")
    @Operation(summary = "分账")
    @PreAuthorize("@ss.hasPermission('pay:order:profit-share')")
    public CommonResult<List<MoozuPayProfitShareDO>> profitShare(@Valid @RequestBody ProfitShareReq req) {
        return success(moozuPayOrderService.profitShare(req.getOrderNo(), req.getReceivers().stream()
                .map(r -> new ProfitShareReceiver(r.getAccount(), r.getAmount(), r.getDescription())).toList()));
    }

    // ==================== 团购 ====================

    @PostMapping("/groupon/prepare")
    @Operation(summary = "团购券校验（不核销）")
    @PreAuthorize("@ss.hasPermission('pay:groupon:redeem')")
    public CommonResult<CouponInfo> prepare(@Valid @RequestBody GrouponPrepareReq req) {
        return success(moozuGrouponService.prepare(req.getPlatform(), req.getCode()));
    }

    @PostMapping("/groupon/redeem")
    @Operation(summary = "团购核销（作为收款写入账单）")
    @PreAuthorize("@ss.hasPermission('pay:groupon:redeem')")
    public CommonResult<MoozuPayGrouponDO> redeem(@Valid @RequestBody GrouponRedeemReq req) {
        return success(moozuGrouponService.redeem(req.getBillId(), req.getPlatform(), req.getCode(), req.getIdempotencyKey()));
    }

    @PostMapping("/groupon/revoke")
    @Operation(summary = "撤销核销（整张，走退款：必填原因、写审计）")
    @PreAuthorize("@ss.hasPermission('pay:groupon:revoke')")
    public CommonResult<MoozuPayRefundDO> revoke(@Valid @RequestBody GrouponRevokeReq req) {
        return success(moozuGrouponService.revoke(req.getGrouponId(), req.getReason(), req.getIdempotencyKey()));
    }

    @GetMapping("/groupon/list-by-bill")
    @Operation(summary = "账单的团购核销记录")
    @PreAuthorize("@ss.hasPermission('pay:groupon:query')")
    public CommonResult<List<MoozuPayGrouponDO>> listGroupons(@RequestParam("billId") Long billId) {
        return success(moozuGrouponService.listByBill(billId));
    }

    @GetMapping("/groupon/page")
    @Operation(summary = "本店团购核销记录按营业日分页（可选状态 REDEEMING / REDEEMED / FAILED / REVOKED、平台）")
    @PreAuthorize("@ss.hasPermission('pay:groupon:query')")
    public CommonResult<PageResult<MoozuPayGrouponDO>> pageGroupons(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "platform", required = false) String platform,
            @Valid PageParam page) {
        return success(moozuGrouponService.page(businessDate, blankToNull(status), blankToNull(platform), page));
    }

    // ==================== 退款 ====================

    @PostMapping("/refund/create")
    @Operation(summary = "退款（原路退回；结账中撤销收款 / 已结账退款；必填原因、写审计）")
    @PreAuthorize("@ss.hasPermission('pay:refund:create')")
    public CommonResult<List<MoozuPayRefundDO>> refund(@Valid @RequestBody RefundReq req) {
        if (req.getPaymentId() != null) {
            return success(List.of(moozuPayRefundService.refundPayment(req.getBillId(), req.getPaymentId(), req.getAmount(),
                    req.getReason(), req.getIdempotencyKey())));
        }
        return success(moozuPayRefundService.refundBill(req.getBillId(), req.getAmount(), req.getReason(),
                req.getIdempotencyKey()));
    }

    @GetMapping("/refund/list-by-bill")
    @Operation(summary = "账单的退款与每笔收款的可退余额")
    @PreAuthorize("@ss.hasPermission('pay:refund:query')")
    public CommonResult<RefundOverview> listRefunds(@RequestParam("billId") Long billId) {
        return success(new RefundOverview(moozuPayRefundService.listByBill(billId),
                moozuPayRefundService.refundableByBill(billId)));
    }

    @GetMapping("/refund/page")
    @Operation(summary = "本店退款单按营业日分页（可选状态 PROCESSING / SUCCESS / FAILED、收款方式）")
    @PreAuthorize("@ss.hasPermission('pay:refund:query')")
    public CommonResult<PageResult<MoozuPayRefundDO>> pageRefunds(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "method", required = false) String method,
            @Valid PageParam page) {
        return success(moozuPayRefundService.page(businessDate, blankToNull(status), blankToNull(method), page));
    }

    @GetMapping("/refund/refundable")
    @Operation(summary = "账单每笔收款的可退余额（按收款记录即时计算，从未退过款的收款也返回）")
    @PreAuthorize("@ss.hasPermission('pay:refund:query')")
    public CommonResult<List<MoozuPayRefundableDO>> refundable(@RequestParam("billId") Long billId) {
        return success(moozuPayRefundService.refundableByBill(billId));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    // ==================== 对账 / 审计 ====================

    @GetMapping("/reconcile/statement")
    @Operation(summary = "通道 / 团购平台对账单差异（按营业日）")
    @PreAuthorize("@ss.hasPermission('pay:reconcile:query')")
    public CommonResult<MoozuPayReconcileService.StatementReport> statement(
            @RequestParam("channel") String channel,
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(moozuPayReconcileService.statementDiff(channel, businessDate));
    }

    @GetMapping("/audit/list")
    @Operation(summary = "本店收银审计（退款、撤销核销、现金差额、自动退款）")
    @PreAuthorize("@ss.hasPermission('pay:audit:query')")
    public CommonResult<List<MoozuPayAuditDO>> audits(@RequestParam(value = "action", required = false) String action) {
        return success(moozuPayAuditService.list(StoreContextHolder.getRequiredStoreId(), action));
    }

}
