package cn.iocoder.yudao.module.platform.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.platform.controller.admin.vo.*;
import cn.iocoder.yudao.module.platform.dal.dataobject.*;
import cn.iocoder.yudao.module.platform.framework.PlatformTenantGuard;
import cn.iocoder.yudao.module.platform.service.agent.PlatformAgentService;
import cn.iocoder.yudao.module.platform.service.billing.PlatformBillingService;
import cn.iocoder.yudao.module.platform.service.billing.PlatformSubscriptionService;
import cn.iocoder.yudao.module.platform.service.dashboard.PlatformDashboardService;
import cn.iocoder.yudao.module.platform.service.impersonation.ImpersonationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 平台运营后台（仅平台租户）：套餐权益、品牌订阅、平台账单、代理商、代登录申请与审批、平台看板。
 * 每个接口除菜单权限外，还要求当前租户是平台租户。
 */
@Tag(name = "平台运营 - 平台侧")
@RestController
@RequestMapping("/platform")
@Validated
public class PlatformOpsController {

    @Resource
    private PlatformTenantGuard tenantGuard;
    @Resource
    private PlatformSubscriptionService subscriptionService;
    @Resource
    private PlatformBillingService billingService;
    @Resource
    private PlatformAgentService agentService;
    @Resource
    private PlatformDashboardService dashboardService;
    @Resource
    private ImpersonationService impersonationService;

    // ========== 套餐权益 ==========

    @PostMapping("/plan/save")
    @Operation(summary = "保存套餐权益（功能开关、配额、价格）")
    @PreAuthorize("@ss.hasPermission('platform:plan:save')")
    public CommonResult<Long> savePlan(@Valid @RequestBody PlanSaveReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(subscriptionService.savePlan(reqVO));
    }

    @GetMapping("/plan/list")
    @Operation(summary = "套餐列表")
    @PreAuthorize("@ss.hasPermission('platform:plan:query')")
    public CommonResult<List<PlanDO>> planList() {
        tenantGuard.requirePlatform();
        return success(subscriptionService.getPlanList());
    }

    // ========== 订阅 ==========

    @PostMapping("/subscription/open")
    @Operation(summary = "开通品牌订阅（试用或直接付费）")
    @PreAuthorize("@ss.hasPermission('platform:subscription:save')")
    public CommonResult<SubscriptionRespVO> open(@Valid @RequestBody SubscriptionOpenReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(subscriptionService.toResp(subscriptionService.open(reqVO)));
    }

    @PostMapping("/subscription/change-quantity")
    @Operation(summary = "中途增减门店数 / 包房数等（按天折算，计入下一张账单）")
    @PreAuthorize("@ss.hasPermission('platform:subscription:save')")
    public CommonResult<SubscriptionRespVO> changeQuantity(@Valid @RequestBody SubscriptionQuantityReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(subscriptionService.toResp(subscriptionService.changeQuantities(reqVO)));
    }

    @PostMapping("/subscription/set-features")
    @Operation(summary = "按品牌单独开通 / 关闭功能")
    @PreAuthorize("@ss.hasPermission('platform:subscription:save')")
    public CommonResult<SubscriptionRespVO> setFeatures(@Valid @RequestBody SubscriptionFeatureReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(subscriptionService.toResp(subscriptionService.setFeatures(reqVO)));
    }

    @GetMapping("/subscription/get")
    @Operation(summary = "品牌订阅详情（实时状态）")
    @PreAuthorize("@ss.hasPermission('platform:subscription:query')")
    public CommonResult<SubscriptionRespVO> getSubscription(@RequestParam("brandTenantId") Long brandTenantId) {
        tenantGuard.requirePlatform();
        SubscriptionDO sub = subscriptionService.getByBrand(brandTenantId);
        return success(sub == null ? null : subscriptionService.toResp(sub));
    }

    @GetMapping("/subscription/list")
    @Operation(summary = "全部品牌订阅")
    @PreAuthorize("@ss.hasPermission('platform:subscription:query')")
    public CommonResult<List<SubscriptionRespVO>> subscriptionList() {
        tenantGuard.requirePlatform();
        return success(subscriptionService.getList().stream().map(subscriptionService::toResp).toList());
    }

    // ========== 平台账单 ==========

    @GetMapping("/bill/list")
    @Operation(summary = "平台账单（可按品牌过滤）")
    @PreAuthorize("@ss.hasPermission('platform:bill:query')")
    public CommonResult<List<PlatformBillDO>> billList(@RequestParam(value = "brandTenantId", required = false) Long brandTenantId) {
        tenantGuard.requirePlatform();
        return success(billingService.getBillList(brandTenantId));
    }

    @GetMapping("/bill/items")
    @Operation(summary = "账单明细")
    @PreAuthorize("@ss.hasPermission('platform:bill:query')")
    public CommonResult<List<PlatformBillItemDO>> billItems(@RequestParam("billId") Long billId) {
        tenantGuard.requirePlatform();
        return success(billingService.getBillItems(billId));
    }

