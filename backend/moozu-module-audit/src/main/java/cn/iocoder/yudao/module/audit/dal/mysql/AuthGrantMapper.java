package cn.iocoder.yudao.module.audit.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.AuthGrantDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 经理授权（门店级）。tenant_id、store_id 条件由租户、门店拦截器自动追加 */
@Mapper
public interface AuthGrantMapper extends BaseMapperX<AuthGrantDO> {

    default AuthGrantDO selectByDigest(String digest) {
        return selectOne(AuthGrantDO::getCodeDigest, digest);
    }

    default List<AuthGrantDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<AuthGrantDO>().eq(AuthGrantDO::getBusinessDate, businessDate)
                .orderByDesc(AuthGrantDO::getCreatedAtUtc).orderByDesc(AuthGrantDO::getId));
    }

    default List<AuthGrantDO> selectListByStatus(String grantType, String status) {
        return selectList(new LambdaQueryWrapperX<AuthGrantDO>().eq(AuthGrantDO::getGrantType, grantType)
                .eq(AuthGrantDO::getStatus, status).orderByDesc(AuthGrantDO::getCreatedAtUtc));
    }

    /**
     * 使用授权（只能成功一次）：条件更新 status = from 且未过期。并发时同一行的第二个更新在第一个事务提交后看到 USED → 0 行。
     */
    @Update("UPDATE moozu_audit_auth_grant SET status = 'USED', used_at_utc = #{now}, used_by_user_id = #{userId}, "
            + "used_op_type = #{opType}, used_amount = #{amount}, used_ref_type = #{refType}, used_ref_id = #{refId} "
            + "WHERE id = #{id} AND status = #{from} AND expires_at_utc > #{now}")
    int consume(@Param("id") Long id, @Param("from") String from, @Param("now") LocalDateTime now,
                @Param("userId") Long userId, @Param("opType") String opType, @Param("amount") long amount,
                @Param("refType") String refType, @Param("refId") Long refId);

    /** 审批远程申请（只处理待审批且未过期的） */
    @Update("UPDATE moozu_audit_auth_grant SET status = #{to}, issuer_user_id = #{issuer}, decided_at_utc = #{now}, "
            + "expires_at_utc = #{expires}, max_amount = #{maxAmount}, note = #{note} "
            + "WHERE id = #{id} AND status = 'PENDING' AND expires_at_utc > #{now}")
    int decide(@Param("id") Long id, @Param("to") String to, @Param("issuer") Long issuer, @Param("now") LocalDateTime now,
               @Param("expires") LocalDateTime expires, @Param("maxAmount") long maxAmount, @Param("note") String note);

    @Update("UPDATE moozu_audit_auth_grant SET status = 'REVOKED' WHERE id = #{id} AND status IN ('ACTIVE', 'PENDING', 'APPROVED')")
    int revoke(@Param("id") Long id);

    /** 把本店已过期还未使用的授权标为 EXPIRED（列表展示用；使用时以 expires_at_utc 为准） */
    @Update("UPDATE moozu_audit_auth_grant SET status = 'EXPIRED' "
            + "WHERE status IN ('ACTIVE', 'PENDING', 'APPROVED') AND expires_at_utc <= #{now}")
    int expireStale(@Param("now") LocalDateTime now);

}
