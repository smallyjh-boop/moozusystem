package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.RoomStickerPrintDO;
import org.apache.ibatis.annotations.Mapper;

/** 包房贴纸打印记录（门店级，每房一行） */
@Mapper
public interface RoomStickerPrintMapper extends BaseMapperX<RoomStickerPrintDO> {

    default RoomStickerPrintDO selectByRoom(Long roomId) {
        return selectOne(RoomStickerPrintDO::getRoomId, roomId);
    }

}
