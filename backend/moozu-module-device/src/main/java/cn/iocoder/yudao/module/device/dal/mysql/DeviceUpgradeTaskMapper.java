package cn.iocoder.yudao.module.device.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceUpgradeTaskDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 设备升级任务（门店级）。tenant_id、store_id 条件由租户、门店拦截器自动追加 */
@Mapper
public interface DeviceUpgradeTaskMapper extends BaseMapperX<DeviceUpgradeTaskDO> {

    default List<DeviceUpgradeTaskDO> selectListByBatch(Long batchId) {
        return selectList(new LambdaQueryWrapperX<DeviceUpgradeTaskDO>().eq(DeviceUpgradeTaskDO::getBatchId, batchId)
                .orderByAsc(DeviceUpgradeTaskDO::getId));
    }

    default DeviceUpgradeTaskDO selectByBatchAndDevice(Long batchId, Long deviceId) {
        return selectOne(DeviceUpgradeTaskDO::getBatchId, batchId, DeviceUpgradeTaskDO::getDeviceId, deviceId);
    }

    /** 设备上报已到目标版本：完成该设备所有目标为此版本的进行中任务 */
    @Update("UPDATE moozu_device_upgrade_task SET status = 'SUCCESS', finished_at_utc = #{now} "
            + "WHERE device_id = #{deviceId} AND target_version = #{version} AND status = 'DISPATCHED'")
    int markSuccess(@Param("deviceId") Long deviceId, @Param("version") String version, @Param("now") LocalDateTime now);

    /** 新批次派发时，该设备之前未完成的任务作废 */
    @Update("UPDATE moozu_device_upgrade_task SET status = 'SUPERSEDED', finished_at_utc = #{now} "
            + "WHERE device_id = #{deviceId} AND status = 'DISPATCHED' AND batch_id <> #{batchId}")
    int supersede(@Param("deviceId") Long deviceId, @Param("batchId") Long batchId, @Param("now") LocalDateTime now);

}
