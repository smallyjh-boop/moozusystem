package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.clock.service.ClockOvertimeOfferService;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客 - 超时转加钟（E4，/app-api/customer/clock/overtime/*，tenant-id 头 + room-token 头）：
 * 包房页看到系统发起的"是否加钟"邀请并确认（只能确认本会话的超时邀请；技师发起的普通加钟仍须扫确认码）。
 */
@Tag(name = "顾客 - 超时转加钟")
@RestController
@RequestMapping("/customer/clock/overtime")
@Validated
@PermitAll
public class CustomerOvertimeController {

    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private ClockOvertimeOfferService clockOvertimeOfferService;
    @Resource
    private BillService billService;

    @Data
    public static class ConfirmReq {
        @NotNull private Long extensionId;
    }

    @GetMapping("/pending")
    @Operation(summary = "本包房待确认的超时加钟邀请（项目、技师工号、加几个钟、金额、有效期）")
    public CommonResult<List<ClockOvertimeOfferService.OfferView>> pending(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        MiniTokenService.RoomPrincipal p = miniTokenService.requireRoom(roomToken);
        return success(p.inStore(() -> clockOvertimeOfferService.pendingOffers(billService.getSessionGroup(p.sessionId()))));
    }

    @PostMapping("/confirm")
    @Operation(summary = "确认超时加钟邀请（确认后按加钟计费；重复确认幂等）")
    public CommonResult<ClockOrderService.ConfirmResult> confirm(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody ConfirmReq req) {
        MiniTokenService.RoomPrincipal p = miniTokenService.requireRoom(roomToken);
        return success(p.inStore(() -> clockOvertimeOfferService.confirmByRoom(req.getExtensionId(),
                billService.getSessionGroup(p.sessionId()))));
    }

}
