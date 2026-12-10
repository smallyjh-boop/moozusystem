package cn.iocoder.yudao.module.member.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberTagDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Delete;

import java.util.Collection;
import java.util.List;

@Mapper
public interface BrandMemberTagMapper extends BaseMapperX<BrandMemberTagDO> {

    default List<BrandMemberTagDO> selectListByMember(Long memberId) {
        return selectList(new LambdaQueryWrapperX<BrandMemberTagDO>()
                .eq(BrandMemberTagDO::getMemberId, memberId).orderByAsc(BrandMemberTagDO::getTag));
    }

    default List<BrandMemberTagDO> selectListByMembers(Collection<Long> memberIds) {
        return selectList(BrandMemberTagDO::getMemberId, memberIds);
    }

    default List<BrandMemberTagDO> selectListByTag(String tag) {
        return selectList(BrandMemberTagDO::getTag, tag);
    }

    /** 去标签：物理删除（唯一键不含 deleted，逻辑删除后不能再打同一标签） */
    @Delete("DELETE FROM moozu_member_tag WHERE member_id = #{memberId} AND tag = #{tag}")
    int deleteTag(@Param("memberId") Long memberId, @Param("tag") String tag);

}
