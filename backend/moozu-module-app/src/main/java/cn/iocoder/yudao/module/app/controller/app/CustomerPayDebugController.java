package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.app.service.MiniPayService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import cn.iocoder.yudao.module.app.wechat.MiniPayGateway;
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

import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.PAY_NOTIFY_INVALID;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.PAY_ORDER_NOT_EXISTS;

/**
 * 调试：模拟"微信支付成功回调"。仅 moozu.debug.app-pay-enabled=true 时加载，且支付通道必须是 MOCK；生产绝不能开启。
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
    @Resource
    private MiniPayGateway miniPayGateway;

    @Data
    public static class MockNotifyReq {
        @NotBlank @Size(max = 32) private String outTradeNo;
    }

    @PostMapping("/notify")
    @Operation(summary = "模拟支付成功（仅调试）")
    public CommonResult<MiniPayService.OrderView> notify(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody MockNotifyReq req) {
        if (!"MOCK".equals(miniPayGateway.code())) {
            throw exception(PAY_NOTIFY_INVALID, "支付通道不是 MOCK");
        }
        MiniTokenService.RoomPrincipal p = miniTokenService.requireRoom(roomToken);
        MiniPayService.OrderView order = miniPayService.get(p, req.getOutTradeNo()); // 校验属于本会话
        if (order == null) {
            throw exception(PAY_ORDER_NOT_EXISTS);
        }
        return success(miniPayService.handleNotify(Map.of(),
                JsonUtils.toJsonString(Map.of("outTradeNo", order.getOutTradeNo(), "amount", order.getAmount()))));
    }

}
