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

/** 点单（门店级） */
@Mapper
public interface SvcOrderMapper extends BaseMapperX<SvcOrderDO> {

    default SvcOrderDO selectByIdempotencyKey(String key) {
        return selectOne(SvcOrderDO::getIdempotencyKey, key);
    }

    default List<SvcOrderDO> selectListBySessionIds(Collection<Long> sessionIds) {
        return selectList(new LambdaQueryWrapperX<SvcOrderDO>().in(SvcOrderDO::getSessionId, sessionIds)
                .orderByAsc(SvcOrderDO::getPlacedAtUtc));
    }

    default List<SvcOrderDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<SvcOrderDO>().eq(SvcOrderDO::getBusinessDate, businessDate)
                .orderByDesc(SvcOrderDO::getPlacedAtUtc));
    }

}
