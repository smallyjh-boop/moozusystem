package cn.iocoder.yudao.module.store.service.room;

import cn.iocoder.yudao.module.store.controller.admin.vo.FloorSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.RoomSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.SeatSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomSeatDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;

import java.util.List;

/** 楼层 / 包房 / 客位：门店级，必须在门店上下文中调用 */
public interface RoomService {

    /** 每间包房最多客位数（与 RoomSaveReqVO.seatCount 上限一致） */
    int MAX_SEATS = 20;
    /** 批量新增一次最多包房数 */
    int MAX_BATCH_ROOMS = 200;

    // ==================== 楼层 ====================

    List<StoreFloorDO> getFloorList();

    Long createFloor(FloorSaveReqVO reqVO);

    void updateFloor(FloorSaveReqVO reqVO);

    /** 删除楼层：楼层下还有包房时拒绝 */
    void deleteFloor(Long id);

    // ==================== 包房 ====================

    List<RoomDO> getRoomList(Long floorId);

    Long createRoom(RoomSaveReqVO reqVO);

    /** 批量新增：一次事务，房号与已有包房或本批内部冲突时整体失败 */
    List<Long> batchCreateRooms(List<RoomSaveReqVO> rooms);

    /** 修改包房：seatCount 非空且与现有客位数不同时增减客位（减少时从最大号删起，在用的客位不能删） */
    void updateRoom(RoomSaveReqVO reqVO);

    void deleteRoom(Long id);

    // ==================== 客位 ====================

    /** 客位列表：roomId 为空时返回本店全部客位 */
    List<RoomSeatDO> getSeatList(Long roomId);

    Long createSeat(SeatSaveReqVO reqVO);

    void updateSeat(SeatSaveReqVO reqVO);

    /** 删除客位：有进行中的钟、或包房正在开台时拒绝 */
    void deleteSeat(Long id);

}
