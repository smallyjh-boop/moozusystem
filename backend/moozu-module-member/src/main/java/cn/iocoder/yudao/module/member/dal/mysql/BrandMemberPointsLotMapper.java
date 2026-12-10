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

/** 积分批次（品牌级） */
@Mapper
public interface BrandMemberPointsLotMapper extends BaseMapperX<BrandMemberPointsLotDO> {

    /** 可用批次：未到期且有剩余；先到期的先用，永久有效的最后用 */
    default List<BrandMemberPointsLotDO> selectAvailable(Long memberId, LocalDate today) {
        List<BrandMemberPointsLotDO> lots = selectList(new LambdaQueryWrapperX<BrandMemberPointsLotDO>()
                .eq(BrandMemberPointsLotDO::getMemberId, memberId).gt(BrandMemberPointsLotDO::getRemaining, 0L));
        return lots.stream().filter(l -> l.getExpiresOn() == null || l.getExpiresOn().isAfter(today))
                .sorted(java.util.Comparator.comparing(BrandMemberPointsLotDO::getExpiresOn,
                                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                        .thenComparing(BrandMemberPointsLotDO::getId))
                .toList();
    }

    /** 已到期仍有剩余的批次（过期任务） */
    default List<BrandMemberPointsLotDO> selectExpired(LocalDate today) {
        return selectList(new LambdaQueryWrapperX<BrandMemberPointsLotDO>()
                .gt(BrandMemberPointsLotDO::getRemaining, 0L).le(BrandMemberPointsLotDO::getExpiresOn, today)
                .orderByAsc(BrandMemberPointsLotDO::getId).last("LIMIT 500"));
    }

    @Update("UPDATE moozu_member_points_lot SET remaining = remaining - #{n} WHERE id = #{id} AND remaining >= #{n}")
    int take(@Param("id") Long id, @Param("n") long points);

}
