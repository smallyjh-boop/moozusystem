package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.AgentBrandDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AgentBrandMapper extends BaseMapperX<AgentBrandDO> {

    /** 品牌当前生效中的归属（effective_to 为空） */
    default AgentBrandDO selectOpenByBrand(Long brandTenantId) {
        return selectOne(new LambdaQueryWrapperX<AgentBrandDO>().eq(AgentBrandDO::getBrandTenantId, brandTenantId)
                .isNull(AgentBrandDO::getEffectiveToUtc));
    }

    /** 某时刻对该品牌生效的归属（分成生效期判断） */
    default AgentBrandDO selectEffective(Long brandTenantId, LocalDateTime at) {
        return selectFirstOne(new LambdaQueryWrapperX<AgentBrandDO>().eq(AgentBrandDO::getBrandTenantId, brandTenantId)
                .le(AgentBrandDO::getEffectiveFromUtc, at)
                .and(w -> w.isNull(AgentBrandDO::getEffectiveToUtc).or().gt(AgentBrandDO::getEffectiveToUtc, at))
                .orderByDesc(AgentBrandDO::getEffectiveFromUtc));
    }

    /** 代理商当前名下品牌 */
    default List<AgentBrandDO> selectOpenByAgent(Long agentId) {
        return selectList(new LambdaQueryWrapperX<AgentBrandDO>().eq(AgentBrandDO::getAgentId, agentId)
                .isNull(AgentBrandDO::getEffectiveToUtc));
    }

}
