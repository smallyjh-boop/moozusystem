package cn.iocoder.yudao.module.pay.controller.admin;

import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.MerchantCredential;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.StatementLine;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayPlatform;
import cn.iocoder.yudao.module.pay.service.MoozuPayMerchantService;
import cn.iocoder.yudao.module.pay.service.MoozuPayOrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.MOCK_ORDER_NOT_EXISTS;

/**
 * 模拟第三方平台的调试接口：仅 moozu.debug.pay-mock-enabled=true 且模拟通道已加载时存在，仅平台超级管理员（平台租户）可调。
 * 用来在端到端里模拟"顾客扫码付款（可选择是否送达回调）"、"回调重放"、"顾客在团购平台买券"、"平台侧另行核销"。
 * 生产配置绝不能开启。
 */
@Tag(name = "调试 - 模拟支付 / 团购平台（仅本地开发）")
@RestController
@RequestMapping("/pay/debug/mock")
@ConditionalOnProperty(prefix = "moozu.debug", name = "pay-mock-enabled", havingValue = "true")
public class MoozuPayDebugController {

    /** 模拟平台（moozu.pay.mock-channels-enabled=true 时才有） */
    @Resource
    private ObjectProvider<MockPayPlatform> moozuMockPayPlatformProvider;
    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;
    @Resource
    private MoozuPayOrderService moozuPayOrderService;

    @Data
    public static class PaySuccessReq {
        @NotNull private Long tenantId;
        @NotNull private Long storeId;
        @NotBlank private String orderNo;
        /** true：立即把回调送达（与通道回调同一处理入口）；false：只在平台侧标记已付（模拟回调丢失，掉单） */
        private boolean deliver = true;
    }

    @Data
    public static class IssueReq {
        @NotBlank private String platform;
        @NotBlank private String subMchId;
        @NotBlank private String dealName;
        @Positive private long amount;
        @Positive private int count = 1;
    }

    @Data
    public static class ExternalRedeemReq {
        @NotBlank private String platform;
        @NotBlank private String subMchId;
        @NotBlank private String code;
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) private LocalDate businessDate;
    }

    @PostMapping("/pay-success")
    @Operation(summary = "模拟顾客付款成功；返回已签名的回调原文（可用于重放）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Map<String, Object>> paySuccess(@Valid @RequestBody PaySuccessReq req) {
        checkPlatform();
        return success(TenantUtils.execute(req.getTenantId(), () -> StoreUtils.execute(req.getStoreId(), () -> {
            MoozuPayOrderService.OrderRef order = moozuPayOrderService.ref(req.getOrderNo());
            MerchantCredential m = moozuPayMerchantService.resolveBySubMch(order.channel(), req.getStoreId(),
                    order.subMchId());
            if (!platform().markPaid(order.channel(), m.subMchId(), order.orderNo())) {
                throw exception(MOCK_ORDER_NOT_EXISTS, order.orderNo() + "（不存在或已关闭）");
            }
            String body = platform().notifyBody(order.channel(), m.subMchId(), order.orderNo());
            String sign = MockPayPlatform.sign(m.secret(), body);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("channel", order.channel());
            out.put("body", body);
            out.put("signature", sign);
            out.put("signHeader", MockPayPlatform.SIGN_HEADER);
            out.put("notifyPath", "/admin-api/pay/notify/" + order.channel() + "/" + req.getTenantId() + "/" + req.getStoreId());
            if (req.isDeliver()) {
                out.put("result", moozuPayOrderService.handleNotify(order.channel(),
                        Map.of(MockPayPlatform.SIGN_HEADER, sign), body).result());
            }
            return out;
        })));
    }

    @PostMapping("/groupon/issue")
    @Operation(summary = "模拟顾客在团购平台购券（返回券码）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<List<String>> issue(@Valid @RequestBody IssueReq req) {
        checkPlatform();
        return success(platform().issueCoupons(req.getPlatform(), req.getSubMchId(), req.getDealName(),
                req.getAmount(), req.getCount()));
    }

    @PostMapping("/groupon/redeem-external")
    @Operation(summary = "模拟在平台侧另行核销（不经本系统，用于对账差异）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Boolean> redeemExternal(@Valid @RequestBody ExternalRedeemReq req) {
        checkPlatform();
        return success(platform().redeem(req.getPlatform(), req.getSubMchId(), req.getCode(), null,
                req.getBusinessDate(), true).success());
    }

    @Data
    public static class StatementDateReq {
        @NotBlank private String channel;
        @NotBlank private String subMchId;
        @NotBlank private String orderNo;
        @NotNull private LocalDate statementDate;
    }

    @PostMapping("/statement-date")
    @Operation(summary = "模拟跨零点：把支付单放到另一个自然日的通道对账单里（E4）")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<Boolean> statementDate(@Valid @RequestBody StatementDateReq req) {
        checkPlatform();
        return success(platform().setStatementDate(req.getChannel(), req.getSubMchId(), req.getOrderNo(),
                req.getStatementDate()));
    }

    @GetMapping("/statement")
    @Operation(summary = "模拟平台的原始对账单")
    @PreAuthorize("@ss.hasRole('super_admin')")
    public CommonResult<List<StatementLine>> statement(@RequestParam("channel") String channel,
                                                       @RequestParam("subMchId") String subMchId,
                                                       @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        checkPlatform();
        boolean pay = "WECHAT".equals(channel) || "ALIPAY".equals(channel);
        return success(pay ? platform().payStatement(channel, subMchId, date)
                : platform().grouponStatement(channel, subMchId, date));
    }

    private MockPayPlatform platform() {
        MockPayPlatform p = moozuMockPayPlatformProvider.getIfAvailable();
        if (p == null) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "模拟通道未加载（moozu.pay.mock-channels-enabled）");
        }
        return p;
    }

    private static void checkPlatform() {
        if (!Long.valueOf(1L).equals(TenantContextHolder.getTenantId())) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "仅平台可用");
        }
    }

}
