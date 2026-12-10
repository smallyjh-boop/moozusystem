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

/** 挂账还款（品牌级） */
@Mapper
public interface CorpRepaymentMapper extends BaseMapperX<CorpRepaymentDO> {

    default CorpRepaymentDO selectByIdempotencyKey(String key) {
        return selectOne(CorpRepaymentDO::getIdempotencyKey, key);
    }

    default List<CorpRepaymentDO> selectListByCustomerId(Long customerId) {
        return selectList(new LambdaQueryWrapperX<CorpRepaymentDO>().eq(CorpRepaymentDO::getCustomerId, customerId)
                .orderByAsc(CorpRepaymentDO::getReceivedAtUtc));
    }

}
