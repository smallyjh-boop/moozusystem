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
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 调试：模拟"微信支付成功回调"。仅 moozu.debug.app-pay-enabled=true 时加载，且收银模块必须是模拟通道（moozu.pay.mock-channels-enabled）；生产绝不能开启。
 * 与收银模块的 /pay/debug/mock/pay-success 同一做法：模拟平台标记已付 → 签名回调 → 同一回调入口（入账 / 无法入账自动退款）。
 * 顾客端（H5 / 开发者工具）在 mock 调起参数下调用它代替 uni.requestPayment，驱动端到端与冒烟。
 * 需要会话令牌，只能"支付"本会话的支付单。
 */
@Tag(name = "调试 - 模拟小程序支付回调")
@RestController
@RequestMapping("/wx-pay/mock")
@Validated
@PermitAll
@ConditionalOnProperty(prefix = "moozu.debug", name = "app-pay-enabled", havingValue = "true")
public class CustomerPayDebugController {

    @Resource
    private MiniPayService miniPayService;
    @Resource
    private MiniTokenService miniTokenService;

    @Data
    public static class MockNotifyReq {
        @NotBlank @Size(max = 32) private String orderNo;
    }

    @Resource
    private cn.iocoder.yudao.module.app.service.CustomerReservationPayService customerReservationPayService;

    @Data
    public static class MockDepositReq {
        @jakarta.validation.constraints.NotNull private Long reservationId;
    }

    @PostMapping("/deposit")
    @Operation(summary = "模拟预订定金支付成功（仅调试；只能付自己的预订）")
    public CommonResult<MiniPayService.OrderView> deposit(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @Valid @RequestBody MockDepositReq req) {
        return success(customerReservationPayService.mockPaySuccess(miniTokenService.requireMember(memberToken), req.getReservationId()));
    }

    @PostMapping("/notify")
    @Operation(summary = "模拟支付成功（仅调试）")
    public CommonResult<MiniPayService.OrderView> notify(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody MockNotifyReq req) {
        return success(miniPayService.mockPaySuccess(miniTokenService.requireRoom(roomToken), req.getOrderNo()));
    }

}
