package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.PendingChargeDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.util.List;

@Mapper
public interface PendingChargeMapper extends BaseMapperX<PendingChargeDO> {

    default List<PendingChargeDO> selectUnbilled(Long subscriptionId) {
        return selectList(new LambdaQueryWrapperX<PendingChargeDO>().eq(PendingChargeDO::getSubscriptionId, subscriptionId)
                .isNull(PendingChargeDO::getBillId).orderByAsc(PendingChargeDO::getOccurredAtUtc));
    }

}
