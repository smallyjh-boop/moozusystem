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

/** 挂账月结对账单（品牌级） */
@Mapper
public interface CorpStatementMapper extends BaseMapperX<CorpStatementDO> {

    default CorpStatementDO selectByPeriod(Long customerId, String period) {
        return selectOne(CorpStatementDO::getCustomerId, customerId, CorpStatementDO::getPeriod, period);
    }

    default List<CorpStatementDO> selectListByCustomerId(Long customerId) {
        return selectList(new LambdaQueryWrapperX<CorpStatementDO>().eq(CorpStatementDO::getCustomerId, customerId)
                .orderByAsc(CorpStatementDO::getPeriod));
    }

    /** 逾期未结清的对账单 */
    default List<CorpStatementDO> selectOverdue(Long customerId, LocalDate today) {
        return selectList(new LambdaQueryWrapperX<CorpStatementDO>().eq(CorpStatementDO::getCustomerId, customerId)
                .eq(CorpStatementDO::getStatus, CorpStatementDO.OPEN).lt(CorpStatementDO::getDueDate, today));
    }

    @Update("UPDATE moozu_svc_corp_statement SET charge_count = charge_count + #{count}, charge_amount = charge_amount + #{amount}, "
            + "settled_amount = settled_amount + #{settled}, status = CASE WHEN settled_amount + #{settled} >= charge_amount + #{amount} "
            + "THEN 'SETTLED' ELSE 'OPEN' END WHERE id = #{id} AND deleted = 0")
    int addCharges(@Param("id") Long id, @Param("count") int count, @Param("amount") long amount, @Param("settled") long settled);

    @Update("UPDATE moozu_svc_corp_statement SET settled_amount = settled_amount + #{amount}, "
            + "status = CASE WHEN settled_amount + #{amount} >= charge_amount THEN 'SETTLED' ELSE 'OPEN' END "
            + "WHERE id = #{id} AND settled_amount + #{amount} <= charge_amount AND deleted = 0")
    int settle(@Param("id") Long id, @Param("amount") long amount);

}
