package cn.iocoder.yudao.module.platform.service.agent;

import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.platform.controller.admin.vo.*;
import cn.iocoder.yudao.module.platform.dal.dataobject.*;
import cn.iocoder.yudao.module.platform.dal.mysql.*;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.service.billing.BrandDirectory;
import cn.iocoder.yudao.module.platform.service.dashboard.PlatformDashboardService;
import cn.iocoder.yudao.module.store.service.store.StoreService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.*;

/**
 * 代理商：平台维护代理商、名下品牌（带分成比例与生效期）、代理商账号；
 * 代理商门户只看名下品牌的汇总数据（不含会员个人信息），有实施权限时可为名下品牌开通门店。
 */
@Service
public class PlatformAgentService {

    @Resource
    private AgentMapper agentMapper;
    @Resource
    private AgentBrandMapper agentBrandMapper;
    @Resource
    private AgentUserMapper agentUserMapper;
    @Resource
    private AgentCommissionMapper commissionMapper;
    @Resource
    private BrandDirectory brandDirectory;
    @Resource
    private PlatformDashboardService dashboardService;
    @Resource
    private StoreService storeService;
    @Resource
    private PlatformClock platformClock;

    // ========== 平台维护 ==========

    public Long saveAgent(AgentSaveReqVO reqVO) {
        AgentDO byCode = agentMapper.selectOne(AgentDO::getCode, reqVO.getCode());
        if (byCode != null && !byCode.getId().equals(reqVO.getId())) {
            throw exception(AGENT_CODE_DUPLICATE);
        }
        AgentDO agent = BeanUtils.toBean(reqVO, AgentDO.class);
        if (reqVO.getId() == null) {
            agentMapper.insert(agent);
        } else {
            validateAgent(reqVO.getId());
            agentMapper.updateById(agent);
        }
        return agent.getId();
    }

    public List<AgentDO> getAgentList() {
        return agentMapper.selectList();
    }

    public AgentDO validateAgent(Long id) {
        AgentDO agent = id == null ? null : agentMapper.selectById(id);
        if (agent == null) {
            throw exception(AGENT_NOT_EXISTS);
        }
        return agent;
    }

    /** 品牌归属代理商：旧归属在生效时刻结束，新归属从该时刻开始（分成按出账时生效的归属计算） */
    @Transactional(rollbackFor = Exception.class)
    public Long bindBrand(AgentBindBrandReqVO reqVO) {
        AgentDO agent = validateAgent(reqVO.getAgentId());
        if (brandDirectory.get(reqVO.getBrandTenantId()) == null) {
            throw exception(BRAND_NOT_EXISTS);
        }
        LocalDateTime from = reqVO.getEffectiveFromUtc() != null ? reqVO.getEffectiveFromUtc() : platformClock.nowUtc();
        AgentBrandDO open = agentBrandMapper.selectOpenByBrand(reqVO.getBrandTenantId());
        if (open != null) {
            AgentBrandDO end = new AgentBrandDO();
            end.setId(open.getId());
            end.setEffectiveToUtc(from);
            agentBrandMapper.updateById(end);
        }
        AgentBrandDO link = new AgentBrandDO();
        link.setAgentId(agent.getId());
        link.setBrandTenantId(reqVO.getBrandTenantId());
        link.setCommissionBps(reqVO.getCommissionBps() != null ? reqVO.getCommissionBps() : agent.getDefaultCommissionBps());
        link.setEffectiveFromUtc(from);
        agentBrandMapper.insert(link);
        return link.getId();
    }

    public Long bindUser(AgentBindUserReqVO reqVO) {
        validateAgent(reqVO.getAgentId());
        AgentUserDO existing = agentUserMapper.selectByUserId(reqVO.getUserId());
        if (existing != null) {
            AgentUserDO update = new AgentUserDO();
            update.setId(existing.getId());
            update.setAgentId(reqVO.getAgentId());
            agentUserMapper.updateById(update);
            return existing.getId();
        }
        AgentUserDO row = new AgentUserDO();
        row.setAgentId(reqVO.getAgentId());
        row.setUserId(reqVO.getUserId());
        agentUserMapper.insert(row);
        return row.getId();
    }

    public List<AgentCommissionDO> getCommissionList(Long agentId) {
        return commissionMapper.selectListByAgent(agentId);
    }

    // ========== 代理商门户（当前登录的代理商账号） ==========

    public AgentDO currentAgent() {
        AgentUserDO au = agentUserMapper.selectByUserId(getLoginUserId());
        AgentDO agent = au == null ? null : agentMapper.selectById(au.getAgentId());
        if (agent == null || !Integer.valueOf(0).equals(agent.getStatus())) {
            throw exception(AGENT_USER_NOT_BOUND);
        }
        return agent;
    }

    /** 该品牌在当前代理商名下（只读查询用，不要求实施权限），否则抛错 */
    public void checkMyBrand(Long brandTenantId) {
        if (brandTenantId == null || !myBrandIds().contains(brandTenantId)) {
            throw exception(AGENT_BRAND_FORBIDDEN);
        }
    }

    /** 当前代理商名下（生效中）的品牌 */
    public Set<Long> myBrandIds() {
        Set<Long> ids = new LinkedHashSet<>();
        agentBrandMapper.selectOpenByAgent(currentAgent().getId()).forEach(l -> ids.add(l.getBrandTenantId()));
        return ids;
    }

    /** 名下品牌的汇总（只有数量和金额汇总，不含会员个人信息） */
    public List<PlatformDashboardService.BrandSummary> myBrandSummaries() {
        return dashboardService.brandSummaries(myBrandIds());
    }

    public List<AgentCommissionDO> myCommissions() {
        return commissionMapper.selectListByAgent(currentAgent().getId());
    }

    /** 当前代理商有实施权限且该品牌在名下，否则抛错（设备模块"代理商登记设备"也用它；E4） */
    public void checkImplement(Long brandTenantId) {
        AgentDO agent = currentAgent();
        if (!Boolean.TRUE.equals(agent.getCanImplement())) {
            throw exception(AGENT_NO_IMPLEMENT);
        }
        if (!myBrandIds().contains(brandTenantId)) {
            throw exception(AGENT_BRAND_FORBIDDEN);
        }
    }

    /** 名下品牌的经营主体（开店向导选主体用；只返回编号、名称、国家、状态） */
    public record AgentLegalEntity(Long id, String name, String countryCode, Integer status) {
    }

    /** 实施：名下品牌的经营主体列表（在该品牌上下文中执行） */
    public List<AgentLegalEntity> implementLegalEntityList(Long brandTenantId) {
        checkImplement(brandTenantId);
        return TenantUtils.execute(brandTenantId, () -> storeService.getLegalEntityList().stream()
                .map(e -> new AgentLegalEntity(e.getId(), e.getName(), e.getCountryCode(), e.getStatus())).toList());
    }

    /** 实施：为名下品牌登记经营主体（在该品牌上下文中执行） */
    public Long implementLegalEntity(AgentLegalEntityReqVO reqVO) {
        checkImplement(reqVO.getBrandTenantId());
        return TenantUtils.execute(reqVO.getBrandTenantId(), () -> storeService.saveLegalEntity(reqVO.getEntity()));
    }

    /** 实施：为名下品牌开通门店（开店向导；品牌的门店配额照常生效） */
    public Long implementSetupStore(AgentStoreSetupReqVO reqVO) {
        checkImplement(reqVO.getBrandTenantId());
        return TenantUtils.execute(reqVO.getBrandTenantId(), () -> storeService.setupStore(reqVO.getSetup()));
    }

}
