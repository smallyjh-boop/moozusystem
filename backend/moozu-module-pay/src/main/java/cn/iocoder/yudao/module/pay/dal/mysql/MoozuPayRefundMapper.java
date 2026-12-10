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

/** 退款（门店级，只追加；状态只从 PROCESSING 流转一次） */
@Mapper
public interface MoozuPayRefundMapper extends BaseMapperX<MoozuPayRefundDO> {

    default MoozuPayRefundDO selectByIdempotencyKey(String key) {
        return selectOne(MoozuPayRefundDO::getIdempotencyKey, key);
    }

    default MoozuPayRefundDO selectByRefundNo(String refundNo) {
        return selectOne(MoozuPayRefundDO::getRefundNo, refundNo);
    }

    default List<MoozuPayRefundDO> selectListByBillId(Long billId) {
        return selectList(new LambdaQueryWrapperX<MoozuPayRefundDO>().eq(MoozuPayRefundDO::getBillId, billId)
                .orderByAsc(MoozuPayRefundDO::getCreatedAtUtc));
    }

    default List<MoozuPayRefundDO> selectListByPaymentId(Long paymentId) {
        return selectList(MoozuPayRefundDO::getPaymentId, paymentId);
    }

    default List<MoozuPayRefundDO> selectListByBusinessDate(LocalDate date) {
        return selectList(MoozuPayRefundDO::getBusinessDate, date);
    }

    /** 按营业日分页（可选状态、收款方式），新的在前（B2） */
    default PageResult<MoozuPayRefundDO> selectPageByBusinessDate(PageParam page, LocalDate date, String status, String method) {
        return selectPage(page, new LambdaQueryWrapperX<MoozuPayRefundDO>().eq(MoozuPayRefundDO::getBusinessDate, date)
                .eqIfPresent(MoozuPayRefundDO::getStatus, status).eqIfPresent(MoozuPayRefundDO::getMethod, method)
                .orderByDesc(MoozuPayRefundDO::getCreatedAtUtc).orderByDesc(MoozuPayRefundDO::getId));
    }

    default List<MoozuPayRefundDO> selectListByStatus(String status) {
        return selectList(MoozuPayRefundDO::getStatus, status);
    }

    /** 退款成功时间在 [from, to) 内的成功退款（交班汇总） */
    default List<MoozuPayRefundDO> selectListSucceededBetween(LocalDateTime from, LocalDateTime to) {
        return selectList(new LambdaQueryWrapperX<MoozuPayRefundDO>().eq(MoozuPayRefundDO::getStatus, "SUCCESS")
                .ge(MoozuPayRefundDO::getRefundedAtUtc, from).lt(MoozuPayRefundDO::getRefundedAtUtc, to));
    }

    @Update("UPDATE moozu_pay_refund SET status = 'SUCCESS', channel_refund_id = #{channelRefundId}, "
            + "reversal_payment_id = #{reversalPaymentId}, refund_mode = #{mode}, refunded_at_utc = #{now} "
            + "WHERE id = #{id} AND status = 'PROCESSING'")
    int markSuccess(@Param("id") Long id, @Param("channelRefundId") String channelRefundId,
                    @Param("reversalPaymentId") Long reversalPaymentId, @Param("mode") String mode,
                    @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_pay_refund SET status = 'FAILED', fail_reason = #{reason} WHERE id = #{id} AND status = 'PROCESSING'")
    int markFailed(@Param("id") Long id, @Param("reason") String reason);

}
