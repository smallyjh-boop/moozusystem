package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.service.MiniPayService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;


import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客 - 小程序内付账单（/app-api/wx-pay/*）。
 * <ul>
 *     <li>prepay：tenant-id 头 + room-token 头；金额由后端按账单应收 − 已付计算</li>
 *     <li>支付结果回调由收银模块统一接收（/admin-api/pay/notify/WECHAT/{租户}/{门店}），入账 / 自动退款 / 对账同收银台</li>
 * </ul>
 */
@Tag(name = "顾客 - 小程序支付")
@RestController
@RequestMapping("/wx-pay")
@Validated
@PermitAll
public class CustomerPayController {

    @Resource
    private MiniPayService miniPayService;
    @Resource
    private MiniTokenService miniTokenService;

    @Data
    public static class PrepayReq {
        @NotBlank @Size(max = 40) private String idempotencyKey;
    }

    @PostMapping("/prepay")
    @Operation(summary = "下单并返回 uni.requestPayment 调起参数（账单须已开始结账）")
    public CommonResult<MiniPayService.PrepayResult> prepay(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody PrepayReq req) {
        return success(miniPayService.prepay(miniTokenService.requireRoom(roomToken), req.getIdempotencyKey()));
    }

    @GetMapping("/order")
    @Operation(summary = "支付单状态（前端调起支付后轮询）")
    public CommonResult<MiniPayService.OrderView> order(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @RequestParam("orderNo") @Size(max = 32) String orderNo) {
        return success(miniPayService.get(miniTokenService.requireRoom(roomToken), orderNo));
    }

}
