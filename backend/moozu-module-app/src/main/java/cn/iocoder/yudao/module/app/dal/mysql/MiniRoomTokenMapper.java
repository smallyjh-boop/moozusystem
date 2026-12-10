package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniRoomTokenDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 顾客会话令牌（门店级，租户 + 门店拦截器自动带条件） */
@Mapper
public interface MiniRoomTokenMapper extends BaseMapperX<MiniRoomTokenDO> {

    default MiniRoomTokenDO selectByTokenHash(String tokenHash) {
        return selectOne(MiniRoomTokenDO::getTokenHash, tokenHash);
    }

    /** 某会话上有效、带 openid 的令牌（订阅消息收件人） */
    default List<MiniRoomTokenDO> selectListBySession(Long sessionId) {
        return selectList(MiniRoomTokenDO::getSessionId, sessionId);
    }

    @Update("UPDATE moozu_app_room_token SET last_seen_at_utc = #{now} WHERE id = #{id}")
    int touch(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_app_room_token SET revoked = 1 WHERE id = #{id}")
    int revoke(@Param("id") Long id);

    /**
     * 顾客把自己（登录会员）绑到本单后：本令牌补记会员（只补空的，不覆盖已有会员），之后点歌控制等按"本单绑定的会员"判断无需重新扫码
     */
    @Update("UPDATE moozu_app_room_token SET member_id = #{memberId}, member_token_id = #{memberTokenId}, "
            + "open_id = COALESCE(open_id, #{openId}) WHERE id = #{id} AND member_id IS NULL AND revoked = 0")
    int attachMember(@Param("id") Long id, @Param("memberTokenId") Long memberTokenId, @Param("memberId") Long memberId,
                     @Param("openId") String openId);

    /** 换码：本包房所有未吊销的顾客令牌立即失效（顾客须扫新码） */
    @Update("UPDATE moozu_app_room_token SET revoked = 1 WHERE room_id = #{roomId} AND revoked = 0")
    int revokeByRoom(@Param("roomId") Long roomId);

}
