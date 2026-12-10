package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockAuditDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.List;

/** 钟房审计（门店级，只追加） */
@Mapper
public interface ClockAuditMapper extends BaseMapperX<ClockAuditDO> {

    default List<ClockAuditDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<ClockAuditDO>().eq(ClockAuditDO::getBusinessDate, businessDate)
                .orderByAsc(ClockAuditDO::getOccurredAtUtc).orderByAsc(ClockAuditDO::getId));
    }

    default List<ClockAuditDO> selectListByOrderId(Long orderId) {
        return selectList(new LambdaQueryWrapperX<ClockAuditDO>().eq(ClockAuditDO::getOrderId, orderId)
                .orderByAsc(ClockAuditDO::getOccurredAtUtc).orderByAsc(ClockAuditDO::getId));
    }

}
