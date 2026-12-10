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

/** 收银班次（门店级） */
@Mapper
public interface MoozuPayShiftMapper extends BaseMapperX<MoozuPayShiftDO> {

    default MoozuPayShiftDO selectOpenByCashier(Long cashierUserId) {
        return selectOne(new LambdaQueryWrapperX<MoozuPayShiftDO>().eq(MoozuPayShiftDO::getCashierUserId, cashierUserId)
                .eq(MoozuPayShiftDO::getStatus, "OPEN"));
    }

    default List<MoozuPayShiftDO> selectListByBusinessDate(LocalDate date) {
        return selectList(new LambdaQueryWrapperX<MoozuPayShiftDO>().eq(MoozuPayShiftDO::getBusinessDate, date)
                .orderByAsc(MoozuPayShiftDO::getOpenedAtUtc));
    }

    /** 交班：只有当班的班次能交一次 */
    @Update("UPDATE moozu_pay_shift SET status = 'CLOSED', closed_at_utc = #{now}, expected_cash = #{expected}, "
            + "counted_cash = #{counted}, cash_diff = #{diff}, diff_reason = #{reason}, summary_json = #{summary} "
            + "WHERE id = #{id} AND status = 'OPEN'")
    int close(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("expected") long expected,
              @Param("counted") long counted, @Param("diff") long diff, @Param("reason") String reason,
              @Param("summary") String summary);

    /** 交班后修正实点现金（审计另记） */
    @Update("UPDATE moozu_pay_shift SET counted_cash = #{counted}, cash_diff = #{diff}, diff_reason = #{reason} "
            + "WHERE id = #{id} AND status = 'CLOSED'")
    int adjustCash(@Param("id") Long id, @Param("counted") long counted, @Param("diff") long diff,
                   @Param("reason") String reason);

}
