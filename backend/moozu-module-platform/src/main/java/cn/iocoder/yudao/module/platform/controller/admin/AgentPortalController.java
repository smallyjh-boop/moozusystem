package cn.iocoder.yudao.module.platform.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.platform.controller.admin.vo.AgentLegalEntityReqVO;
import cn.iocoder.yudao.module.platform.controller.admin.vo.AgentStoreSetupReqVO;
import cn.iocoder.yudao.module.platform.dal.dataobject.AgentCommissionDO;
import cn.iocoder.yudao.module.platform.framework.PlatformTenantGuard;
import cn.iocoder.yudao.module.platform.service.agent.PlatformAgentService;
import cn.iocoder.yudao.module.platform.service.dashboard.PlatformDashboardService;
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
 * 代理商门户（代理商账号是平台租户下绑定了代理商的用户）：只看名下品牌的汇总数据（无会员个人信息）、看分成；
 * 有实施权限时为名下品牌登记经营主体、开通门店（品牌门店配额照常生效）。
 */
@Tag(name = "平台运营 - 代理商门户")
@RestController
@RequestMapping("/platform/agent-portal")
@Validated
public class AgentPortalController {

    @Resource
    private PlatformTenantGuard tenantGuard;
    @Resource
    private PlatformAgentService agentService;

    @GetMapping("/brands")
    @Operation(summary = "名下品牌汇总（门店数、包房数、在线门店、今日营业额、订阅状态）")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:query')")
    public CommonResult<List<PlatformDashboardService.BrandSummary>> brands() {
        tenantGuard.requirePlatform();
        return success(agentService.myBrandSummaries());
    }

    @GetMapping("/commissions")
    @Operation(summary = "我的分成记录")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:query')")
    public CommonResult<List<AgentCommissionDO>> commissions() {
        tenantGuard.requirePlatform();
        return success(agentService.myCommissions());
    }

    @GetMapping("/legal-entities")
    @Operation(summary = "实施：名下品牌的经营主体列表（开店向导选主体）")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:implement')")
    public CommonResult<List<PlatformAgentService.AgentLegalEntity>> legalEntities(
            @RequestParam("brandTenantId") Long brandTenantId) {
        tenantGuard.requirePlatform();
        return success(agentService.implementLegalEntityList(brandTenantId));
    }

    @PostMapping("/legal-entity")
    @Operation(summary = "实施：为名下品牌登记经营主体")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:implement')")
    public CommonResult<Long> legalEntity(@Valid @RequestBody AgentLegalEntityReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(agentService.implementLegalEntity(reqVO));
    }

    @PostMapping("/store-setup")
    @Operation(summary = "实施：为名下品牌开通门店（开店向导）")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:implement')")
    public CommonResult<Long> storeSetup(@Valid @RequestBody AgentStoreSetupReqVO reqVO) {
        tenantGuard.requirePlatform();
        return success(agentService.implementSetupStore(reqVO));
    }

}
