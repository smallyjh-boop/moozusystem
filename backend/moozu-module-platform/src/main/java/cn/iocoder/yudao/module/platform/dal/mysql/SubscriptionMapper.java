package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.util.List;

@Mapper
public interface SubscriptionMapper extends BaseMapperX<SubscriptionDO> {

    default SubscriptionDO selectByBrand(Long brandTenantId) {
        return selectOne(SubscriptionDO::getBrandTenantId, brandTenantId);
    }

    default List<SubscriptionDO> selectListNotCancelled() {
        return selectList(new LambdaQueryWrapperX<SubscriptionDO>().ne(SubscriptionDO::getStatus, "CANCELLED")
                .orderByAsc(SubscriptionDO::getId));
    }

}
