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

/** 存取酒台账（门店级，只追加） */
@Mapper
public interface WineLogMapper extends BaseMapperX<WineLogDO> {

    default WineLogDO selectByIdempotencyKey(String key) {
        return selectOne(WineLogDO::getIdempotencyKey, key);
    }

    default List<WineLogDO> selectListByWineId(Long wineId) {
        return selectList(new LambdaQueryWrapperX<WineLogDO>().eq(WineLogDO::getWineId, wineId)
                .orderByAsc(WineLogDO::getOccurredAtUtc).orderByAsc(WineLogDO::getId));
    }

    default List<WineLogDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<WineLogDO>().eq(WineLogDO::getBusinessDate, businessDate)
                .orderByAsc(WineLogDO::getOccurredAtUtc));
    }

}
