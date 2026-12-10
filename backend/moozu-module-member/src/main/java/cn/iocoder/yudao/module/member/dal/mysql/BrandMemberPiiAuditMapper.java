package cn.iocoder.yudao.module.member.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberPiiAuditDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface BrandMemberPiiAuditMapper extends BaseMapperX<BrandMemberPiiAuditDO> {

    default List<BrandMemberPiiAuditDO> selectListByMember(Long memberId) {
        return selectList(new LambdaQueryWrapperX<BrandMemberPiiAuditDO>()
                .eqIfPresent(BrandMemberPiiAuditDO::getMemberId, memberId)
                .orderByDesc(BrandMemberPiiAuditDO::getId)
                .last("LIMIT 200"));
    }

}
