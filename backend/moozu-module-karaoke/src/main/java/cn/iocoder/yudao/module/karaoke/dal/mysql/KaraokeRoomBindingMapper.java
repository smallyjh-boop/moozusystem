package cn.iocoder.yudao.module.karaoke.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeRoomBindingDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface KaraokeRoomBindingMapper extends BaseMapperX<KaraokeRoomBindingDO> {

    default KaraokeRoomBindingDO selectByRoom(Long roomId) {
        return selectOne(KaraokeRoomBindingDO::getRoomId, roomId);
    }

}
