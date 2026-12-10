package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature;
import cn.iocoder.yudao.module.roomsvc.service.SvcGuestFacade;
import cn.iocoder.yudao.module.roomsvc.service.SvcGuestFacade.GuestCall;
import cn.iocoder.yudao.module.roomsvc.service.SvcGuestFacade.GuestOrder;
import cn.iocoder.yudao.module.roomsvc.service.SvcGuestService;
import cn.iocoder.yudao.module.roomsvc.service.SvcMenuService;
import cn.iocoder.yudao.module.roomsvc.service.SvcOrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客扫码（免登录）：必须带 tenant-id 请求头；扫码换取会话令牌后，其余接口带 Guest-Token 请求头。
 * 令牌只能访问它绑定的开台会话（看菜单、下单写入当前账单、看本会话点单、呼叫服务），会话结账 / 进入结账后失效。
 * 门店上下文由令牌决定（见 {@link SvcGuestFacade}），不接受 store-id 请求头。小程序 / H5 页面由 Q 任务做。
 */
@Tag(name = "顾客 - 扫码点单与呼叫（免登录）")
@RestController
@RequestMapping("/service/guest")
@Validated
@RequireFeature(FeatureKeys.SELF_SERVICE)
public class SvcGuestController {

    public static final String TOKEN_HEADER = "Guest-Token";

    @Resource
    private SvcGuestFacade svcGuestFacade;

    @Data
    public static class ScanReq {
        @NotBlank @Size(max = 256) private String code;
    }

    @Data
    public static class LineReq {
        @NotNull private Long skuId;
        @Min(1) private int quantity = 1;
    }

    @Data
    public static class OrderReq {
        @NotEmpty @Size(max = 50) @Valid private List<LineReq> lines;
        @Size(max = 255) private String remark;
        /** 客户端生成，重试复用（服务端按会话隔离） */
        @NotBlank @Size(max = 40) private String idempotencyKey;
    }

    @Data
    public static class CallReq {
        @NotBlank private String callType;
        @Size(max = 200) private String note;
    }

    @PostMapping("/scan")
    @PermitAll
    @Operation(summary = "扫包房二维码：包房已开台时签发会话令牌")
    public CommonResult<SvcGuestService.ScanResult> scan(@Valid @RequestBody ScanReq req) {
        return success(svcGuestFacade.scan(req.getCode()));
    }

    @GetMapping("/menu")
    @PermitAll
    @Operation(summary = "本店可售菜单")
    public CommonResult<List<SvcMenuService.MenuCategory>> menu(@RequestHeader(value = TOKEN_HEADER, required = false) String token) {
        return success(svcGuestFacade.menu(token));
    }

    @PostMapping("/order")
    @PermitAll
    @Operation(summary = "下单（写入当前账单，出品单到吧台 / 厨房）")
    public CommonResult<GuestOrder> order(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                          @Valid @RequestBody OrderReq req) {
        return success(svcGuestFacade.order(token,
                req.getLines().stream().map(l -> new SvcOrderService.LineInput(l.getSkuId(), l.getQuantity())).toList(),
                req.getRemark(), req.getIdempotencyKey()));
    }

    @GetMapping("/orders")
    @PermitAll
    @Operation(summary = "本次消费的点单（只看自己包房的会话）")
    public CommonResult<List<GuestOrder>> orders(@RequestHeader(value = TOKEN_HEADER, required = false) String token) {
        return success(svcGuestFacade.orders(token));
    }

    @PostMapping("/call")
    @PermitAll
    @Operation(summary = "呼叫服务（加水 WATER / 买单 BILL / 服务员 WAITER / 技师 TECHNICIAN / 其他 OTHER）；连按返回同一条")
    public CommonResult<GuestCall> call(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                        @Valid @RequestBody CallReq req) {
        return success(svcGuestFacade.call(token, req.getCallType(), req.getNote()));
    }

    @GetMapping("/calls")
    @PermitAll
    @Operation(summary = "本次消费的呼叫")
    public CommonResult<List<GuestCall>> calls(@RequestHeader(value = TOKEN_HEADER, required = false) String token) {
        return success(svcGuestFacade.calls(token));
    }

    @PostMapping("/call/cancel")
    @PermitAll
    @Operation(summary = "撤回还没接单的呼叫")
    public CommonResult<GuestCall> cancelCall(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                              @RequestParam("callId") Long callId) {
        return success(svcGuestFacade.cancelCall(token, callId));
    }

}
