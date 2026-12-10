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

/** 包房二维码版本（门店级） */
@Mapper
public interface SvcRoomQrMapper extends BaseMapperX<SvcRoomQrDO> {

    default SvcRoomQrDO selectByRoomId(Long roomId) {
        return selectOne(SvcRoomQrDO::getRoomId, roomId);
    }

    /** 轮换：版本 +1（旧码立即失效） */
    @Update("UPDATE moozu_svc_room_qr SET qr_version = qr_version + 1, rotated_at_utc = #{now} WHERE id = #{id} AND deleted = 0")
    int rotate(@Param("id") Long id, @Param("now") LocalDateTime now);

}
