package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface RoomSessionMapper extends BaseMapperX<RoomSessionDO> {

    default RoomSessionDO selectByIdempotencyKey(String key) {
        return selectOne(RoomSessionDO::getIdempotencyKey, key);
    }

    default List<RoomSessionDO> selectListByBusinessDate(java.time.LocalDate businessDate) {
        return selectList(RoomSessionDO::getBusinessDate, businessDate);
    }

    default List<RoomSessionDO> selectListByMergedInto(Long sessionId) {
        return selectList(RoomSessionDO::getMergedIntoSessionId, sessionId);
    }

    /** 状态转换：只有 from 状态时才更新 */
    @Update("UPDATE moozu_room_session SET status = #{to} WHERE id = #{id} AND status = #{from}")
    int updateStatus(@Param("id") Long id, @Param("from") String from, @Param("to") String to);

    /** 绑定 / 解绑会员：只有消费中的会话可以改（结账计价时读取） */
    @Update("UPDATE moozu_room_session SET member_id = #{memberId} WHERE id = #{id} AND status = 'OPEN'")
    int updateMember(@Param("id") Long id, @Param("memberId") Long memberId);

    @Update("UPDATE moozu_room_session SET status = 'MERGED', merged_into_session_id = #{targetId} "
            + "WHERE id = #{id} AND status = 'OPEN'")
    int markMerged(@Param("id") Long id, @Param("targetId") Long targetId);

    /** 连环并房（A 并入 B，B 再并入 C）：B 名下已并入的会话改挂到 C，结账时才不会漏算、漏释放 */
    @Update("UPDATE moozu_room_session SET merged_into_session_id = #{targetId} "
            + "WHERE merged_into_session_id = #{id} AND status = 'MERGED'")
    int moveMergedChildren(@Param("id") Long id, @Param("targetId") Long targetId);

    @Update("UPDATE moozu_room_session SET status = 'CANCELLED', closed_at_utc = #{now} WHERE id = #{id} AND status = 'OPEN'")
    int markCancelled(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_room_session SET status = 'CLOSED', closed_at_utc = #{now} "
            + "WHERE (id = #{id} OR merged_into_session_id = #{id}) AND status IN ('SETTLING', 'MERGED')")
    int closeWithMerged(@Param("id") Long id, @Param("now") LocalDateTime now);

}