    @PostMapping("/bill/pay")
    @Operation(summary = "登记付款（续费）：已付到顺延，只读立即解除")
    @PreAuthorize("@ss.hasPermission('platform:bill:pay')")
    public CommonResult<SubscriptionRespVO> payBill(@Valid @RequestBody BillPayReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(subscriptionService.toResp(billingService.payBill(reqVO.getBillId(), reqVO.getPayRef())));
    }

    @PostMapping("/bill/run-cycle")
    @Operation(summary = "立即运行一次计费循环（与定时任务相同）")
    @PreAuthorize("@ss.hasPermission('platform:bill:run')")
    public CommonResult<PlatformBillingService.CycleResult> runCycle() {
        tenantGuard.requirePlatform();
        return success(billingService.runCycle());
    }

    // ========== 代理商 ==========

    @PostMapping("/agent/save")
    @Operation(summary = "保存代理商")
    @PreAuthorize("@ss.hasPermission('platform:agent:save')")
    public CommonResult<Long> saveAgent(@Valid @RequestBody AgentSaveReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(agentService.saveAgent(reqVO));
    }

    @GetMapping("/agent/list")
    @Operation(summary = "代理商列表")
    @PreAuthorize("@ss.hasPermission('platform:agent:query')")
    public CommonResult<List<AgentDO>> agentList() {
        tenantGuard.requirePlatform();
        return success(agentService.getAgentList());
    }

    @PostMapping("/agent/bind-brand")
    @Operation(summary = "品牌归属代理商（分成比例、生效期）")
    @PreAuthorize("@ss.hasPermission('platform:agent:save')")
    public CommonResult<Long> bindBrand(@Valid @RequestBody AgentBindBrandReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(agentService.bindBrand(reqVO));
    }

    @PostMapping("/agent/bind-user")
    @Operation(summary = "绑定代理商账号")
    @PreAuthorize("@ss.hasPermission('platform:agent:save')")
    public CommonResult<Long> bindUser(@Valid @RequestBody AgentBindUserReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(agentService.bindUser(reqVO));
    }

    @GetMapping("/agent/commission-list")
    @Operation(summary = "分成记录")
    @PreAuthorize("@ss.hasPermission('platform:agent:query')")
    public CommonResult<List<AgentCommissionDO>> commissionList(@RequestParam(value = "agentId", required = false) Long agentId) {
        tenantGuard.requirePlatform();
        return success(agentService.getCommissionList(agentId));
    }

    // ========== 看板 ==========

    @GetMapping("/dashboard")
    @Operation(summary = "平台看板：品牌数、门店数、在线门店、今日营业额汇总、到期提醒（不含个人数据）")
    @PreAuthorize("@ss.hasPermission('platform:dashboard:query')")
    public CommonResult<PlatformDashboardService.Dashboard> dashboard() {
        tenantGuard.requirePlatform();
        return success(dashboardService.dashboard());
    }

    // ========== 代登录排障 ==========

    @PostMapping("/impersonation/request")
    @Operation(summary = "申请以某品牌身份登录排障")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:request')")
    public CommonResult<ImpersonationDO> requestImpersonation(@Valid @RequestBody ImpersonationCreateReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(impersonationService.request(reqVO));
    }

    @PostMapping("/impersonation/approve")
    @Operation(summary = "平台主管审批（授权方式为 PLATFORM_SUPERVISOR 时）")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:approve-platform')")
    public CommonResult<ImpersonationDO> approveImpersonation(@Valid @RequestBody ImpersonationApproveReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(impersonationService.approveByPlatform(reqVO.getId(), reqVO.getApprove()));
    }

    @PostMapping("/impersonation/start")
    @Operation(summary = "开始代登录：签发受限令牌（限时）")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:request')")
    public CommonResult<ImpersonationService.StartResult> startImpersonation(@RequestParam("id") Long id) {
        tenantGuard.requirePlatform();
        return success(impersonationService.start(id));
    }

    @PostMapping("/impersonation/end")
    @Operation(summary = "结束代登录")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:request')")
    public CommonResult<ImpersonationDO> endImpersonation(@RequestParam("id") Long id) {
        tenantGuard.requirePlatform();
        return success(impersonationService.end(id));
    }

    @GetMapping("/impersonation/list")
    @Operation(summary = "代登录申请列表")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:query')")
    public CommonResult<List<ImpersonationDO>> impersonationList(
            @RequestParam(value = "brandTenantId", required = false) Long brandTenantId) {
        tenantGuard.requirePlatform();
        return success(impersonationService.getList(brandTenantId));
    }

    @GetMapping("/impersonation/approval-mode")
    @Operation(summary = "当前授权方式（参数配置 moozu.platform.impersonation.approval-mode）")
    @PreAuthorize("@ss.hasPermission('platform:impersonation:query')")
    public CommonResult<String> approvalMode() {
        tenantGuard.requirePlatform();
        return success(impersonationService.currentApprovalMode());
    }

}
