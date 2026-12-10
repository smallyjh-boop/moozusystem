package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.AgentCommissionDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.util.List;

@Mapper
public interface AgentCommissionMapper extends BaseMapperX<AgentCommissionDO> {

    default List<AgentCommissionDO> selectListByAgent(Long agentId) {
        return selectList(new LambdaQueryWrapperX<AgentCommissionDO>().eqIfPresent(AgentCommissionDO::getAgentId, agentId)
                .orderByDesc(AgentCommissionDO::getId));
    }

    default List<AgentCommissionDO> selectListByBill(Long billId) {
        return selectList(AgentCommissionDO::getBillId, billId);
    }

}
