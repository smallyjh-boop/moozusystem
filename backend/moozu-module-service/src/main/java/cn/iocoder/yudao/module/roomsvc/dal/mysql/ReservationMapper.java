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
            + "WHERE id = #{id} AND status = 'BOOKED' AND (hold_until_utc <= #{now} OR #{force}) "
            + "AND NOT (deposit_status = 'PAID' AND #{depositStatus} = 'NONE') AND deleted = 0")
    int markNoShow(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("reason") String reason,
                   @Param("depositStatus") String depositStatus, @Param("force") boolean force);

    /** 取消；读到"待支付"后定金刚好到账的（会把已收的钱当成没收过）不更新，由调用方重读再处理 */
    @Update("UPDATE moozu_svc_reservation SET status = 'CANCELLED', released_at_utc = #{now}, release_reason = #{reason}, "
            + "deposit_status = #{depositStatus} WHERE id = #{id} AND status = 'BOOKED' "
            + "AND NOT (deposit_status = 'PAID' AND #{depositStatus} = 'NONE') AND deleted = 0")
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

    // ==================== 线上预订（顾客小程序） ====================

    @Update("UPDATE moozu_svc_reservation SET cancel_type = #{type} WHERE id = #{id} AND status = 'CANCELLED' AND deleted = 0")
    int setCancelType(@Param("id") Long id, @Param("type") String type);

    /** 到期未付定金自动释放（不算爽约） */
    @Update("UPDATE moozu_svc_reservation SET status = 'CANCELLED', cancel_type = 'UNPAID', deposit_status = 'NONE', "
            + "released_at_utc = #{now}, release_reason = '超过付定金时限，自动释放' "
            + "WHERE status = 'BOOKED' AND deposit_status = 'PENDING' AND pay_expires_at_utc <= #{now} AND deleted = 0")
    int releaseUnpaid(@Param("now") LocalDateTime now);

    /** 线上定金到账：待到店且待支付的才能成功 */
    @Update("UPDATE moozu_svc_reservation SET deposit_status = 'PAID', deposit_method = #{method}, deposit_payment_ref = #{ref}, "
            + "deposit_paid_at_utc = #{now} WHERE id = #{id} AND status = 'BOOKED' AND deposit_status IN ('NONE', 'PENDING') "
            + "AND deposit_amount > 0 AND deleted = 0")
    int onlineDepositPaid(@Param("id") Long id, @Param("method") String method, @Param("ref") String ref,
                          @Param("now") LocalDateTime now);

    /** 未付释放后钱到了且还有房：重新占房 */
    @Update("UPDATE moozu_svc_reservation SET status = 'BOOKED', cancel_type = NULL, released_at_utc = NULL, release_reason = NULL, "
            + "room_id = NULL, room_auto_assigned = FALSE, notice_state = NULL, booked_at_utc = #{now}, "
            + "deposit_status = 'PAID', deposit_method = #{method}, deposit_payment_ref = #{ref}, deposit_paid_at_utc = #{now} "
            + "WHERE id = #{id} AND status = 'CANCELLED' AND cancel_type = 'UNPAID' AND hold_until_utc > #{now} AND deleted = 0")
    int reviveUnpaid(@Param("id") Long id, @Param("method") String method, @Param("ref") String ref,
                     @Param("now") LocalDateTime now);

    /** 已结束的预订里仍挂着的已收定金 → 退回（只能一次） */
    @Update("UPDATE moozu_svc_reservation SET deposit_status = 'REFUNDED' WHERE id = #{id} AND deposit_status = 'PAID' "
            + "AND status IN ('NO_SHOW', 'COMPLETED', 'CANCELLED') AND deleted = 0")
    int refundLeftDeposit(@Param("id") Long id);

    /** 取消结账：抵扣过的定金恢复为已收 */
    @Update("UPDATE moozu_svc_reservation SET deposit_status = 'PAID' WHERE id = #{id} AND deposit_status = 'APPLIED' "
            + "AND status = 'ARRIVED' AND deleted = 0")
    int unapplyDeposit(@Param("id") Long id);

    /** 系统自动分房：只更新没有包房、或上次也是系统分的 */
    @Update("UPDATE moozu_svc_reservation SET room_id = #{roomId}, room_auto_assigned = TRUE "
            + "WHERE id = #{id} AND status = 'BOOKED' AND (room_id IS NULL OR room_auto_assigned) AND deleted = 0")
    int autoAssignRoom(@Param("id") Long id, @Param("roomId") Long roomId);

    /** 店员要用这间房：让出系统自动分配（之后会再分别的房） */
    @Update("UPDATE moozu_svc_reservation SET room_id = NULL, room_auto_assigned = FALSE "
            + "WHERE id = #{id} AND status = 'BOOKED' AND room_auto_assigned AND deleted = 0")
    int yieldAutoAssigned(@Param("id") Long id);

    /** 通知进度推进（先占住再发，重复扫描 / 多实例只发一次） */
    @Update("UPDATE moozu_svc_reservation SET notice_state = #{to} WHERE id = #{id} "
            + "AND COALESCE(notice_state, '') = #{from} AND status = #{status} AND deleted = 0")
    int advanceNotice(@Param("id") Long id, @Param("from") String from, @Param("to") String to, @Param("status") String status);

    /** 某账号最近 50 个预订（调用方在 StoreUtils.executeIgnore 下按本人账号查，跨本品牌门店），新的在前 */
    default List<ReservationDO> selectListByAccount(Long accountId) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>().eq(ReservationDO::getAccountId, accountId)
                .orderByDesc(ReservationDO::getStartUtc).orderByDesc(ReservationDO::getId).last("LIMIT 50"));
    }

    /** 某账号同时有效（待到店）的预订数 */
    default long selectCountBooked(Long accountId, LocalDateTime now) {
        return selectCount(new LambdaQueryWrapperX<ReservationDO>().eq(ReservationDO::getAccountId, accountId)
                .eq(ReservationDO::getStatus, ReservationDO.BOOKED).gt(ReservationDO::getHoldUntilUtc, now));
    }

    /** 某账号自 since 起的爽约次数 */
    default long selectCountNoShowSince(Long accountId, LocalDateTime since) {
        return selectCount(new LambdaQueryWrapperX<ReservationDO>().eq(ReservationDO::getAccountId, accountId)
                .eq(ReservationDO::getStatus, ReservationDO.NO_SHOW).ge(ReservationDO::getStartUtc, since));
    }

    /** 本店已结束、线上定金还挂在"已收"的预订 */
    default List<ReservationDO> selectLeftOnlineDeposits(String method) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>()
                .in(ReservationDO::getStatus, ReservationDO.NO_SHOW, ReservationDO.COMPLETED, ReservationDO.CANCELLED)
                .eq(ReservationDO::getDepositStatus, ReservationDO.DEPOSIT_PAID).eq(ReservationDO::getDepositMethod, method));
    }

    /** 本店待发通知的线上预订：待到店的，或近期取消还没通知的 */
    default List<ReservationDO> selectNoticePending(LocalDateTime cancelledSince) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>().eq(ReservationDO::getSource, ReservationDO.SOURCE_MINI_APP)
                .and(w -> w.and(b -> b.eq(ReservationDO::getStatus, ReservationDO.BOOKED)
                                .and(n -> n.isNull(ReservationDO::getNoticeState)
                                        .or().ne(ReservationDO::getNoticeState, "REMINDED")))
                        .or(c -> c.eq(ReservationDO::getStatus, ReservationDO.CANCELLED)
                                .ge(ReservationDO::getReleasedAtUtc, cancelledSince)
                                .and(n -> n.isNull(ReservationDO::getNoticeState)
                                        .or().ne(ReservationDO::getNoticeState, "CANCELLED")))));
    }

    /** 本店线上来源、until 前开始的待到店预订（门店停用时自动取消） */
    default List<ReservationDO> selectOnlineBookedBefore(LocalDateTime until) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>().eq(ReservationDO::getSource, ReservationDO.SOURCE_MINI_APP)
                .eq(ReservationDO::getStatus, ReservationDO.BOOKED).lt(ReservationDO::getStartUtc, until));
    }

    default List<ReservationDO> selectListBySessions(java.util.Collection<Long> sessionIds) {
        return selectList(new LambdaQueryWrapperX<ReservationDO>().in(ReservationDO::getSessionId, sessionIds)
                .orderByAsc(ReservationDO::getId));
    }

}
