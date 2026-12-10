package cn.iocoder.yudao.module.store.service.room;

import cn.iocoder.yudao.module.store.controller.admin.vo.RoomSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;

import java.util.List;

/** 包房：门店级，必须在门店上下文中调用 */
public interface RoomService {

    List<StoreFloorDO> getFloorList();

    List<RoomDO> getRoomList(Long floorId);

    Long createRoom(RoomSaveReqVO reqVO);

    void updateRoom(RoomSaveReqVO reqVO);

    void deleteRoom(Long id);

}
