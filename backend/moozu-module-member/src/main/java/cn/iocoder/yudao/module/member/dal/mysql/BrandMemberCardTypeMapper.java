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

/** 次卡卡种（品牌级） */
@Mapper
public interface BrandMemberCardTypeMapper extends BaseMapperX<BrandMemberCardTypeDO> {

    default BrandMemberCardTypeDO selectByCode(String code) {
        return selectOne(BrandMemberCardTypeDO::getCode, code);
    }

    default List<BrandMemberCardTypeDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<BrandMemberCardTypeDO>().orderByAsc(BrandMemberCardTypeDO::getCode));
    }

}
