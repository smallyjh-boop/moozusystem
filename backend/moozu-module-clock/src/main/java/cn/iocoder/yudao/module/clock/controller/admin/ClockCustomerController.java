package cn.iocoder.yudao.module.clock.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客确认加钟（防飞单）：顾客在包房扫码（二维码含租户编号 + 一次性令牌）后调用，不需要登录，必须带 tenant-id 请求头。
 * 小程序端后做；本期只提供接口。令牌 192 位随机数，库里只存 SHA-256 摘要，只能用一次（PENDING → CONFIRMED 条件更新）。
 */
@Tag(name = "顾客 - 确认加钟（扫码，免登录）")
@RestController
@RequestMapping("/clock/customer")
@Validated
public class ClockCustomerController {

    @Resource
    private ClockOrderService orderService;

    @Data
    public static class ConfirmReq {
        @NotBlank @Size(max = 128) private String token;
    }

    @PostMapping("/extension/confirm")
    @PermitAll
    @Operation(summary = "顾客确认加钟（凭一次性令牌）：确认后才计费；超时作废")
    public CommonResult<ClockOrderService.ConfirmResult> confirm(@Valid @RequestBody ConfirmReq req) {
        return success(orderService.confirmByToken(req.getToken()));
    }

}
