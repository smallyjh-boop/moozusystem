package cn.iocoder.yudao.module.pay.dal.mysql;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 支付单（门店级）：状态流转全部是条件更新，返回 0 表示状态已被别人改变 */
@Mapper
public interface MoozuPayOrderMapper extends BaseMapperX<MoozuPayOrderDO> {

    default MoozuPayOrderDO selectByOrderNo(String orderNo) {
        return selectOne(MoozuPayOrderDO::getOrderNo, orderNo);
    }

    default MoozuPayOrderDO selectByIdempotencyKey(String key) {
        return selectOne(MoozuPayOrderDO::getIdempotencyKey, key);
    }

    default List<MoozuPayOrderDO> selectListByBillId(Long billId) {
        return selectList(new LambdaQueryWrapperX<MoozuPayOrderDO>().eq(MoozuPayOrderDO::getBillId, billId)
                .orderByAsc(MoozuPayOrderDO::getCreatedAtUtc));
    }

    default List<MoozuPayOrderDO> selectListByBusinessDate(LocalDate date) {
        return selectList(new LambdaQueryWrapperX<MoozuPayOrderDO>().eq(MoozuPayOrderDO::getBusinessDate, date)
                .orderByAsc(MoozuPayOrderDO::getCreatedAtUtc));
    }

    /** 按营业日分页（可选状态、通道），新的在前（B2） */
    default PageResult<MoozuPayOrderDO> selectPageByBusinessDate(PageParam page, LocalDate date, String status, String channel) {
        return selectPage(page, new LambdaQueryWrapperX<MoozuPayOrderDO>().eq(MoozuPayOrderDO::getBusinessDate, date)
                .eqIfPresent(MoozuPayOrderDO::getStatus, status).eqIfPresent(MoozuPayOrderDO::getChannel, channel)
                .orderByDesc(MoozuPayOrderDO::getCreatedAtUtc).orderByDesc(MoozuPayOrderDO::getId));
    }

    /** 待补单：支付中，或已支付待入账 */
    default List<MoozuPayOrderDO> selectListPending() {
        return selectList(new LambdaQueryWrapperX<MoozuPayOrderDO>()
                .and(w -> w.eq(MoozuPayOrderDO::getStatus, "PAYING").or().eq(MoozuPayOrderDO::getApplyStatus, "PENDING")));
    }

    /** 某业务的支付单（业务收款，如一笔预订的定金） */
    default List<MoozuPayOrderDO> selectListByBiz(String bizType, Long bizId) {
        return selectList(new LambdaQueryWrapperX<MoozuPayOrderDO>().eq(MoozuPayOrderDO::getBizType, bizType)
                .eq(MoozuPayOrderDO::getBizId, bizId).orderByAsc(MoozuPayOrderDO::getCreatedAtUtc).orderByAsc(MoozuPayOrderDO::getId));
    }

    /** 本店某业务待处理的支付单：支付中、已支付待入账、退款处理中 */
    default List<MoozuPayOrderDO> selectListBizUnfinished(String bizType) {
        return selectList(new LambdaQueryWrapperX<MoozuPayOrderDO>().eq(MoozuPayOrderDO::getBizType, bizType)
                .and(w -> w.eq(MoozuPayOrderDO::getStatus, "PAYING").or().eq(MoozuPayOrderDO::getApplyStatus, "PENDING")
                        .or().eq(MoozuPayOrderDO::getRefundStatus, "PROCESSING")));
    }

    /** 本地已关闭 / 失败、通道却确认已支付（关单与付款竞态）：重新打开为待入账，后续入账或自动退款，不能丢钱 */
    @Update("UPDATE moozu_pay_order SET status = 'SUCCESS', apply_status = 'PENDING', channel_trade_no = #{tradeNo}, "
            + "success_at_utc = #{now} WHERE id = #{id} AND status IN ('CLOSED', 'FAILED')")
    int reopenPaid(@Param("id") Long id, @Param("tradeNo") String tradeNo, @Param("now") LocalDateTime now);

    /** 业务拒收：先占住退款单号再退款，之后重试只会继续退款、不会又去入账 */
    @Update("UPDATE moozu_pay_order SET auto_refund_no = #{refundNo} "
            + "WHERE id = #{id} AND apply_status = 'PENDING' AND auto_refund_no IS NULL")
    int markBizRejecting(@Param("id") Long id, @Param("refundNo") String refundNo);

    /** 业务收款入账后发起整笔退款（只能一次） */
    @Update("UPDATE moozu_pay_order SET refund_status = 'PROCESSING', auto_refund_no = #{refundNo}, refund_reason = #{reason} "
            + "WHERE id = #{id} AND status = 'SUCCESS' AND apply_status <> 'REJECTED' AND biz_type <> 'BILL' "
            + "AND refund_status IS NULL AND auto_refund_no IS NULL")
    int markBizRefunding(@Param("id") Long id, @Param("refundNo") String refundNo, @Param("reason") String reason);

    @Update("UPDATE moozu_pay_order SET refund_status = 'SUCCESS', refunded_at_utc = #{now} "
            + "WHERE id = #{id} AND refund_status = 'PROCESSING'")
    int markBizRefunded(@Param("id") Long id, @Param("now") LocalDateTime now);

    /** 支付成功：只有支付中的单能成功一次（回调、查询、被扫结果并发时只有一个赢家） */
    @Update("UPDATE moozu_pay_order SET status = 'SUCCESS', apply_status = 'PENDING', channel_trade_no = #{tradeNo}, "
            + "success_at_utc = #{now} WHERE id = #{id} AND status = 'PAYING'")
    int markSuccess(@Param("id") Long id, @Param("tradeNo") String tradeNo, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_pay_order SET apply_status = 'APPLIED', bill_payment_id = #{paymentId} "
            + "WHERE id = #{id} AND apply_status = 'PENDING'")
    int markApplied(@Param("id") Long id, @Param("paymentId") Long paymentId);

    @Update("UPDATE moozu_pay_order SET apply_status = 'REJECTED', fail_reason = #{reason}, auto_refund_no = #{refundNo} "
            + "WHERE id = #{id} AND apply_status = 'PENDING'")
    int markRejected(@Param("id") Long id, @Param("reason") String reason, @Param("refundNo") String refundNo);

    @Update("UPDATE moozu_pay_order SET status = 'CLOSED' WHERE id = #{id} AND status = 'PAYING'")
    int markClosed(@Param("id") Long id);

    @Update("UPDATE moozu_pay_order SET status = 'FAILED', fail_reason = #{reason} WHERE id = #{id} AND status = 'PAYING'")
    int markFailed(@Param("id") Long id, @Param("reason") String reason);

    @Update("UPDATE moozu_pay_order SET notify_count = notify_count + 1 WHERE id = #{id}")
    int incNotifyCount(@Param("id") Long id);

    @Update("UPDATE moozu_pay_order SET last_sync_at_utc = #{now} WHERE id = #{id}")
    int touchSync(@Param("id") Long id, @Param("now") LocalDateTime now);

}
