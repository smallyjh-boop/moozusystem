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

/** 卡的次数池（品牌级）：剩余次数只经条件原子更新 */
@Mapper
public interface BrandMemberCardBalanceMapper extends BaseMapperX<BrandMemberCardBalanceDO> {

    default List<BrandMemberCardBalanceDO> selectListByCard(Long cardId) {
        return selectList(new LambdaQueryWrapperX<BrandMemberCardBalanceDO>()
                .eq(BrandMemberCardBalanceDO::getCardId, cardId).orderByAsc(BrandMemberCardBalanceDO::getEntryNo));
    }

    default List<BrandMemberCardBalanceDO> selectListByCards(java.util.Collection<Long> cardIds) {
        return selectList(new LambdaQueryWrapperX<BrandMemberCardBalanceDO>()
                .in(BrandMemberCardBalanceDO::getCardId, cardIds).orderByAsc(BrandMemberCardBalanceDO::getEntryNo));
    }

    /** 条件原子扣减：剩余不足时返回 0，绝不扣成负数 */
    @Update("UPDATE moozu_member_card_balance SET remaining_times = remaining_times - #{n} "
            + "WHERE id = #{id} AND remaining_times >= #{n}")
    int deduct(@Param("id") Long id, @Param("n") int times);

    /** 条件原子归还：不超过总次数 */
    @Update("UPDATE moozu_member_card_balance SET remaining_times = remaining_times + #{n} "
            + "WHERE id = #{id} AND remaining_times + #{n} <= total_times")
    int restore(@Param("id") Long id, @Param("n") int times);

    /** 清零（退卡 / 过期）：按读到的剩余次数条件更新，期间被核销则返回 0 */
    @Update("UPDATE moozu_member_card_balance SET remaining_times = 0 WHERE id = #{id} AND remaining_times = #{expected}")
    int clear(@Param("id") Long id, @Param("expected") int expected);

}
