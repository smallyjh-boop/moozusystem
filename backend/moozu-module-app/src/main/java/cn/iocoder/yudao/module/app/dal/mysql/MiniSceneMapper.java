package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniSceneDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 小程序码短码（门店级） */
@Mapper
public interface MiniSceneMapper extends BaseMapperX<MiniSceneDO> {

    default MiniSceneDO selectByCodeHash(String codeHash) {
        return selectOne(MiniSceneDO::getCodeHash, codeHash);
    }

    default List<MiniSceneDO> selectListByType(String sceneType, Long roomId) {
        return selectList(new LambdaQueryWrapperX<MiniSceneDO>()
                .eq(MiniSceneDO::getSceneType, sceneType)
                .eqIfPresent(MiniSceneDO::getRoomId, roomId)
                .orderByDesc(MiniSceneDO::getId)
                .last("LIMIT 500"));
    }

    /** 本包房可重新打印的包房码（未吊销、存了密文、在 after 之后才过期），最新的在前 */
    default List<MiniSceneDO> selectPrintable(Collection<Long> roomIds, LocalDateTime after) {
        return selectList(new LambdaQueryWrapperX<MiniSceneDO>()
                .eq(MiniSceneDO::getSceneType, MiniSceneDO.TYPE_ROOM)
                .in(MiniSceneDO::getRoomId, roomIds)
                .eq(MiniSceneDO::getRevoked, 0)
                .isNotNull(MiniSceneDO::getCodeCipher)
                .gt(MiniSceneDO::getExpiresAtUtc, after)
                .orderByDesc(MiniSceneDO::getId));
    }

    @Update("UPDATE moozu_app_scene SET use_count = use_count + 1, last_used_at_utc = #{now} WHERE id = #{id}")
    int markUsed(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_app_scene SET revoked = 1, revoked_at_utc = #{now} WHERE id = #{id} AND revoked = 0")
    int revoke(@Param("id") Long id, @Param("now") LocalDateTime now);

    /** 换码：本包房所有未吊销的包房码 */
    @Update("UPDATE moozu_app_scene SET revoked = 1, revoked_at_utc = #{now} WHERE room_id = #{roomId} AND scene_type = 'ROOM' AND revoked = 0")
    int revokeRoomScenes(@Param("roomId") Long roomId, @Param("now") LocalDateTime now);

}
