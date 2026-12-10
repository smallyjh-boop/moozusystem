package cn.iocoder.yudao.module.store.service.room;

import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.controller.admin.vo.RoomSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomSeatDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.RoomSeatMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreFloorMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import cn.iocoder.yudao.module.store.api.quota.BrandQuotaHook;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;

@Service
public class RoomServiceImpl implements RoomService {

    @Resource
    private StoreMapper storeMapper;
    @Resource
    private StoreFloorMapper floorMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private RoomSeatMapper seatMapper;
    /** 订阅配额（平台模块实现）：包房超配额不阻断，只记超额 */
    @Resource
    private ObjectProvider<BrandQuotaHook> quotaHooks;

    @Override
    public List<StoreFloorDO> getFloorList() {
        return floorMapper.selectListOrdered();
    }

    @Override
    public List<RoomDO> getRoomList(Long floorId) {
        return roomMapper.selectListByFloor(floorId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createRoom(RoomSaveReqVO reqVO) {
        validateFloor(reqVO.getFloorId());
        RoomTypeEnum type = RoomTypeEnum.parse(reqVO.getRoomType());
        if (roomMapper.selectByRoomNo(reqVO.getRoomNo()) != null) {
            throw exception(ROOM_NO_DUPLICATE, reqVO.getRoomNo());
        }
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        if (store.getRoomQuota() != null && roomMapper.selectCount() >= store.getRoomQuota()) {
            throw exception(STORE_ROOM_QUOTA_EXCEEDED, store.getRoomQuota());
        }
        RoomDO room = BeanUtils.toBean(reqVO, RoomDO.class);
        room.setId(null);
        if (room.getSeatCount() == null) {
            room.setSeatCount(type.getDefaultSeatCount());
        }
        roomMapper.insert(room);
        for (int i = 1; i <= room.getSeatCount(); i++) {
            RoomSeatDO seat = new RoomSeatDO();
            seat.setRoomId(room.getId());
            seat.setSeatNo(i);
            seat.setName(i + "号床");
            seatMapper.insert(seat);
        }
        quotaHooks.orderedStream().forEach(h -> h.afterRoomsAdded(store.getId(), 1));
        return room.getId();
    }

    @Override
    public void updateRoom(RoomSaveReqVO reqVO) {
        RoomDO old = validateRoom(reqVO.getId());
        validateFloor(reqVO.getFloorId());
        RoomTypeEnum.parse(reqVO.getRoomType());
        if (!Objects.equals(old.getRoomNo(), reqVO.getRoomNo()) && roomMapper.selectByRoomNo(reqVO.getRoomNo()) != null) {
            throw exception(ROOM_NO_DUPLICATE, reqVO.getRoomNo());
        }
        // 客位数变更走单独接口（涉及在用的钟），这里不改
        RoomDO update = BeanUtils.toBean(reqVO, RoomDO.class);
        update.setSeatCount(null);
        roomMapper.updateById(update);
    }

    @Override
    public void deleteRoom(Long id) {
        validateRoom(id);
        roomMapper.deleteById(id);
    }

    private RoomDO validateRoom(Long id) {
        RoomDO room = id == null ? null : roomMapper.selectById(id);
        if (room == null) {
            throw exception(ROOM_NOT_EXISTS);
        }
        return room;
    }

    private void validateFloor(Long floorId) {
        if (floorMapper.selectById(floorId) == null) {
            throw exception(FLOOR_NOT_EXISTS);
        }
    }

}
