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

/** 存酒（门店级） */
@Mapper
public interface WineDepositMapper extends BaseMapperX<WineDepositDO> {

    default WineDepositDO selectByIdempotencyKey(String key) {
        return selectOne(WineDepositDO::getIdempotencyKey, key);
    }

    default WineDepositDO selectByDepositNo(String depositNo) {
        return selectOne(WineDepositDO::getDepositNo, depositNo);
    }

    default List<WineDepositDO> selectListByFilter(Long accountId, Long memberId, String status) {
        return selectList(new LambdaQueryWrapperX<WineDepositDO>().eqIfPresent(WineDepositDO::getAccountId, accountId)
                .eqIfPresent(WineDepositDO::getMemberId, memberId).eqIfPresent(WineDepositDO::getStatus, status)
                .orderByDesc(WineDepositDO::getDepositedAtUtc));
    }

    /** 到期日早于 today 仍在寄存中的 */
    default List<WineDepositDO> selectExpiredStored(LocalDate today) {
        return selectList(new LambdaQueryWrapperX<WineDepositDO>().eq(WineDepositDO::getStatus, WineDepositDO.STORED)
                .lt(WineDepositDO::getExpireDate, today));
    }

    /** 取酒：剩余数量条件原子扣减（寄存中、未过期、数量够） */
    @Update("UPDATE moozu_svc_wine SET remaining = remaining - #{qty}, "
            + "status = CASE WHEN remaining - #{qty} = 0 THEN 'TAKEN' ELSE status END "
            + "WHERE id = #{id} AND status = 'STORED' AND remaining >= #{qty} AND expire_date >= #{today} AND deleted = 0")
    int take(@Param("id") Long id, @Param("qty") int qty, @Param("today") LocalDate today);

    @Update("UPDATE moozu_svc_wine SET expire_date = #{expireDate}, status = 'STORED' "
            + "WHERE id = #{id} AND status IN ('STORED', 'EXPIRED') AND remaining > 0 AND deleted = 0")
    int extend(@Param("id") Long id, @Param("expireDate") LocalDate expireDate);

    @Update("UPDATE moozu_svc_wine SET status = 'EXPIRED' WHERE id = #{id} AND status = 'STORED' "
            + "AND expire_date < #{today} AND deleted = 0")
    int expire(@Param("id") Long id, @Param("today") LocalDate today);

    @Update("UPDATE moozu_svc_wine SET status = 'DISPOSED' WHERE id = #{id} AND status = 'EXPIRED' AND deleted = 0")
    int dispose(@Param("id") Long id);

}
