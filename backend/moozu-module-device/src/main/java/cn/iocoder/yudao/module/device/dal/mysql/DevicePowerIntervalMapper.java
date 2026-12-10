package cn.iocoder.yudao.module.device.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.device.dal.dataobject.DevicePowerIntervalDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 包房通电区间。tenant_id、store_id 条件由租户、门店拦截器自动追加 */
@Mapper
public interface DevicePowerIntervalMapper extends BaseMapperX<DevicePowerIntervalDO> {

    default DevicePowerIntervalDO selectOpenByDevice(Long deviceId) {
        return selectOne(new LambdaQueryWrapperX<DevicePowerIntervalDO>()
                .eq(DevicePowerIntervalDO::getDeviceId, deviceId).isNull(DevicePowerIntervalDO::getOffAtUtc));
    }

    /** 关区间（只关未关的；断电时间早于通电时间时按通电时间算，时长为 0） */
    @Update("UPDATE moozu_device_power_interval SET off_at_utc = #{off}, duration_seconds = #{seconds} "
            + "WHERE id = #{id} AND off_at_utc IS NULL")
    int close(@Param("id") Long id, @Param("off") LocalDateTime off, @Param("seconds") long seconds);

    default List<DevicePowerIntervalDO> selectListByDate(LocalDate businessDate, Long roomId) {
        return selectList(new LambdaQueryWrapperX<DevicePowerIntervalDO>()
                .eq(DevicePowerIntervalDO::getBusinessDate, businessDate)
                .eqIfPresent(DevicePowerIntervalDO::getRoomId, roomId)
                .orderByAsc(DevicePowerIntervalDO::getOnAtUtc));
    }

    /** 与 [from, to) 有交集的区间（未结束的区间视为持续到现在） */
    default List<DevicePowerIntervalDO> selectListOverlapping(Collection<Long> roomIds, LocalDateTime from,
                                                              LocalDateTime to) {
        if (roomIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapperX<DevicePowerIntervalDO>()
                .in(DevicePowerIntervalDO::getRoomId, roomIds)
                .lt(DevicePowerIntervalDO::getOnAtUtc, to)
                .and(w -> w.isNull(DevicePowerIntervalDO::getOffAtUtc).or().gt(DevicePowerIntervalDO::getOffAtUtc, from))
                .orderByAsc(DevicePowerIntervalDO::getOnAtUtc));
    }

}
