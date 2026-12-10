package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.ServiceItemDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 服务项目（品牌级，租户拦截器自动加 tenant_id 条件） */
@Mapper
public interface ServiceItemMapper extends BaseMapperX<ServiceItemDO> {

    default ServiceItemDO selectByCode(String code) {
        return selectOne(ServiceItemDO::getCode, code);
    }

    default List<ServiceItemDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<ServiceItemDO>()
                .orderByAsc(ServiceItemDO::getSort).orderByAsc(ServiceItemDO::getCode));
    }

}
