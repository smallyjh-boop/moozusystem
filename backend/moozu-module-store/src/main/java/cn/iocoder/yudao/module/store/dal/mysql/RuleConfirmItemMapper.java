package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmItemDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 规则确认快照明细（租户拦截器自动加 tenant_id） */
@Mapper
public interface RuleConfirmItemMapper extends BaseMapperX<RuleConfirmItemDO> {

    default List<RuleConfirmItemDO> selectListByConfirmId(Long confirmId) {
        return selectList(new LambdaQueryWrapperX<RuleConfirmItemDO>().eq(RuleConfirmItemDO::getConfirmId, confirmId)
                .orderByAsc(RuleConfirmItemDO::getSort));
    }

}
