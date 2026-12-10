package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * 钟单（门店级）。状态变化都是条件原子更新（行锁），返回 0 表示状态已变化。
 */
@Mapper
public interface ClockOrderMapper extends BaseMapperX<ClockOrderDO> {

    default ClockOrderDO selectByIdempotencyKey(String key) {
        return selectOne(ClockOrderDO::getIdempotencyKey, key);
    }

    default List<ClockOrderDO> selectListBySessionIds(Collection<Long> sessionIds) {
        return selectList(new LambdaQueryWrapperX<ClockOrderDO>().in(ClockOrderDO::getSessionId, sessionIds)
                .orderByAsc(ClockOrderDO::getDispatchedAtUtc));
    }

    default List<ClockOrderDO> selectActiveListBySessionIds(Collection<Long> sessionIds) {
        return selectList(new LambdaQueryWrapperX<ClockOrderDO>().in(ClockOrderDO::getSessionId, sessionIds)
                .in(ClockOrderDO::getStatus, ClockOrderDO.ACTIVE));
    }

    default List<ClockOrderDO> selectActiveList() {
        return selectList(new LambdaQueryWrapperX<ClockOrderDO>().in(ClockOrderDO::getStatus, ClockOrderDO.ACTIVE));
    }

    /** 上钟中且计划下钟时间不晚于 before 的钟（超时转加钟扫描，E4） */
    default List<ClockOrderDO> selectInServiceEndedBefore(LocalDateTime before) {
        return selectList(new LambdaQueryWrapperX<ClockOrderDO>().eq(ClockOrderDO::getStatus, ClockOrderDO.IN_SERVICE)
                .le(ClockOrderDO::getPlannedEndAtUtc, before));
    }

    default ClockOrderDO selectActiveByTechnicianId(Long technicianId) {
        return selectFirstOne(new LambdaQueryWrapperX<ClockOrderDO>().eq(ClockOrderDO::getTechnicianId, technicianId)
                .in(ClockOrderDO::getStatus, ClockOrderDO.ACTIVE).orderByDesc(ClockOrderDO::getDispatchedAtUtc));
    }

    /** 某客位上进行中（已派 / 上钟中）的钟数 */
    default long selectActiveCountBySeat(Long seatId) {
        return selectCount(new LambdaQueryWrapperX<ClockOrderDO>().eq(ClockOrderDO::getSeatId, seatId)
                .in(ClockOrderDO::getStatus, ClockOrderDO.ACTIVE));
    }

    /** 某营业日内未取消的钟（LEAST_CLOCKS_TODAY 排队策略用） */
    default List<ClockOrderDO> selectNotCancelledByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<ClockOrderDO>().eq(ClockOrderDO::getBusinessDate, businessDate)
                .ne(ClockOrderDO::getStatus, ClockOrderDO.CANCELLED));
    }

    /**
     * 钟单分页（当前门店，门店条件由拦截器追加）：营业日区间、技师、状态集合、包房都可选；按派钟时间倒序。
     */
    default PageResult<ClockOrderDO> selectPage(PageParam page, LocalDate from, LocalDate to, Long technicianId,
                                                Collection<String> statuses, Long roomId) {
        return selectPage(page, new LambdaQueryWrapperX<ClockOrderDO>()
                .geIfPresent(ClockOrderDO::getBusinessDate, from)
                .leIfPresent(ClockOrderDO::getBusinessDate, to)
                .eqIfPresent(ClockOrderDO::getTechnicianId, technicianId)
                .inIfPresent(ClockOrderDO::getStatus, statuses)
                .eqIfPresent(ClockOrderDO::getRoomId, roomId)
                .orderByDesc(ClockOrderDO::getDispatchedAtUtc).orderByDesc(ClockOrderDO::getId));
    }

    /** 上钟：已派 → 上钟中 */
    @Update("UPDATE moozu_clock_order SET status = 'IN_SERVICE', started_at_utc = #{now}, planned_end_at_utc = #{plannedEnd} "
            + "WHERE id = #{id} AND status = 'DISPATCHED'")
    int start(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("plannedEnd") LocalDateTime plannedEnd);

    /** 顾客确认加钟：只对进行中的钟生效（与下钟、退钟争同一行锁） */
    @Update("UPDATE moozu_clock_order SET extension_units = extension_units + #{units} "
            + "WHERE id = #{id} AND status IN ('DISPATCHED', 'IN_SERVICE')")
    int addExtensionUnits(@Param("id") Long id, @Param("units") int units);

    @Update("UPDATE moozu_clock_order SET planned_end_at_utc = #{plannedEnd} WHERE id = #{id}")
    int setPlannedEnd(@Param("id") Long id, @Param("plannedEnd") LocalDateTime plannedEnd);

    /** 下钟：上钟中 → 已下钟，技师占用区间到此结束 */
    @Update("UPDATE moozu_clock_order SET status = 'FINISHED', finished_at_utc = #{now}, slot_end_utc = #{now} "
            + "WHERE id = #{id} AND status = 'IN_SERVICE'")
    int finish(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_clock_order SET actual_minutes = #{actualMinutes}, billed_units = #{billedUnits}, "
            + "bill_amount = #{billAmount}, bill_item_id = #{billItemId}, operator_user_id = #{operator} "
            + "WHERE id = #{id} AND status = 'FINISHED'")
    int setBilling(@Param("id") Long id, @Param("actualMinutes") int actualMinutes, @Param("billedUnits") int billedUnits,
                   @Param("billAmount") long billAmount, @Param("billItemId") Long billItemId,
                   @Param("operator") Long operator);

    /** 退钟：从指定状态 → 已退钟，技师占用区间到此结束（排他约束不再计入） */
    @Update("UPDATE moozu_clock_order SET status = 'CANCELLED', cancelled_at_utc = #{now}, slot_end_utc = #{now}, "
            + "cancel_reason = #{reason}, operator_user_id = #{operator} WHERE id = #{id} AND status = #{from}")
    int cancel(@Param("id") Long id, @Param("from") String from, @Param("now") LocalDateTime now,
               @Param("reason") String reason, @Param("operator") Long operator);

}
