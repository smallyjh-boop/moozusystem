package cn.iocoder.yudao.module.pay.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 收款可退余额（门店级）：条件累加，绝不超退 */
@Mapper
public interface MoozuPayRefundableMapper extends BaseMapperX<MoozuPayRefundableDO> {

    default MoozuPayRefundableDO selectByPaymentId(Long paymentId) {
        return selectOne(MoozuPayRefundableDO::getPaymentId, paymentId);
    }

    default List<MoozuPayRefundableDO> selectListByBillId(Long billId) {
        return selectList(MoozuPayRefundableDO::getBillId, billId);
    }

    /** 占用可退额度：累计退款不超过原收款，超出返回 0 */
    @Update("UPDATE moozu_pay_refundable SET refunded_amount = refunded_amount + #{amount} "
            + "WHERE payment_id = #{paymentId} AND refunded_amount + #{amount} <= paid_amount")
    int addRefunded(@Param("paymentId") Long paymentId, @Param("amount") long amount);

    /** 退款失败：释放占用的额度 */
    @Update("UPDATE moozu_pay_refundable SET refunded_amount = refunded_amount - #{amount} "
            + "WHERE payment_id = #{paymentId} AND refunded_amount >= #{amount}")
    int releaseRefunded(@Param("paymentId") Long paymentId, @Param("amount") long amount);

}
