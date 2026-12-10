package cn.iocoder.yudao.module.roomsvc.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 出品单（门店级） */
@Mapper
public interface SvcTicketMapper extends BaseMapperX<SvcTicketDO> {

    default List<SvcTicketDO> selectListByStation(String station, Collection<String> statuses) {
        return selectList(new LambdaQueryWrapperX<SvcTicketDO>().eqIfPresent(SvcTicketDO::getStation, station)
                .in(SvcTicketDO::getStatus, statuses).orderByAsc(SvcTicketDO::getCreatedAtUtc));
    }

    /** 这些点单里还没出品完成的出品单数 */
    default long selectCountUndeliveredByOrderIds(Collection<Long> orderIds) {
        return selectCount(new LambdaQueryWrapperX<SvcTicketDO>().in(SvcTicketDO::getOrderId, orderIds)
                .in(SvcTicketDO::getStatus, List.of(SvcTicketDO.PENDING, SvcTicketDO.PRINTED)));
    }

    default List<SvcTicketDO> selectListByOrderId(Long orderId) {
        return selectList(SvcTicketDO::getOrderId, orderId);
    }

    @Update("UPDATE moozu_svc_ticket SET status = 'PRINTED', printed_at_utc = #{now}, printer_ref = #{ref} "
            + "WHERE id = #{id} AND status = 'PENDING' AND deleted = 0")
    int markPrinted(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("ref") String ref);

    @Update("UPDATE moozu_svc_ticket SET status = 'DONE', done_at_utc = #{now} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'PRINTED') AND deleted = 0")
    int markDone(@Param("id") Long id, @Param("now") LocalDateTime now);

}
