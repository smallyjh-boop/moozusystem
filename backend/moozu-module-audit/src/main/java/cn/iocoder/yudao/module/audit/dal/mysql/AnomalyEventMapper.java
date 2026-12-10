package cn.iocoder.yudao.module.audit.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 账实核对异常事件（门店级） */
@Mapper
public interface AnomalyEventMapper extends BaseMapperX<AnomalyEventDO> {

    default AnomalyEventDO selectByDedupKey(String dedupKey) {
        return selectOne(AnomalyEventDO::getDedupKey, dedupKey);
    }

    default List<AnomalyEventDO> selectListByBusinessDate(LocalDate businessDate, String anomalyType, String status) {
        return selectList(new LambdaQueryWrapperX<AnomalyEventDO>().eq(AnomalyEventDO::getBusinessDate, businessDate)
                .eqIfPresent(AnomalyEventDO::getAnomalyType, anomalyType)
                .eqIfPresent(AnomalyEventDO::getStatus, status)
                .orderByAsc(AnomalyEventDO::getDetectedAtUtc).orderByAsc(AnomalyEventDO::getId));
    }

    /** 重跑：更新证据与等级（不改处理状态） */
    @Update("UPDATE moozu_audit_anomaly SET level = #{level}, title = #{title}, evidence = #{evidence}, amount = #{amount}, "
            + "minutes = #{minutes}, last_detected_at_utc = #{now} WHERE id = #{id}")
    int refresh(@Param("id") Long id, @Param("level") String level, @Param("title") String title,
                @Param("evidence") String evidence, @Param("amount") long amount, @Param("minutes") long minutes,
                @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_audit_anomaly SET status = #{status}, handler_user_id = #{handler}, handled_at_utc = #{now}, "
            + "handle_note = #{note} WHERE id = #{id}")
    int handle(@Param("id") Long id, @Param("status") String status, @Param("handler") Long handler,
               @Param("now") LocalDateTime now, @Param("note") String note);

}
