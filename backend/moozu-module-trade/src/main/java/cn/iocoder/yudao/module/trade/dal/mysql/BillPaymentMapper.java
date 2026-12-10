package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface BillPaymentMapper extends BaseMapperX<BillPaymentDO> {

    default BillPaymentDO selectByIdempotencyKey(String key) {
        return selectOne(BillPaymentDO::getIdempotencyKey, key);
    }

    default List<BillPaymentDO> selectListByBillId(Long billId) {
        return selectList(BillPaymentDO::getBillId, billId);
    }

}
