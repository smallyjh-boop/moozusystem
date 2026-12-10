package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.roomsvc.service.ReservationService;
import cn.iocoder.yudao.module.roomsvc.service.deposit.MockDepositPaymentGateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.DEPOSIT_CALLBACK_INVALID;

/**
 * 模拟定金支付回调（仅 moozu.debug.mock-payment-enabled=true 时加载，生产不得开启）：
 * 模拟"支付通道通知我们顾客已付款"，带 tenant-id 请求头，免登录，必须带 HMAC 签名（密钥 moozu.service.mock-pay-secret）。
 * 正式支付通道的回调由支付模块实现，验签后调用 ReservationService.onDepositPaid。
 */
@Tag(name = "调试 - 模拟定金支付回调")
@RestController
@RequestMapping("/service/debug/mock-pay")
@Validated
@ConditionalOnProperty(prefix = "moozu.debug", name = "mock-payment-enabled", havingValue = "true")
public class SvcMockPayController {

    @Resource
    private MockDepositPaymentGateway mockDepositPaymentGateway;
    @Resource
    private ReservationService reservationService;

    @Data
    public static class CallbackReq {
        @NotBlank private String paymentRef;
        @Positive private long amount;
        @NotBlank private String sign;
    }

    public record CallbackResult(String paymentRef, String depositStatus) {}

    @PostMapping("/callback")
    @PermitAll
    @Operation(summary = "模拟支付成功回调（验签 → 定金记已收，幂等）")
    public CommonResult<CallbackResult> callback(@Valid @RequestBody CallbackReq req) {
        if (!mockDepositPaymentGateway.verify(req.getPaymentRef(), req.getAmount(), req.getSign())) {
            throw exception(DEPOSIT_CALLBACK_INVALID);
        }
        return success(new CallbackResult(req.getPaymentRef(),
                reservationService.onDepositPaid(req.getPaymentRef(), req.getAmount())));
    }

}
