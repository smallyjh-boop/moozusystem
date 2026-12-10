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

/** 会员导入批次（品牌级） */
@Mapper
public interface BrandMemberImportBatchMapper extends BaseMapperX<BrandMemberImportBatchDO> {

    default List<BrandMemberImportBatchDO> selectRecent() {
        return selectList(new LambdaQueryWrapperX<BrandMemberImportBatchDO>()
                .orderByDesc(BrandMemberImportBatchDO::getId).last("LIMIT 500"));
    }

    @Update("UPDATE moozu_member_import_batch SET status = #{to} WHERE id = #{id} AND status = #{from}")
    int updateStatusIf(@Param("id") Long id, @Param("from") String from, @Param("to") String to);


}
