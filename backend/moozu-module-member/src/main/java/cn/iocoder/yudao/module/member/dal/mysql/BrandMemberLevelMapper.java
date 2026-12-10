package cn.iocoder.yudao.module.member.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberLevelDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface BrandMemberLevelMapper extends BaseMapperX<BrandMemberLevelDO> {

    default BrandMemberLevelDO selectByCode(String levelCode) {
        return selectOne(BrandMemberLevelDO::getLevelCode, levelCode);
    }

    /** 全部等级，按等级从低到高 */
    default List<BrandMemberLevelDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<BrandMemberLevelDO>()
                .orderByAsc(BrandMemberLevelDO::getLevelRank).orderByAsc(BrandMemberLevelDO::getLevelCode));
    }

}
