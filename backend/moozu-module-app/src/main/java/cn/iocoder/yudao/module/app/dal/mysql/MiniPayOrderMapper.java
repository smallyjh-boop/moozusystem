package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniPayOrderDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 小程序支付单（门店级） */
@Mapper
public interface MiniPayOrderMapper extends BaseMapperX<MiniPayOrderDO> {

    default MiniPayOrderDO selectByOutTradeNo(String outTradeNo) {
        return selectOne(MiniPayOrderDO::getOutTradeNo, outTradeNo);
    }

    default MiniPayOrderDO selectByIdempotencyKey(String idempotencyKey) {
        return selectOne(MiniPayOrderDO::getIdempotencyKey, idempotencyKey);
    }

    default List<MiniPayOrderDO> selectListBySession(Long sessionId) {
        return selectList(new LambdaQueryWrapperX<MiniPayOrderDO>()
                .eq(MiniPayOrderDO::getSessionId, sessionId)
                .orderByDesc(MiniPayOrderDO::getId));
    }

    @Update("UPDATE moozu_app_pay_order SET prepay_id = #{prepayId} WHERE id = #{id} AND status = 'CREATED'")
    int setPrepayId(@Param("id") Long id, @Param("prepayId") String prepayId);

    /** 回调：CREATED → PAID（条件更新，重复回调只有一次成功） */
    @Update("UPDATE moozu_app_pay_order SET status = 'PAID', transaction_id = #{transactionId}, paid_at_utc = #{now} "
            + "WHERE id = #{id} AND status = 'CREATED'")
    int markPaid(@Param("id") Long id, @Param("transactionId") String transactionId, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_app_pay_order SET bill_payment_id = #{paymentId}, apply_error = #{error} WHERE id = #{id}")
    int setApplied(@Param("id") Long id, @Param("paymentId") Long paymentId, @Param("error") String error);

}
