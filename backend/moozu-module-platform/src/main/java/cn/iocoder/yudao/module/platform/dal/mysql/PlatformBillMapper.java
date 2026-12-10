package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.PlatformBillDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface PlatformBillMapper extends BaseMapperX<PlatformBillDO> {

    default PlatformBillDO selectPeriodBill(Long subscriptionId, LocalDateTime periodStart) {
        return selectOne(new LambdaQueryWrapperX<PlatformBillDO>().eq(PlatformBillDO::getSubscriptionId, subscriptionId)
                .eq(PlatformBillDO::getBillType, "PERIOD").eq(PlatformBillDO::getPeriodStartUtc, periodStart));
    }

    /** 最近一张周期账单（出账顺序） */
    default PlatformBillDO selectLatestPeriodBill(Long subscriptionId) {
        return selectFirstOne(new LambdaQueryWrapperX<PlatformBillDO>().eq(PlatformBillDO::getSubscriptionId, subscriptionId)
                .eq(PlatformBillDO::getBillType, "PERIOD").orderByDesc(PlatformBillDO::getPeriodStartUtc));
    }

    /** 最早一张周期账单（首个付费期的开始） */
    default PlatformBillDO selectFirstPeriodBill(Long subscriptionId) {
        return selectFirstOne(new LambdaQueryWrapperX<PlatformBillDO>().eq(PlatformBillDO::getSubscriptionId, subscriptionId)
                .eq(PlatformBillDO::getBillType, "PERIOD").orderByAsc(PlatformBillDO::getPeriodStartUtc));
    }

    default List<PlatformBillDO> selectListByBrand(Long brandTenantId) {
        return selectList(new LambdaQueryWrapperX<PlatformBillDO>().eqIfPresent(PlatformBillDO::getBrandTenantId, brandTenantId)
                .orderByDesc(PlatformBillDO::getPeriodStartUtc));
    }

}
