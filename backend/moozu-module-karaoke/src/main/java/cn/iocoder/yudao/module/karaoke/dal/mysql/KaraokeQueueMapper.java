package cn.iocoder.yudao.module.karaoke.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeQueueDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface KaraokeQueueMapper extends BaseMapperX<KaraokeQueueDO> {

    default KaraokeQueueDO selectBySession(Long sessionId) {
        return selectOne(KaraokeQueueDO::getSessionId, sessionId);
    }

    /** 加锁读：同一会话的队列写操作（点歌、播放盒回报）在事务内串行化 */
    @Select("SELECT * FROM moozu_karaoke_queue WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    KaraokeQueueDO selectByIdForUpdate(@Param("id") Long id);

}
