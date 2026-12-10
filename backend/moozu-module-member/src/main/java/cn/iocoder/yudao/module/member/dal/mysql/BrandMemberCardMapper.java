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

/** 会员持有的卡（品牌级） */
@Mapper
public interface BrandMemberCardMapper extends BaseMapperX<BrandMemberCardDO> {

    default BrandMemberCardDO selectByIdempotencyKey(String key) {
        return selectOne(BrandMemberCardDO::getIdempotencyKey, key);
    }

    default List<BrandMemberCardDO> selectListByMember(Long memberId) {
        return selectList(new LambdaQueryWrapperX<BrandMemberCardDO>()
                .eq(BrandMemberCardDO::getMemberId, memberId).orderByDesc(BrandMemberCardDO::getId));
    }

    /** 到期仍为 ACTIVE 的卡（过期任务分批处理） */
    default List<BrandMemberCardDO> selectExpired(LocalDateTime nowUtc) {
        return selectList(new LambdaQueryWrapperX<BrandMemberCardDO>()
                .eq(BrandMemberCardDO::getStatus, BrandMemberCardDO.ACTIVE)
                .le(BrandMemberCardDO::getExpiresAtUtc, nowUtc)
                .orderByAsc(BrandMemberCardDO::getId).last("LIMIT 500"));
    }

    /** 状态条件更新（ACTIVE → REFUNDED / EXPIRED / USED_UP 等），返回 0 表示状态已变 */
    @Update("UPDATE moozu_member_card SET status = #{to}, closed_at_utc = #{now}, refund_amount = refund_amount + #{refund} "
            + "WHERE id = #{id} AND status = #{from}")
    int updateStatusIf(@Param("id") Long id, @Param("from") String from, @Param("to") String to,
                       @Param("now") LocalDateTime nowUtc, @Param("refund") long refundAmount);

}
