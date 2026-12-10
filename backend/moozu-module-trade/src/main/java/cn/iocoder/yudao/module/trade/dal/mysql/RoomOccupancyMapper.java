package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Mapper
public interface RoomOccupancyMapper extends BaseMapperX<RoomOccupancyDO> {

    default RoomOccupancyDO selectActiveBySession(Long sessionId) {
        return selectOne(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .eq(RoomOccupancyDO::getSessionId, sessionId).isNotNull(RoomOccupancyDO::getActiveRoomId));
    }

    default List<RoomOccupancyDO> selectListBySessions(Collection<Long> sessionIds) {
        return selectList(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .in(RoomOccupancyDO::getSessionId, sessionIds).orderByAsc(RoomOccupancyDO::getStartAtUtc));
    }

    /** 结束占用段：释放唯一索引 */
    @Update("UPDATE moozu_room_occupancy SET end_at_utc = #{now}, active_room_id = NULL "
            + "WHERE id = #{id} AND active_room_id IS NOT NULL")
    int closeSegment(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update({"<script>UPDATE moozu_room_occupancy SET end_at_utc = #{now}, active_room_id = NULL ",
            "WHERE active_room_id IS NOT NULL AND session_id IN ",
            "<foreach collection='sessionIds' item='sid' open='(' separator=',' close=')'>#{sid}</foreach></script>"})
    int closeAllActive(@Param("sessionIds") Collection<Long> sessionIds, @Param("now") LocalDateTime now);

}
