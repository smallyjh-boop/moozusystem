package cn.iocoder.yudao.module.member.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.member.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 积分账户（品牌级） */
@Mapper
public interface BrandMemberPointsAccountMapper extends BaseMapperX<BrandMemberPointsAccountDO> {

    default BrandMemberPointsAccountDO selectByMember(Long memberId) {
        return selectOne(BrandMemberPointsAccountDO::getMemberId, memberId);
    }

    /** 加锁读：同一会员的积分变动串行化 */
    default BrandMemberPointsAccountDO selectByMemberForUpdate(Long memberId) {
        return selectOneForUpdate(BrandMemberPointsAccountDO::getMemberId, memberId);
    }

    @Update("UPDATE moozu_member_points_account SET balance = balance + #{n}, total_earned = total_earned + #{n} WHERE id = #{id}")
    int earn(@Param("id") Long id, @Param("n") long points);

    /** 条件原子扣减：余额不足返回 0 */
    @Update("UPDATE moozu_member_points_account SET balance = balance - #{n}, total_used = total_used + #{n} "
            + "WHERE id = #{id} AND balance >= #{n}")
    int use(@Param("id") Long id, @Param("n") long points);

    /** 归还（抵现撤销）：累计使用相应减少 */
    @Update("UPDATE moozu_member_points_account SET balance = balance + #{n}, total_used = total_used - #{n} WHERE id = #{id}")
    int giveBack(@Param("id") Long id, @Param("n") long points);

    @Update("UPDATE moozu_member_points_account SET balance = balance - #{n}, total_expired = total_expired + #{n} "
            + "WHERE id = #{id} AND balance >= #{n}")
    int expire(@Param("id") Long id, @Param("n") long points);

}
