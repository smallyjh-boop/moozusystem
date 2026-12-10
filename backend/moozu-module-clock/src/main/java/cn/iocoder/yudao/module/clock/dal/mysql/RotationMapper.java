package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.RotationDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技师在店工作状态（门店级）。状态变化都是条件原子更新，返回 0 表示状态已被别人改变。
 */
@Mapper
public interface RotationMapper extends BaseMapperX<RotationDO> {

    default RotationDO selectByTechnicianId(Long technicianId) {
        return selectOne(RotationDO::getTechnicianId, technicianId);
    }

    default List<RotationDO> selectListByStatus(String workStatus) {
        return selectList(new LambdaQueryWrapperX<RotationDO>().eq(RotationDO::getWorkStatus, workStatus)
                .orderByAsc(RotationDO::getQueueAtUtc).orderByAsc(RotationDO::getId));
    }

    /** 派钟：空闲 → 上钟中 */
    @Update("UPDATE moozu_clock_rotation SET work_status = 'BUSY', current_order_id = #{orderId} "
            + "WHERE id = #{id} AND work_status = 'IDLE'")
    int markBusy(@Param("id") Long id, @Param("orderId") Long orderId);

    /** 下钟 / 退钟：上钟中 → 空闲，按规则刷新排队时间 */
    @Update("UPDATE moozu_clock_rotation SET work_status = 'IDLE', current_order_id = NULL, queue_at_utc = #{queueAt}, "
            + "last_end_at_utc = COALESCE(#{lastEnd}, last_end_at_utc) "
            + "WHERE id = #{id} AND work_status = 'BUSY' AND current_order_id = #{orderId}")
    int release(@Param("id") Long id, @Param("orderId") Long orderId, @Param("queueAt") LocalDateTime queueAt,
                @Param("lastEnd") LocalDateTime lastEnd);

    /** 上班 / 休息 / 下班之间的切换（上钟中不能切换） */
    @Update("UPDATE moozu_clock_rotation SET work_status = #{to}, queue_at_utc = #{queueAt}, "
            + "checked_in_at_utc = COALESCE(#{checkedInAt}, checked_in_at_utc) "
            + "WHERE id = #{id} AND work_status = #{from}")
    int changeStatus(@Param("id") Long id, @Param("from") String from, @Param("to") String to,
                     @Param("queueAt") LocalDateTime queueAt, @Param("checkedInAt") LocalDateTime checkedInAt);

}
