package cn.iocoder.yudao.module.device.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 门店设备。tenant_id、store_id 条件由租户、门店拦截器自动追加 */
@Mapper
public interface DeviceMapper extends BaseMapperX<DeviceDO> {

    default DeviceDO selectByCode(String deviceCode) {
        return selectOne(DeviceDO::getDeviceCode, deviceCode);
    }

    default List<DeviceDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<DeviceDO>().orderByAsc(DeviceDO::getDeviceType)
                .orderByAsc(DeviceDO::getDeviceCode));
    }

    /** 绑定到某包房、未吊销的某类设备 */
    default List<DeviceDO> selectActiveByRoom(Long roomId, String deviceType) {
        return selectList(new LambdaQueryWrapperX<DeviceDO>().eq(DeviceDO::getRoomId, roomId)
                .eq(DeviceDO::getDeviceType, deviceType).eq(DeviceDO::getStatus, DeviceDO.STATUS_ACTIVE));
    }

    default List<DeviceDO> selectActiveByType(String deviceType) {
        return selectList(new LambdaQueryWrapperX<DeviceDO>().eq(DeviceDO::getDeviceType, deviceType)
                .eq(DeviceDO::getStatus, DeviceDO.STATUS_ACTIVE));
    }

    default List<DeviceDO> selectChildren(Long parentDeviceId) {
        return selectList(DeviceDO::getParentDeviceId, parentDeviceId);
    }

    /** 心跳：距上次记录超过 threshold 才写库（降低写放大） */
    @Update("UPDATE moozu_device SET last_seen_at_utc = #{now}, last_seen_via = #{via} "
            + "WHERE id = #{id} AND status = 'ACTIVE' AND (last_seen_at_utc IS NULL OR last_seen_at_utc < #{threshold} "
            + "OR last_seen_via IS NULL OR last_seen_via <> #{via})")
    int touch(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("threshold") LocalDateTime threshold,
              @Param("via") String via);

    /** 吊销（不可恢复）：同时标记证书吊销 */
    @Update("UPDATE moozu_device SET status = 'REVOKED', cert_revoked = true, revoked_at_utc = #{now}, "
            + "revoke_reason = #{reason} WHERE id = #{id} AND status = 'ACTIVE'")
    int revoke(@Param("id") Long id, @Param("reason") String reason, @Param("now") LocalDateTime now);

    /** 轮换密钥：版本 +1，旧密钥立即失效 */
    @Update("UPDATE moozu_device SET secret_version = secret_version + 1 WHERE id = #{id} AND status = 'ACTIVE'")
    int rotateKey(@Param("id") Long id);

    /** 网关店内访问地址变化才写（轮询频繁，避免写放大）；null 表示清空 */
    @Update("UPDATE moozu_device SET guest_base_url = #{url,jdbcType=VARCHAR} WHERE id = #{id} AND status = 'ACTIVE' "
            + "AND guest_base_url IS DISTINCT FROM #{url,jdbcType=VARCHAR}")
    int updateGuestBaseUrl(@Param("id") Long id, @Param("url") String url);

    @Update("UPDATE moozu_device SET egress_ip = #{ip} WHERE id = #{id} AND egress_ip IS DISTINCT FROM #{ip}")
    int updateEgressIp(@Param("id") Long id, @Param("ip") String ip);

    @Update("UPDATE moozu_device SET firmware_version = #{version} WHERE id = #{id} "
            + "AND (firmware_version IS NULL OR firmware_version <> #{version})")
    int updateFirmware(@Param("id") Long id, @Param("version") String version);

}
