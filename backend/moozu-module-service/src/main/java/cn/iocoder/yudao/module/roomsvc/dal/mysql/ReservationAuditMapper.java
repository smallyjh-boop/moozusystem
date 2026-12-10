package cn.iocoder.yudao.module.roomsvc.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationAuditDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.List;

/** 预订人工操作审计（门店级，只追加） */
@Mapper
public interface ReservationAuditMapper extends BaseMapperX<ReservationAuditDO> {

    default List<ReservationAuditDO> selectListByFilter(Long reservationId, LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<ReservationAuditDO>()
                .eqIfPresent(ReservationAuditDO::getReservationId, reservationId)
                .eqIfPresent(ReservationAuditDO::getBusinessDate, businessDate)
                .orderByDesc(ReservationAuditDO::getOccurredAtUtc));
    }

}
