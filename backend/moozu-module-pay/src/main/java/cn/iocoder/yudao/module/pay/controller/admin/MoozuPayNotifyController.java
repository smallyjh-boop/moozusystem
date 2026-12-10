package cn.iocoder.yudao.module.pay.controller.admin;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.pay.service.MoozuPayOrderService;
import cn.iocoder.yudao.module.pay.service.MoozuPayRefundService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 支付通道回调（不需要登录，靠验签）：回调地址在下单时按订单所属租户 / 门店生成（/pay/notify/{通道}/{租户}/{门店}），
 * 通道回调不带 tenant-id 头，所以接口标 @TenantIgnore 放过租户过滤器，进入后立即切到路径上的租户、门店（RLS 按该租户），
 * 订单查不到、验签不过都不会处理。验签用订单下单时的子商户密钥。
 */
@Tag(name = "收银 - 支付通道回调")
@RestController
@RequestMapping("/pay/notify")
public class MoozuPayNotifyController {

    @Resource
    private MoozuPayOrderService moozuPayOrderService;
    @Resource
    private MoozuPayRefundService moozuPayRefundService;

    @PostMapping("/{channel}/{tenantId}/{storeId}")
    @PermitAll
    @TenantIgnore
    @Operation(summary = "支付结果回调（重复、乱序只入账一次）")
    public String notify(@PathVariable("channel") String channel, @PathVariable("tenantId") Long tenantId,
                         @PathVariable("storeId") Long storeId, HttpServletRequest request,
                         @RequestBody(required = false) byte[] body) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            headers.put(name, request.getHeader(name));
        }
        String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
        return TenantUtils.execute(tenantId, () -> StoreUtils.execute(storeId,
                () -> moozuPayOrderService.handleNotify(channel, headers, text).ack()));
    }

    @PostMapping("/{channel}/{tenantId}/{storeId}/refund")
    @PermitAll
    @TenantIgnore
    @Operation(summary = "退款结果回调（真实微信通道；重复只处理一次）")
    public String refundNotify(@PathVariable("channel") String channel, @PathVariable("tenantId") Long tenantId,
                               @PathVariable("storeId") Long storeId, HttpServletRequest request,
                               @RequestBody(required = false) byte[] body) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            headers.put(name, request.getHeader(name));
        }
        String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
        TenantUtils.execute(tenantId, () -> StoreUtils.execute(storeId,
                () -> moozuPayRefundService.handleRefundNotify(channel, headers, text)));
        return "{\"code\":\"SUCCESS\",\"message\":\"成功\"}";
    }

}
