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

/** 积分流水（品牌级，只追加） */
@Mapper
public interface BrandMemberPointsLedgerMapper extends BaseMapperX<BrandMemberPointsLedgerDO> {

    default BrandMemberPointsLedgerDO selectByIdempotencyKey(String key) {
        return selectOne(BrandMemberPointsLedgerDO::getIdempotencyKey, key);
    }

    default List<BrandMemberPointsLedgerDO> selectListByMember(Long memberId) {
        return selectList(new LambdaQueryWrapperX<BrandMemberPointsLedgerDO>()
                .eq(BrandMemberPointsLedgerDO::getMemberId, memberId).orderByDesc(BrandMemberPointsLedgerDO::getId)
                .last("LIMIT 500"));
    }


    /** 该会员最后一条流水的时间（调用方已持会员行锁），用于保证流水时间与入账顺序一致 */
    default java.time.LocalDateTime selectLatestCreatedAt(Long memberId) {
        BrandMemberPointsLedgerDO last = selectOne(new LambdaQueryWrapperX<BrandMemberPointsLedgerDO>()
                .eq(BrandMemberPointsLedgerDO::getMemberId, memberId)
                .orderByDesc(BrandMemberPointsLedgerDO::getCreatedAtUtc)
                .last("LIMIT 1"));
        return last == null ? null : last.getCreatedAtUtc();
    }

}
