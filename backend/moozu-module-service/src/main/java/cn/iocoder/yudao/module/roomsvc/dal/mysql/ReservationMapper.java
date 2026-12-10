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

/** 预订（门店级） */
@Mapper
public interface ReservationMapper extends BaseMapperX<ReservationDO> {

    default ReservationDO selectByIdempotencyKey(String key) {
        return selectOne(ReservationDO::getIdempotencyKey, key);
    }

    default ReservationDO selectByReservationNo(String no) {
        return selectOne(ReservationDO::getReservationNo, no);
    }

    /** 与 [start, end) 重叠的有效预订（待到店 / 已到店） */
    default List<ReservationDO> selectActiveOverlapping(LocalDateTime start, LocalDateTime end) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>()
                .in(ReservationDO::getStatus, ReservationDO.BOOKED, ReservationDO.ARRIVED)
                .lt(ReservationDO::getStartUtc, end).gt(ReservationDO::getEndUtc, start));
    }

    default List<ReservationDO> selectListByFilter(LocalDate businessDate, String status, Long accountId) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>().eqIfPresent(ReservationDO::getBusinessDate, businessDate)
                .eqIfPresent(ReservationDO::getStatus, status).eqIfPresent(ReservationDO::getAccountId, accountId)
                .orderByAsc(ReservationDO::getStartUtc));
    }

    /** 某全局账号在某状态的预订数（门店条件由拦截器拼接；品牌级统计时调用方在 StoreUtils.executeIgnore 下调用，仍受租户隔离） */
    default long selectCountByAccountAndStatus(Long accountId, String status) {
        return selectCount(new LambdaQueryWrapperX<ReservationDO>().eq(ReservationDO::getAccountId, accountId)
                .eq(ReservationDO::getStatus, status));
    }

    /** 即将到店（房态"预订将至"）：待到店且开始时间早于 until */
    default List<ReservationDO> selectBookedStartingBefore(LocalDateTime until) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>().eq(ReservationDO::getStatus, ReservationDO.BOOKED)
                .lt(ReservationDO::getStartUtc, until));
    }

    default ReservationDO selectByDepositRefAcrossStores(String ref) {
        return selectOne(ReservationDO::getDepositPaymentRef, ref);
    }

    /** 超时未到店：BOOKED → NO_SHOW（惰性释放）；已收定金按配置没收 */
    @Update("UPDATE moozu_svc_reservation SET status = 'NO_SHOW', released_at_utc = #{now}, release_reason = '超过保留时间未到店，自动释放', "
            + "deposit_status = CASE WHEN deposit_status = 'PAID' AND #{forfeit} THEN 'FORFEITED' ELSE deposit_status END "
            + "WHERE status = 'BOOKED' AND hold_until_utc <= #{now} AND deleted = 0")
    int releaseOverdue(@Param("now") LocalDateTime now, @Param("forfeit") boolean forfeit);

    /**
     * 手动标记爽约（B2）：BOOKED → NO_SHOW，须已过保留时间，或 force（经理强制）；定金状态由调用方按配置算好。
     */
    @Update("UPDATE moozu_svc_reservation SET status = 'NO_SHOW', released_at_utc = #{now}, release_reason = #{reason}, "
            + "deposit_status = #{depositStatus} "
            + "WHERE id = #{id} AND status = 'BOOKED' AND (hold_until_utc <= #{now} OR #{force}) AND deleted = 0")
    int markNoShow(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("reason") String reason,
                   @Param("depositStatus") String depositStatus, @Param("force") boolean force);

    @Update("UPDATE moozu_svc_reservation SET status = 'CANCELLED', released_at_utc = #{now}, release_reason = #{reason}, "
            + "deposit_status = #{depositStatus} WHERE id = #{id} AND status = 'BOOKED' AND deleted = 0")
    int cancel(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("reason") String reason,
               @Param("depositStatus") String depositStatus);

    @Update("UPDATE moozu_svc_reservation SET status = 'ARRIVED', arrived_at_utc = #{now}, session_id = #{sessionId}, "
            + "room_id = #{roomId} WHERE id = #{id} AND status = 'BOOKED' AND hold_until_utc > #{now} AND deleted = 0")
    int arrive(@Param("id") Long id, @Param("roomId") Long roomId, @Param("sessionId") Long sessionId,
               @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_svc_reservation SET deposit_status = 'PENDING', deposit_method = #{method}, deposit_payment_ref = #{ref} "
            + "WHERE id = #{id} AND deposit_status IN ('NONE', 'PENDING') AND status = 'BOOKED' AND deleted = 0")
    int depositPending(@Param("id") Long id, @Param("method") String method, @Param("ref") String ref);

    @Update("UPDATE moozu_svc_reservation SET deposit_status = 'PAID', deposit_method = #{method}, "
            + "deposit_payment_ref = COALESCE(#{ref}, deposit_payment_ref), deposit_paid_at_utc = #{now} "
            + "WHERE id = #{id} AND deposit_status IN ('NONE', 'PENDING') AND deposit_amount > 0 AND deleted = 0")
    int depositPaid(@Param("id") Long id, @Param("method") String method, @Param("ref") String ref,
                    @Param("now") LocalDateTime now);

    /** 定金抵扣账单：PAID → APPLIED（只能一次） */
    @Update("UPDATE moozu_svc_reservation SET deposit_status = 'APPLIED' WHERE id = #{id} AND deposit_status = 'PAID' "
            + "AND status = 'ARRIVED' AND deleted = 0")
    int applyDeposit(@Param("id") Long id);

    /** 离店（会话结清关台 / 误开台取消）：ARRIVED → COMPLETED，释放排他约束里的预订时段 */
    @Update("UPDATE moozu_svc_reservation SET status = 'COMPLETED', released_at_utc = #{now}, release_reason = #{reason} "
            + "WHERE session_id = #{sessionId} AND status = 'ARRIVED' AND deleted = 0")
    int completeBySession(@Param("sessionId") Long sessionId, @Param("now") LocalDateTime now, @Param("reason") String reason);

}
