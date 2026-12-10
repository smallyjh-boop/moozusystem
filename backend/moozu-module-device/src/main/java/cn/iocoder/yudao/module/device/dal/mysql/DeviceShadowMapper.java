package cn.iocoder.yudao.module.device.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceShadowDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 设备影子。tenant_id、store_id 条件由租户、门店拦截器自动追加 */
@Mapper
public interface DeviceShadowMapper extends BaseMapperX<DeviceShadowDO> {

    default DeviceShadowDO selectByDeviceId(Long deviceId) {
        return selectOne(DeviceShadowDO::getDeviceId, deviceId);
    }

    /** 加行锁读（期望 / 上报的读-改-写都在锁内，避免并发丢更新） */
    default DeviceShadowDO selectByDeviceIdForUpdate(Long deviceId) {
        return selectOneForUpdate(DeviceShadowDO::getDeviceId, deviceId);
    }

    default List<DeviceShadowDO> selectListByDeviceIds(Collection<Long> deviceIds) {
        return deviceIds.isEmpty() ? List.of() : selectList(DeviceShadowDO::getDeviceId, deviceIds);
    }

    default List<DeviceShadowDO> selectListOutOfSync() {
        return selectList(DeviceShadowDO::getInSync, false);
    }

    /** 记录一次下发（对账重发）：同一版本 send_count + 1，新版本归 1 */
    @Update("UPDATE moozu_device_shadow SET last_sent_at_utc = #{now}, "
            + "send_count = CASE WHEN last_sent_version = #{version} THEN send_count + 1 ELSE 1 END, "
            + "last_sent_version = #{version} WHERE id = #{id}")
    int markSent(@Param("id") Long id, @Param("version") long version, @Param("now") LocalDateTime now);

}
