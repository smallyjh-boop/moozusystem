package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.ImpersonationDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.util.List;

@Mapper
public interface ImpersonationMapper extends BaseMapperX<ImpersonationDO> {

    default List<ImpersonationDO> selectListByBrand(Long brandTenantId) {
        return selectList(new LambdaQueryWrapperX<ImpersonationDO>().eqIfPresent(ImpersonationDO::getBrandTenantId, brandTenantId)
                .orderByDesc(ImpersonationDO::getId));
    }

}
