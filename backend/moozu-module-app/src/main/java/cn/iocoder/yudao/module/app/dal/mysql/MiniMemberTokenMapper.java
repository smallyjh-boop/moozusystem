package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniMemberTokenDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/** 顾客登录令牌（品牌级，租户拦截器自动带 tenant_id） */
@Mapper
public interface MiniMemberTokenMapper extends BaseMapperX<MiniMemberTokenDO> {

    default MiniMemberTokenDO selectByTokenHash(String tokenHash) {
        return selectOne(MiniMemberTokenDO::getTokenHash, tokenHash);
    }

    @Update("UPDATE moozu_app_member_token SET account_id = #{accountId}, member_id = #{memberId} WHERE id = #{id}")
    int updateIdentity(@Param("id") Long id, @Param("accountId") Long accountId, @Param("memberId") Long memberId);

    @Update("UPDATE moozu_app_member_token SET last_seen_at_utc = #{now} WHERE id = #{id}")
    int touch(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_app_member_token SET revoked = 1 WHERE id = #{id}")
    int revoke(@Param("id") Long id);

}
