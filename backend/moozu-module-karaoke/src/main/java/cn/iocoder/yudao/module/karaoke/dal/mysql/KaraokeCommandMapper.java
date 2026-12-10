package cn.iocoder.yudao.module.karaoke.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeCommandDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface KaraokeCommandMapper extends BaseMapperX<KaraokeCommandDO> {

    default KaraokeCommandDO selectByIdempotencyKey(String key) {
        return selectOne(KaraokeCommandDO::getIdempotencyKey, key);
    }

    /** 会话中 seq 大于 afterSeq 的指令（按 seq 升序，一次最多 200 条） */
    default List<KaraokeCommandDO> selectListAfterSeq(Long sessionId, long afterSeq) {
        return selectList(new LambdaQueryWrapperX<KaraokeCommandDO>()
                .eq(KaraokeCommandDO::getSessionId, sessionId)
                .gt(KaraokeCommandDO::getSeq, afterSeq)
                .orderByAsc(KaraokeCommandDO::getSeq)
                .last("LIMIT 200"));
    }

    default long countPending(Long sessionId) {
        return selectCount(new LambdaQueryWrapperX<KaraokeCommandDO>()
                .eq(KaraokeCommandDO::getSessionId, sessionId)
                .eq(KaraokeCommandDO::getStatus, KaraokeCommandDO.PENDING));
    }

    /** 播放盒回报已执行到 seq：之前的待确认指令全部确认 */
    @Update("UPDATE moozu_karaoke_command SET status = 'ACKED', acked_at_utc = #{now} "
            + "WHERE session_id = #{sessionId} AND seq <= #{seq} AND status = 'PENDING'")
    int ackUpTo(@Param("sessionId") Long sessionId, @Param("seq") long seq, @Param("now") LocalDateTime now);

    /** 记录下发（含重发）次数 */
    @Update("UPDATE moozu_karaoke_command SET send_count = send_count + 1, last_sent_at_utc = #{now} "
            + "WHERE session_id = #{sessionId} AND seq > #{afterSeq} AND seq <= #{toSeq} AND status = 'PENDING'")
    int markSent(@Param("sessionId") Long sessionId, @Param("afterSeq") long afterSeq, @Param("toSeq") long toSeq,
                 @Param("now") LocalDateTime now);

}
