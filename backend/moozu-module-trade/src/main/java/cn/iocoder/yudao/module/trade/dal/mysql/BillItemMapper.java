package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

@Mapper
public interface BillItemMapper extends BaseMapperX<BillItemDO> {

    default BillItemDO selectByIdempotencyKey(String key) {
        return selectOne(BillItemDO::getIdempotencyKey, key);
    }

    default BillItemDO selectByReversesItemId(Long itemId) {
        return selectOne(BillItemDO::getReversesItemId, itemId);
    }

    default List<BillItemDO> selectListByBillIds(Collection<Long> billIds) {
        return selectList(new LambdaQueryWrapperX<BillItemDO>().in(BillItemDO::getBillId, billIds)
                .orderByAsc(BillItemDO::getBillId).orderByAsc(BillItemDO::getSeq));
    }

}
