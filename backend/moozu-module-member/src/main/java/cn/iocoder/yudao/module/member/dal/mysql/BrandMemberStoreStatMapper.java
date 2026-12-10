package cn.iocoder.yudao.module.member.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberStoreStatDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface BrandMemberStoreStatMapper extends BaseMapperX<BrandMemberStoreStatDO> {

    default List<BrandMemberStoreStatDO> selectListByMember(Long memberId) {
        return selectList(BrandMemberStoreStatDO::getMemberId, memberId);
    }

    /** 分店累加；返回 0 表示该店还没有统计行（调用方插入）。调用方已持有会员行锁，同一会员不会并发 */
    @Update("UPDATE moozu_member_store_stat SET visit_count = visit_count + 1, total_spend = total_spend + #{amount}, "
            + "last_visit_date = CASE WHEN last_visit_date IS NULL OR last_visit_date < #{date} THEN #{date} ELSE last_visit_date END "
            + "WHERE member_id = #{memberId} AND visit_store_id = #{storeId}")
    int addVisit(@Param("memberId") Long memberId, @Param("storeId") Long storeId, @Param("amount") long amount,
                 @Param("date") LocalDate businessDate);

}
