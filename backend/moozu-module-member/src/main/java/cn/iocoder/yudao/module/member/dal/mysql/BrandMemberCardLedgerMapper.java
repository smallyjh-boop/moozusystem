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

/** 卡次数流水（品牌级，只追加） */
@Mapper
public interface BrandMemberCardLedgerMapper extends BaseMapperX<BrandMemberCardLedgerDO> {

    default BrandMemberCardLedgerDO selectByIdempotencyKey(String key) {
        return selectOne(BrandMemberCardLedgerDO::getIdempotencyKey, key);
    }

    default List<BrandMemberCardLedgerDO> selectListByCard(Long cardId) {
        return selectList(new LambdaQueryWrapperX<BrandMemberCardLedgerDO>()
                .eq(BrandMemberCardLedgerDO::getCardId, cardId).orderByAsc(BrandMemberCardLedgerDO::getId));
    }

}
