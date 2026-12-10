package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface BillPaymentMapper extends BaseMapperX<BillPaymentDO> {

    default BillPaymentDO selectByIdempotencyKey(String key) {
        return selectOne(BillPaymentDO::getIdempotencyKey, key);
    }

    default List<BillPaymentDO> selectListByBillId(Long billId) {
        return selectList(BillPaymentDO::getBillId, billId);
    }

    /** 收款时间在 [from, to) 内的收款（交班汇总用） */
    default List<BillPaymentDO> selectListByPaidAtBetween(LocalDateTime from, LocalDateTime to) {
        return selectList(new LambdaQueryWrapperX<BillPaymentDO>()
                .ge(BillPaymentDO::getPaidAtUtc, from).lt(BillPaymentDO::getPaidAtUtc, to));
    }

    default List<BillPaymentDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(BillPaymentDO::getBusinessDate, businessDate);
    }

}
