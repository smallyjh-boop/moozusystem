package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcCallDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcStoreSkuDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcTicketDO;
import cn.iocoder.yudao.module.roomsvc.service.*;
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

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.ORDER_IDEMPOTENCY_CONFLICT;

/**
 * 包房服务营业接口（门店级，需 store-id 请求头）：门店菜单设置、包房二维码、员工代下单、出品、呼叫。
 * 写操作带 idempotencyKey（客户端生成，重试时复用）。
 */
@Tag(name = "管理后台 - 包房服务（门店：菜单设置、二维码、代下单、出品、呼叫）")
@RestController
@RequestMapping("/service")
@Validated
@StoreRequired
public class SvcStoreController {

    @Resource
    private SvcMenuService svcMenuService;
    @Resource
    private SvcGuestService svcGuestService;
    @Resource
    private SvcOrderService svcOrderService;
    @Resource
    private SvcCallService svcCallService;

    // ==================== 门店菜单 ====================

    @Data
    public static class StoreSkuReq {
        @NotNull private Long skuId;
        private Boolean onShelf;
        private Boolean soldOut;
        @PositiveOrZero private Long priceOverride;
        /** true = 恢复品牌价 */
        private boolean clearPrice;
    }

    @GetMapping("/store-menu")
    @Operation(summary = "本店可售菜单（品牌启用 ∩ 本店上架；门店价优先；售罄标记）")
    @PreAuthorize("@ss.hasPermission('service:menu:query')")
    public CommonResult<List<SvcMenuService.MenuCategory>> storeMenu() {
        return success(svcMenuService.storeMenu());
    }

    @PostMapping("/store-menu/set")
    @Operation(summary = "本店上下架 / 售罄 / 门店价")
    @PreAuthorize("@ss.hasPermission('service:menu:store')")
    public CommonResult<SvcStoreSkuDO> setStoreSku(@Valid @RequestBody StoreSkuReq req) {
        return success(svcMenuService.setStoreSku(req.getSkuId(), req.getOnShelf(), req.getSoldOut(), req.getPriceOverride(),
                req.isClearPrice()));
    }

    // ==================== 二维码 ====================

    @GetMapping("/qr/get")
    @Operation(summary = "包房二维码内容（签名令牌，长期有效，贴在包房）")
    @PreAuthorize("@ss.hasPermission('service:qr:manage')")
    public CommonResult<SvcGuestService.QrView> qr(@RequestParam("roomId") Long roomId) {
        return success(svcGuestService.qr(roomId));
    }

    @PostMapping("/qr/rotate")
    @Operation(summary = "轮换包房二维码（旧码立即失效）")
    @PreAuthorize("@ss.hasPermission('service:qr:manage')")
    public CommonResult<SvcGuestService.QrView> rotate(@RequestParam("roomId") Long roomId) {
        return success(svcGuestService.rotate(roomId));
    }

    // ==================== 点单（员工代下单） ====================

    @Data
    public static class LineReq {
        @NotNull private Long skuId;
        @Min(1) private int quantity = 1;
    }

    @Data
    public static class PlaceReq {
        @NotNull private Long sessionId;
        @NotEmpty @Valid private List<LineReq> lines;
        @Size(max = 255) private String remark;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @PostMapping("/order/place")
    @Operation(summary = "员工代下单（与顾客扫码同一路径：写入当前账单 + 出品单）")
    @PreAuthorize("@ss.hasPermission('service:order:place')")
    public CommonResult<SvcOrderService.OrderView> place(@Valid @RequestBody PlaceReq req) {
        if (req.getIdempotencyKey().startsWith("g:")) {
            throw exception(ORDER_IDEMPOTENCY_CONFLICT); // g: 前缀留给顾客端（按令牌隔离）
        }
        return success(svcOrderService.place(req.getSessionId(),
                req.getLines().stream().map(l -> new SvcOrderService.LineInput(l.getSkuId(), l.getQuantity())).toList(),
                req.getRemark(), SvcOrderDO.CHANNEL_STAFF, null, getLoginUserId(), req.getIdempotencyKey()));
    }

    @GetMapping("/order/list-by-session")
    @Operation(summary = "会话（含并入的会话）的点单")
    @PreAuthorize("@ss.hasPermission('service:order:query')")
    public CommonResult<List<SvcOrderService.OrderView>> ordersBySession(@RequestParam("sessionId") Long sessionId) {
        return success(svcOrderService.listBySession(sessionId));
    }

    @GetMapping("/ticket/list")
    @Operation(summary = "档口待出品列表（station 为空 = 全部档口）")
    @PreAuthorize("@ss.hasPermission('service:order:query')")
    public CommonResult<List<SvcTicketDO>> tickets(@RequestParam(value = "station", required = false) String station,
                                                   @RequestParam(value = "includeDone", defaultValue = "false") boolean includeDone) {
        return success(svcOrderService.tickets(station, includeDone));
    }

    @PostMapping("/ticket/printed")
    @Operation(summary = "标记已打印（补打）")
    @PreAuthorize("@ss.hasPermission('service:ticket:operate')")
    public CommonResult<SvcTicketDO> printed(@RequestParam("id") Long id,
                                             @RequestParam(value = "ref", required = false) String ref) {
        return success(svcOrderService.markPrinted(id, ref));
    }

    @PostMapping("/ticket/done")
    @Operation(summary = "出品完成")
    @PreAuthorize("@ss.hasPermission('service:ticket:operate')")
    public CommonResult<SvcTicketDO> done(@RequestParam("id") Long id) {
        return success(svcOrderService.markDone(id));
    }

    // ==================== 呼叫 ====================

    @Data
    public static class CallReq {
        @NotNull private Long sessionId;
        @NotBlank private String callType;
        @Size(max = 200) private String note;
    }

    @PostMapping("/call/create")
    @Operation(summary = "员工代登记呼叫")
    @PreAuthorize("@ss.hasPermission('service:call:operate')")
    public CommonResult<SvcCallDO> createCall(@Valid @RequestBody CallReq req) {
        return success(svcCallService.create(req.getSessionId(), req.getCallType(), req.getNote(), "STAFF"));
    }

    @GetMapping("/call/active")
    @Operation(summary = "门店未完成的呼叫（含超时标记）")
    @PreAuthorize("@ss.hasPermission('service:call:query')")
    public CommonResult<List<SvcCallDO>> activeCalls() {
        return success(svcCallService.activeList());
    }

    @GetMapping("/call/list")
    @Operation(summary = "按营业日查呼叫记录")
    @PreAuthorize("@ss.hasPermission('service:call:query')")
    public CommonResult<List<SvcCallDO>> calls(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(svcCallService.listByBusinessDate(businessDate));
    }

    @PostMapping("/call/accept")
    @Operation(summary = "接单")
    @PreAuthorize("@ss.hasPermission('service:call:operate')")
    public CommonResult<SvcCallDO> accept(@RequestParam("id") Long id) {
        return success(svcCallService.accept(id, getLoginUserId()));
    }

    @PostMapping("/call/done")
    @Operation(summary = "完成")
    @PreAuthorize("@ss.hasPermission('service:call:operate')")
    public CommonResult<SvcCallDO> doneCall(@RequestParam("id") Long id) {
        return success(svcCallService.done(id, getLoginUserId()));
    }

}
