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

/** 会员导入行（品牌级） */
@Mapper
public interface BrandMemberImportRowMapper extends BaseMapperX<BrandMemberImportRowDO> {

    default List<BrandMemberImportRowDO> selectListByStatus(Long batchId, String status) {
        return selectList(new LambdaQueryWrapperX<BrandMemberImportRowDO>()
                .eq(BrandMemberImportRowDO::getBatchId, batchId).eq(BrandMemberImportRowDO::getStatus, status)
                .orderByAsc(BrandMemberImportRowDO::getRowNo).last("LIMIT 500"));
    }

    default List<BrandMemberImportRowDO> selectListByBatch(Long batchId, java.util.Collection<String> statuses) {
        return selectList(new LambdaQueryWrapperX<BrandMemberImportRowDO>()
                .eq(BrandMemberImportRowDO::getBatchId, batchId).inIfPresent(BrandMemberImportRowDO::getStatus, statuses)
                .orderByAsc(BrandMemberImportRowDO::getRowNo).last("LIMIT 500"));
    }

    default Long countByStatus(Long batchId, String status) {
        return selectCount(new LambdaQueryWrapperX<BrandMemberImportRowDO>()
                .eq(BrandMemberImportRowDO::getBatchId, batchId).eq(BrandMemberImportRowDO::getStatus, status));
    }

    /** 认领一行（行锁 + 状态条件）：并发续传时同一行只会被一个请求导入 */
    @Update("UPDATE moozu_member_import_row SET status = 'IMPORTING' WHERE id = #{id} AND status = 'VALID'")
    int claim(@Param("id") Long id);

    /** 认领后的结果：IMPORTED 已导入 / EXISTING 导入时已是本品牌会员（未改动）；同时清除该行手机号密文 */
    @Update("UPDATE moozu_member_import_row SET status = #{status}, member_id = #{memberId}, imported_at_utc = #{now}, "
            + "mobile_cipher = NULL, message = #{message} WHERE id = #{id} AND status = 'IMPORTING'")
    int markDone(@Param("id") Long id, @Param("status") String status, @Param("memberId") Long memberId,
                 @Param("now") LocalDateTime nowUtc, @Param("message") String message);

    @Update("UPDATE moozu_member_import_row SET status = 'FAILED', message = #{message} WHERE id = #{id} AND status = 'VALID'")
    int markFailed(@Param("id") Long id, @Param("message") String message);

    @Update("UPDATE moozu_member_import_row SET status = 'VALID' WHERE batch_id = #{batchId} AND status = 'FAILED'")
    int resetFailed(@Param("batchId") Long batchId);

    /** 批次完成 / 作废后清除手机号密文（只保留盲索引与脱敏值作审计） */
    @Update("UPDATE moozu_member_import_row SET mobile_cipher = NULL WHERE batch_id = #{batchId}")
    int purgeCipher(@Param("batchId") Long batchId);

}
