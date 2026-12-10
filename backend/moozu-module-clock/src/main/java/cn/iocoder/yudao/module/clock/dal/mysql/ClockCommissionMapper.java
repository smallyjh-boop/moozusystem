package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockCommissionDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.List;

/** 提成存档（门店级） */
@Mapper
public interface ClockCommissionMapper extends BaseMapperX<ClockCommissionDO> {

    default ClockCommissionDO selectByOrderId(Long orderId) {
        return selectOne(ClockCommissionDO::getOrderId, orderId);
    }

    default List<ClockCommissionDO> selectListByTechnician(Long technicianId, LocalDate from, LocalDate to) {
        return selectList(new LambdaQueryWrapperX<ClockCommissionDO>().eq(ClockCommissionDO::getTechnicianId, technicianId)
                .between(ClockCommissionDO::getBusinessDate, from, to));
    }

    default List<ClockCommissionDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<ClockCommissionDO>().eq(ClockCommissionDO::getBusinessDate, businessDate)
                .orderByAsc(ClockCommissionDO::getId));
    }

}
