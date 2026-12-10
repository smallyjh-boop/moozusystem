package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.RuleSetDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface RuleSetMapper extends BaseMapperX<RuleSetDO> {

    default List<RuleSetDO> selectPublished(String ruleId) {
        return selectList(new LambdaQueryWrapperX<RuleSetDO>()
                .eqIfPresent(RuleSetDO::getRuleId, ruleId)
                .eq(RuleSetDO::getStatus, "PUBLISHED")
                .orderByAsc(RuleSetDO::getRuleId).orderByAsc(RuleSetDO::getVersion));
    }

}
