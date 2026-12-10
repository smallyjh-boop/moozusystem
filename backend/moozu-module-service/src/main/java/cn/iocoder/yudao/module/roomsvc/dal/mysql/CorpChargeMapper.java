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

/** 挂账记录（品牌级） */
@Mapper
public interface CorpChargeMapper extends BaseMapperX<CorpChargeDO> {

    default CorpChargeDO selectByPaymentId(Long paymentId) {
        return selectOne(CorpChargeDO::getPaymentId, paymentId);
    }

    default List<CorpChargeDO> selectListByCustomer(Long customerId, LocalDate from, LocalDate to) {
        return selectList(new LambdaQueryWrapperX<CorpChargeDO>().eq(CorpChargeDO::getCustomerId, customerId)
                .geIfPresent(CorpChargeDO::getBusinessDate, from).leIfPresent(CorpChargeDO::getBusinessDate, to)
                .orderByAsc(CorpChargeDO::getChargedAtUtc).orderByAsc(CorpChargeDO::getId));
    }

    default List<CorpChargeDO> selectUnstatementedInPeriod(Long customerId, LocalDate from, LocalDate to) {
        return selectList(new LambdaQueryWrapperX<CorpChargeDO>().eq(CorpChargeDO::getCustomerId, customerId)
                .isNull(CorpChargeDO::getStatementId).between(CorpChargeDO::getBusinessDate, from, to));
    }

    default List<CorpChargeDO> selectListByStatementId(Long statementId) {
        return selectList(new LambdaQueryWrapperX<CorpChargeDO>().eq(CorpChargeDO::getStatementId, statementId)
                .orderByAsc(CorpChargeDO::getChargedAtUtc));
    }

    /** 未核销完的挂账，按发生先后（还款核销顺序） */
    default List<CorpChargeDO> selectUnsettled(Long customerId) {
        return selectList(new LambdaQueryWrapperX<CorpChargeDO>().eq(CorpChargeDO::getCustomerId, customerId)
                .apply("settled_amount < amount").orderByAsc(CorpChargeDO::getChargedAtUtc).orderByAsc(CorpChargeDO::getId));
    }

    @Update("UPDATE moozu_svc_corp_charge SET statement_id = #{statementId} WHERE id = #{id} AND statement_id IS NULL AND deleted = 0")
    int attachStatement(@Param("id") Long id, @Param("statementId") Long statementId);

    @Update("UPDATE moozu_svc_corp_charge SET settled_amount = settled_amount + #{amount} "
            + "WHERE id = #{id} AND settled_amount + #{amount} <= amount AND deleted = 0")
    int settle(@Param("id") Long id, @Param("amount") long amount);

}
