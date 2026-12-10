package cn.iocoder.yudao.module.roomsvc.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 顾客呼叫（门店级） */
@Mapper
public interface SvcCallMapper extends BaseMapperX<SvcCallDO> {

    default SvcCallDO selectActive(Long sessionId, String callType) {
        return selectOne(new LambdaQueryWrapperX<SvcCallDO>().eq(SvcCallDO::getSessionId, sessionId)
                .eq(SvcCallDO::getCallType, callType).in(SvcCallDO::getStatus, SvcCallDO.PENDING, SvcCallDO.ACCEPTED));
    }

    default List<SvcCallDO> selectActiveList() {
        return selectList(new LambdaQueryWrapperX<SvcCallDO>().in(SvcCallDO::getStatus, SvcCallDO.PENDING, SvcCallDO.ACCEPTED)
                .orderByAsc(SvcCallDO::getCreatedAtUtc));
    }

    default List<SvcCallDO> selectListBySessionIds(Collection<Long> sessionIds) {
        return selectList(new LambdaQueryWrapperX<SvcCallDO>().in(SvcCallDO::getSessionId, sessionIds)
                .orderByDesc(SvcCallDO::getCreatedAtUtc));
    }

    default List<SvcCallDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<SvcCallDO>().eq(SvcCallDO::getBusinessDate, businessDate)
                .orderByDesc(SvcCallDO::getCreatedAtUtc));
    }

    /** 超时未接单：只打标记（惰性，查询时收敛） */
    @Update("UPDATE moozu_svc_call SET timed_out = true WHERE status = 'PENDING' AND timed_out = false "
            + "AND created_at_utc <= #{deadline} AND deleted = 0")
    int markTimedOut(@Param("deadline") LocalDateTime deadline);

    @Update("UPDATE moozu_svc_call SET status = 'ACCEPTED', accepted_at_utc = #{now}, accepted_by = #{userId} "
            + "WHERE id = #{id} AND status = 'PENDING' AND deleted = 0")
    int accept(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("userId") Long userId);

    @Update("UPDATE moozu_svc_call SET status = 'DONE', done_at_utc = #{now}, done_by = #{userId} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'ACCEPTED') AND deleted = 0")
    int done(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("userId") Long userId);

    @Update("UPDATE moozu_svc_call SET status = 'CANCELLED', done_at_utc = #{now} "
            + "WHERE id = #{id} AND status = 'PENDING' AND deleted = 0")
    int cancel(@Param("id") Long id, @Param("now") LocalDateTime now);

}
