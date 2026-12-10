package cn.iocoder.yudao.module.karaoke.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokePlayRecordDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface KaraokePlayRecordMapper extends BaseMapperX<KaraokePlayRecordDO> {

    default KaraokePlayRecordDO selectByEntryId(String entryId) {
        return selectOne(KaraokePlayRecordDO::getEntryId, entryId);
    }

    /** 按营业日查（走 business_date 索引），可按会话过滤；一次最多 1000 条（TODO 分页） */
    default List<KaraokePlayRecordDO> selectListByDate(LocalDate businessDate, Long sessionId) {
        return selectList(new LambdaQueryWrapperX<KaraokePlayRecordDO>()
                .eq(KaraokePlayRecordDO::getBusinessDate, businessDate)
                .eqIfPresent(KaraokePlayRecordDO::getSessionId, sessionId)
                .orderByAsc(KaraokePlayRecordDO::getRequestedAtUtc)
                .last("LIMIT 1000"));
    }

    /** 打分只记第一次（播放盒重发回报时幂等） */
    @Update("UPDATE moozu_karaoke_play_record SET score = #{score}, scored_at_utc = #{now} "
            + "WHERE entry_id = #{entryId} AND score IS NULL")
    int updateScoreIfAbsent(@Param("entryId") String entryId, @Param("score") int score, @Param("now") LocalDateTime now);

}
