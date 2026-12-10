package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.app.service.MiniPayService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客 - 小程序内付账单（/app-api/wx-pay/*）。
 * <ul>
 *     <li>prepay：tenant-id 头 + room-token 头；金额由后端按账单应收 − 已付计算</li>
 *     <li>notify/{tenantId}：微信支付回调（不带租户头，租户在回调地址里；验签解密后才处理），按微信要求返回 200 / 非 200</li>
 * </ul>
 */
@Tag(name = "顾客 - 小程序支付")
@RestController
@RequestMapping("/wx-pay")
@Validated
@PermitAll
@Slf4j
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
            @RequestParam("outTradeNo") @Size(max = 32) String outTradeNo) {
        return success(miniPayService.get(miniTokenService.requireRoom(roomToken), outTradeNo));
    }

    /**
     * 微信支付结果回调。微信不带租户头：租户编号在回调地址里，验签解密通过后才在该租户上下文里处理（见隔离白名单）。
     */
    @PostMapping("/notify/{tenantId}")
    @TenantIgnore
    @Operation(summary = "微信支付回调（v3：验签 + 解密）")
    public ResponseEntity<Map<String, String>> notify(@PathVariable("tenantId") Long tenantId, HttpServletRequest request,
                                                      @RequestBody String body) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            if (name.toLowerCase().startsWith("wechatpay-")) {
                headers.put(name, request.getHeader(name));
            }
        }
        try {
            TenantUtils.execute(tenantId, () -> miniPayService.handleNotify(headers, body));
            return ResponseEntity.ok(Map.of("code", "SUCCESS", "message", "成功"));
        } catch (RuntimeException e) {
            log.warn("[小程序支付回调] 处理失败 tenant={}", tenantId, e);
            return ResponseEntity.status(500).body(Map.of("code", "FAIL", "message", "失败"));
        }
    }

}
