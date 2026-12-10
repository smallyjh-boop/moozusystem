package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvAccountDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface SvAccountMapper extends BaseMapperX<SvAccountDO> {

    default SvAccountDO selectByMember(Long memberId, String currency) {
        return selectOne(new LambdaQueryWrapperX<SvAccountDO>()
                .eq(SvAccountDO::getMemberId, memberId).eq(SvAccountDO::getCurrency, currency));
    }

    /** 加锁读：在事务内读到最新余额并持有行锁，计算本金/赠送金拆分后再扣减 */
    @Select("SELECT * FROM moozu_sv_account WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    SvAccountDO selectByIdForUpdate(@Param("id") Long id);

    /** 条件原子扣减：余额不足时返回 0，绝不扣成负数 */
    @Update("UPDATE moozu_sv_account SET principal_balance = principal_balance - #{principal}, "
            + "bonus_balance = bonus_balance - #{bonus} "
            + "WHERE id = #{id} AND status = 0 AND principal_balance >= #{principal} AND bonus_balance >= #{bonus}")
    int deduct(@Param("id") Long id, @Param("principal") long principal, @Param("bonus") long bonus);

    @Update("UPDATE moozu_sv_account SET principal_balance = principal_balance + #{principal}, "
            + "bonus_balance = bonus_balance + #{bonus} WHERE id = #{id} AND status = 0")
    int add(@Param("id") Long id, @Param("principal") long principal, @Param("bonus") long bonus);

}
