package cn.iocoder.yudao.module.store.service.room;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.api.quota.BrandQuotaHook;
import cn.iocoder.yudao.module.store.api.room.RoomSeatUsageChecker;
import cn.iocoder.yudao.module.store.api.room.RoomUsageChecker;
import cn.iocoder.yudao.module.store.controller.admin.vo.FloorSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.RoomSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.SeatSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomSeatDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.dal.dataobject.FloorMapLocatorDO;
import cn.iocoder.yudao.module.store.dal.mysql.FloorMapLocatorMapper;
import cn.iocoder.yudao.module.store.dal.mysql.FloorMapMapper;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.RoomSeatMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreFloorMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;

/**
 * 楼层 / 包房 / 客位。
 *
 * 并发约定（都在一个事务内）：
 * <ul>
 *     <li>删除楼层先锁楼层行再数包房；新增包房 / 移动包房到某层也先锁该楼层行，二者串行，删除后不会留下孤儿包房</li>
 *     <li>客位增删先锁包房行（同一包房串行分配客位号），删除某个客位再锁该客位行；派钟也锁客位行，二者串行</li>
 *     <li>房号、楼层号、客位号的最终唯一性由部分唯一索引兜底（WHERE deleted = 0），撞索引时转成业务错误</li>
 * </ul>
 */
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
    @Resource
    private FloorMapMapper floorMapMapper;
    @Resource
    private FloorMapLocatorMapper floorMapLocatorMapper;
    /** 订阅配额（平台模块实现）：包房超配额不阻断，只记超额 */
    @Resource
    private ObjectProvider<BrandQuotaHook> quotaHooks;
    /** 客位占用检查（钟房模块实现）：在用的客位不能删 */
    @Resource
    private ObjectProvider<RoomSeatUsageChecker> roomSeatUsageCheckers;
    /** 包房占用检查（交易 / 钟房模块实现）：有开台会话或进行中的钟的包房不能删 */
    @Resource
    private ObjectProvider<RoomUsageChecker> roomUsageCheckers;

    // ==================== 楼层 ====================

    @Override
    public List<StoreFloorDO> getFloorList() {
        return floorMapper.selectListOrdered();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createFloor(FloorSaveReqVO reqVO) {
        if (floorMapper.selectByFloorNo(reqVO.getFloorNo()) != null) {
            throw exception(FLOOR_NO_DUPLICATE, reqVO.getFloorNo());
        }
        StoreFloorDO floor = new StoreFloorDO();
        floor.setFloorNo(reqVO.getFloorNo());
        floor.setName(floorName(reqVO.getName(), reqVO.getFloorNo()));
        floor.setSort(reqVO.getSort() != null ? reqVO.getSort()
                : floorMapper.selectListOrdered().stream().mapToInt(f -> f.getSort() == null ? 0 : f.getSort())
                .max().orElse(-1) + 1);
        try {
            floorMapper.insert(floor);
        } catch (DuplicateKeyException e) {
            throw exception(FLOOR_NO_DUPLICATE, reqVO.getFloorNo());
        }
        return floor.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateFloor(FloorSaveReqVO reqVO) {
        StoreFloorDO old = reqVO.getId() == null ? null : floorMapper.selectById(reqVO.getId());
        if (old == null) {
            throw exception(FLOOR_NOT_EXISTS);
        }
        if (!Objects.equals(old.getFloorNo(), reqVO.getFloorNo()) && floorMapper.selectByFloorNo(reqVO.getFloorNo()) != null) {
            throw exception(FLOOR_NO_DUPLICATE, reqVO.getFloorNo());
        }
        StoreFloorDO update = new StoreFloorDO();
        update.setId(old.getId());
        update.setFloorNo(reqVO.getFloorNo());
        update.setName(floorName(reqVO.getName(), reqVO.getFloorNo()));
        update.setSort(reqVO.getSort());
        try {
            floorMapper.updateById(update);
        } catch (DuplicateKeyException e) {
            throw exception(FLOOR_NO_DUPLICATE, reqVO.getFloorNo());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteFloor(Long id) {
        if (id == null || floorMapper.selectByIdForUpdate(id) == null) {
            throw exception(FLOOR_NOT_EXISTS);
        }
        long rooms = roomMapper.selectCountByFloor(id);
        if (rooms > 0) {
            throw exception(FLOOR_HAS_ROOMS, rooms);
        }
        // 一并清理楼层地图：草稿逻辑删除；已发布版本保留（只追加的历史），标记失效后不再对外提供；定位码逻辑删除
        floorMapMapper.deleteDraftByFloor(id);
        floorMapMapper.retirePublishedByFloor(id, LocalDateTime.now(ZoneOffset.UTC));
        floorMapLocatorMapper.delete(FloorMapLocatorDO::getFloorId, id);
        floorMapper.deleteById(id);
    }

    private static String floorName(String name, int floorNo) {
        return StrUtil.isNotBlank(name) ? name.trim() : (floorNo < 0 ? "B" + (-floorNo) : floorNo + "F");
    }

    // ==================== 包房 ====================

    @Override
    public List<RoomDO> getRoomList(Long floorId) {
        return roomMapper.selectListByFloor(floorId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createRoom(RoomSaveReqVO reqVO) {
        return batchCreateRooms(List.of(reqVO)).get(0);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<Long> batchCreateRooms(List<RoomSaveReqVO> rooms) {
        if (rooms == null || rooms.isEmpty() || rooms.size() > MAX_BATCH_ROOMS) {
            throw exception(ROOM_BATCH_SIZE_INVALID, MAX_BATCH_ROOMS);
        }
        // 1. 本批内部房号不重复、房型合法
        Set<String> roomNos = new LinkedHashSet<>();
        for (RoomSaveReqVO r : rooms) {
            RoomTypeEnum.parse(r.getRoomType());
            if (!roomNos.add(r.getRoomNo())) {
                throw exception(ROOM_NO_DUPLICATE, r.getRoomNo());
            }
        }
        // 2. 锁涉及的楼层（按编号排序加锁，避免两个批次交叉死锁）
        new TreeSet<>(rooms.stream().map(RoomSaveReqVO::getFloorId).toList()).forEach(this::lockFloor);
        // 3. 与已有包房不冲突
        List<RoomDO> existing = roomMapper.selectListByRoomNos(roomNos);
        if (!existing.isEmpty()) {
            throw exception(ROOM_NO_DUPLICATE, String.join("、", existing.stream().map(RoomDO::getRoomNo).sorted().toList()));
        }
        // 4. 门店包房配额
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        if (store.getRoomQuota() != null && roomMapper.selectCount() + rooms.size() > store.getRoomQuota()) {
            throw exception(STORE_ROOM_QUOTA_EXCEEDED, store.getRoomQuota());
        }
        // 5. 写入包房与客位（撞唯一索引 = 并发新增了同一房号，整体回滚）
        List<Long> ids = new ArrayList<>(rooms.size());
        try {
            for (RoomSaveReqVO reqVO : rooms) {
                RoomDO room = BeanUtils.toBean(reqVO, RoomDO.class);
                room.setId(null);
                if (room.getSeatCount() == null) {
                    room.setSeatCount(RoomTypeEnum.parse(reqVO.getRoomType()).getDefaultSeatCount());
                }
                if (room.getStatus() == null) {
                    room.setStatus(0);
                }
                if (room.getSort() == null) {
                    room.setSort(0);
                }
                roomMapper.insert(room);
                for (int i = 1; i <= room.getSeatCount(); i++) {
                    insertSeat(room.getId(), i, null);
                }
                ids.add(room.getId());
            }
        } catch (DuplicateKeyException e) {
            throw exception(ROOM_NO_DUPLICATE, "（并发新增了相同房号，请刷新后重试）");
        }
        int added = rooms.size();
        quotaHooks.orderedStream().forEach(h -> h.afterRoomsAdded(store.getId(), added));
        return ids;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateRoom(RoomSaveReqVO reqVO) {
        RoomDO old = lockRoom(reqVO.getId());
        if (Objects.equals(old.getFloorId(), reqVO.getFloorId())) {
            validateFloor(reqVO.getFloorId());
        } else {
            lockFloor(reqVO.getFloorId());
        }
        RoomTypeEnum.parse(reqVO.getRoomType());
        if (!Objects.equals(old.getRoomNo(), reqVO.getRoomNo()) && roomMapper.selectByRoomNo(reqVO.getRoomNo()) != null) {
            throw exception(ROOM_NO_DUPLICATE, reqVO.getRoomNo());
        }
        RoomDO update = BeanUtils.toBean(reqVO, RoomDO.class);
        update.setSeatCount(null);
        try {
            roomMapper.updateById(update);
        } catch (DuplicateKeyException e) {
            throw exception(ROOM_NO_DUPLICATE, reqVO.getRoomNo());
        }
        if (reqVO.getSeatCount() != null) {
            adjustSeats(old, reqVO.getSeatCount());
        }
    }

    /**
     * 删除包房：先锁包房行，再问占用检查（交易：进行中 / 结账中的开台会话；钟房：进行中的钟），
     * 再逐个锁客位行并做客位占用检查，最后连同客位一起逻辑删除。开台 / 转台写占用段前对包房行加共享锁，与这里串行。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRoom(Long id) {
        RoomDO room = lockRoom(id);
        for (RoomUsageChecker checker : roomUsageCheckers.orderedStream().toList()) {
            String reason = checker.roomInUseReason(room.getId());
            if (reason != null) {
                throw exception(ROOM_IN_USE, room.getRoomNo(), reason);
            }
        }
        List<RoomSeatDO> seats = seatMapper.selectListByRoom(room.getId());
        for (RoomSeatDO seat : seats) {
            lockAndCheckFree(seat);
        }
        for (RoomSeatDO seat : seats) {
            seatMapper.deleteById(seat.getId());
        }
        roomMapper.deleteById(room.getId());
    }

    private RoomDO lockRoom(Long id) {
        RoomDO room = id == null ? null : roomMapper.selectByIdForUpdate(id);
        if (room == null) {
            throw exception(ROOM_NOT_EXISTS);
        }
        return room;
    }

    private void validateFloor(Long floorId) {
        if (floorId == null || floorMapper.selectById(floorId) == null) {
            throw exception(FLOOR_NOT_EXISTS);
        }
    }

    private void lockFloor(Long floorId) {
        if (floorId == null || floorMapper.selectByIdForUpdate(floorId) == null) {
            throw exception(FLOOR_NOT_EXISTS);
        }
    }

    // ==================== 客位 ====================

    @Override
    public List<RoomSeatDO> getSeatList(Long roomId) {
        if (roomId == null) {
            List<RoomSeatDO> all = new ArrayList<>(seatMapper.selectList());
            all.sort(Comparator.comparing(RoomSeatDO::getRoomId).thenComparing(RoomSeatDO::getSeatNo));
            return all;
        }
        return seatMapper.selectListByRoom(roomId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createSeat(SeatSaveReqVO reqVO) {
        RoomDO room = lockRoom(reqVO.getRoomId());
        List<RoomSeatDO> seats = seatMapper.selectListByRoom(room.getId());
        if (seats.size() >= MAX_SEATS) {
            throw exception(SEAT_COUNT_INVALID, MAX_SEATS);
        }
        int next = seats.stream().mapToInt(RoomSeatDO::getSeatNo).max().orElse(0) + 1;
        Long id = insertSeat(room.getId(), next, reqVO.getName());
        syncSeatCount(room.getId());
        return id;
    }

    @Override
    public void updateSeat(SeatSaveReqVO reqVO) {
        RoomSeatDO seat = reqVO.getId() == null ? null : seatMapper.selectById(reqVO.getId());
        if (seat == null) {
            throw exception(SEAT_NOT_EXISTS);
        }
        RoomSeatDO update = new RoomSeatDO();
        update.setId(seat.getId());
        update.setName(StrUtil.isNotBlank(reqVO.getName()) ? reqVO.getName().trim() : seat.getSeatNo() + "号床");
        seatMapper.updateById(update);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteSeat(Long id) {
        RoomSeatDO seat = id == null ? null : seatMapper.selectById(id);
        if (seat == null) {
            throw exception(SEAT_NOT_EXISTS);
        }
        lockRoom(seat.getRoomId());
        seatMapper.deleteById(lockAndCheckFree(seat).getId());
        syncSeatCount(seat.getRoomId());
    }

    /** 把包房客位调整到 target 个：增加时接着最大号往后建；减少时从最大号删起，任一在用则整体失败 */
    private void adjustSeats(RoomDO room, int target) {
        if (target < 0 || target > MAX_SEATS) {
            throw exception(SEAT_COUNT_INVALID, MAX_SEATS);
        }
        List<RoomSeatDO> seats = seatMapper.selectListByRoom(room.getId());
        int current = seats.size();
        if (target == current) {
            if (!Objects.equals(room.getSeatCount(), current)) {
                syncSeatCount(room.getId());
            }
            return;
        }
        if (target > current) {
            int next = seats.stream().mapToInt(RoomSeatDO::getSeatNo).max().orElse(0) + 1;
            for (int i = 0; i < target - current; i++) {
                insertSeat(room.getId(), next + i, null);
            }
        } else {
            List<RoomSeatDO> desc = new ArrayList<>(seats);
            desc.sort(Comparator.comparing(RoomSeatDO::getSeatNo).reversed());
            // 先逐个锁住并检查全部要删的客位，任一在用整体失败，再删除
            List<RoomSeatDO> toRemove = new ArrayList<>();
            for (RoomSeatDO seat : desc.subList(0, current - target)) {
                toRemove.add(lockAndCheckFree(seat));
            }
            toRemove.forEach(s -> seatMapper.deleteById(s.getId()));
        }
        syncSeatCount(room.getId());
    }

    /** 锁客位行 → 问占用检查，在用则抛错（调用方已锁包房行） */
    private RoomSeatDO lockAndCheckFree(RoomSeatDO seat) {
        RoomSeatDO locked = seatMapper.selectByIdForUpdate(seat.getId());
        if (locked == null) {
            throw exception(SEAT_NOT_EXISTS);
        }
        for (RoomSeatUsageChecker checker : roomSeatUsageCheckers.orderedStream().toList()) {
            String reason = checker.seatInUseReason(locked.getRoomId(), locked.getId());
            if (reason != null) {
                throw exception(SEAT_IN_USE, StrUtil.blankToDefault(locked.getName(), locked.getSeatNo() + "号床"), reason);
            }
        }
        return locked;
    }

    private Long insertSeat(Long roomId, int seatNo, String name) {
        RoomSeatDO seat = new RoomSeatDO();
        seat.setRoomId(roomId);
        seat.setSeatNo(seatNo);
        seat.setName(StrUtil.isNotBlank(name) ? name.trim() : seatNo + "号床");
        seatMapper.insert(seat);
        return seat.getId();
    }

    /** 包房 seat_count 与实际客位数保持一致 */
    private void syncSeatCount(Long roomId) {
        RoomDO update = new RoomDO();
        update.setId(roomId);
        update.setSeatCount(seatMapper.selectListByRoom(roomId).size());
        roomMapper.updateById(update);
    }

}
