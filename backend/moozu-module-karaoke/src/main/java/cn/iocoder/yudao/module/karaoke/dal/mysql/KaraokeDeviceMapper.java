package cn.iocoder.yudao.module.karaoke.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeDeviceDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface KaraokeDeviceMapper extends BaseMapperX<KaraokeDeviceDO> {

    default KaraokeDeviceDO selectByCode(String deviceCode) {
        return selectOne(KaraokeDeviceDO::getDeviceCode, deviceCode);
    }

    /** 节流更新最近在线时间（上次更新早于 before 才写，避免每次拉指令都写库） */
    @Update("UPDATE moozu_karaoke_device SET last_seen_at_utc = #{now} "
            + "WHERE id = #{id} AND (last_seen_at_utc IS NULL OR last_seen_at_utc < #{before})")
    int touch(@Param("id") Long id, @Param("now") LocalDateTime now, @Param("before") LocalDateTime before);

    @Update("UPDATE moozu_karaoke_device SET secret_version = secret_version + 1, status = 0 WHERE id = #{id}")
    int rotateKey(@Param("id") Long id);

}
