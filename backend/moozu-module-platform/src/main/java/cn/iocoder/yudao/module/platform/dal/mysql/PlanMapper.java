package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.PlanDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PlanMapper extends BaseMapperX<PlanDO> {

    default PlanDO selectByCode(String code) {
        return selectOne(PlanDO::getCode, code);
    }

}
