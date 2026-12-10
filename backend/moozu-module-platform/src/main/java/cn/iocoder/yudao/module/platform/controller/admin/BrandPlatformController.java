package cn.iocoder.yudao.module.platform.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.platform.api.entitlement.QuotaKey;
import cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature;
import cn.iocoder.yudao.module.platform.controller.admin.vo.ImpersonationApproveReqVO;
import cn.iocoder.yudao.module.platform.controller.admin.vo.SubscriptionRespVO;
import cn.iocoder.yudao.module.platform.dal.dataobject.*;
import cn.iocoder.yudao.module.platform.dal.mysql.QuotaOverageMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.UsageCounterMapper;
import cn.iocoder.yudao.module.platform.service.billing.PlatformBillingService;
import cn.iocoder.yudao.module.platform.service.billing.PlatformSubscriptionService;
import cn.iocoder.yudao.module.platform.service.entitlement.EntitlementServiceImpl;
import cn.iocoder.yudao.module.platform.service.impersonation.ImpersonationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.BILL_NOT_EXISTS;

/**
 * 品牌侧：我的订阅与权益、平台账单、超额记录、代登录授权与审计（审计对品牌可见）。
 * 平台级表一律显式按 brand_tenant_id = 当前租户过滤；品牌级表由租户拦截器 + 行级安全过滤。
 */
@Tag(name = "平台运营 - 品牌侧")
@RestController
@RequestMapping("/platform/brand")
@Validated
public class BrandPlatformController {

    @Resource
    private PlatformSubscriptionService subscriptionService;
    @Resource
    private PlatformBillingService billingService;
    @Resource
    private EntitlementServiceImpl entitlementService;
    @Resource
    private ImpersonationService impersonationService;
    @Resource
    private QuotaOverageMapper overageMapper;
    @Resource
    private UsageCounterMapper usageCounterMapper;

    private static Long brand() {
        return TenantContextHolder.getRequiredTenantId();
    }

    @GetMapping("/subscription")
    @Operation(summary = "我的订阅（实时状态、功能、配额与用量）")
    @PreAuthorize("@ss.hasPermission('platform:brand:subscription')")
    public CommonResult<SubscriptionRespVO> subscription() {
        SubscriptionDO sub = subscriptionService.getByBrand(brand());
        return success(sub == null ? null : subscriptionService.toResp(sub));
    }

    @GetMapping("/bill/list")
    @Operation(summary = "平台对我的账单")
    @PreAuthorize("@ss.hasPermission('platform:brand:subscription')")
    public CommonResult<List<PlatformBillDO>> bills() {
        return success(billingService.getBillList(brand()));
    }

    @GetMapping("/bill/items")
    @Operation(summary = "账单明细")
    @PreAuthorize("@ss.hasPermission('platform:brand:subscription')")
    public CommonResult<List<PlatformBillItemDO>> billItems(@RequestParam("billId") Long billId) {
        PlatformBillDO bill = billingService.getBill(billId);
        if (bill == null || !Objects.equals(bill.getBrandTenantId(), brand())) {
            throw exception(BILL_NOT_EXISTS);
        }
        return success(billingService.getBillItems(billId));
    }

    @GetMapping("/overage/list")
    @Operation(summary = "配额超额记录（最近 200 条）")
    @PreAuthorize("@ss.hasPermission('platform:brand:subscription')")
    public CommonResult<List<QuotaOverageDO>> overages() {
        return success(overageMapper.selectRecent());
    }

    @GetMapping("/ai-usage")
    @Operation(summary = "AI 日报：本计费周期 AI 调用用量（需开通 ai-report）")
    @PreAuthorize("@ss.hasPermission('platform:brand:subscription')")
    @RequireFeature(FeatureKeys.AI_REPORT)
    public CommonResult<Map<String, Object>> aiUsage() {
        Map<String, Object> result = new LinkedHashMap<>();
        SubscriptionDO sub = entitlementService.currentSubscription();
        UsageCounterDO counter = sub == null ? null
                : usageCounterMapper.selectByKey(QuotaKey.AI_CALLS.name(), sub.getPeriodStartUtc());
        result.put("used", counter == null ? 0L : counter.getUsed());
        result.put("quota", entitlementService.getQuota(QuotaKey.AI_CALLS));
        return success(result);
    }

    @GetMapping("/impersonation/list")
    @Operation(summary = "针对本品牌的代登录申请")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:approve')")
    public CommonResult<List<ImpersonationDO>> impersonations() {
        return success(impersonationService.getListForCurrentBrand());
    }

    @PostMapping("/impersonation/approve")
    @Operation(summary = "品牌管理员授权 / 拒绝代登录（授权方式为 BRAND_ADMIN 时）")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:approve')")
    public CommonResult<ImpersonationDO> approve(@Valid @RequestBody ImpersonationApproveReqVO reqVO) {
        return success(impersonationService.approveByBrand(reqVO.getId(), reqVO.getApprove()));
    }

    @GetMapping("/impersonation/audit-list")
    @Operation(summary = "代登录操作审计（本品牌可见）")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:audit')")
    public CommonResult<List<ImpersonationAuditDO>> audits(
            @RequestParam(value = "impersonationId", required = false) Long impersonationId) {
        return success(impersonationService.getAuditListForCurrentBrand(impersonationId));
    }

}
