package cn.iocoder.yudao.module.store.service.store;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.store.api.quota.BrandQuotaHook;
import cn.iocoder.yudao.module.store.controller.admin.vo.LegalEntitySaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreBrandRespVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreSetupReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreUpdateReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.*;
import cn.iocoder.yudao.module.store.dal.mysql.*;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;

@Service
@Validated
public class StoreServiceImpl implements StoreService {

    @Resource
    private LegalEntityMapper legalEntityMapper;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private StoreFloorMapper floorMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private RoomSeatMapper seatMapper;
    /** 订阅配额（平台模块实现；没有实现时不限制） */
    @Resource
    private ObjectProvider<BrandQuotaHook> quotaHooks;

    @Override
    public Long saveLegalEntity(LegalEntitySaveReqVO reqVO) {
        LegalEntityDO entity = BeanUtils.toBean(reqVO, LegalEntityDO.class);
        if (reqVO.getId() == null) {
            entity.setStatus(0);
            legalEntityMapper.insert(entity);
        } else {
            if (legalEntityMapper.selectById(reqVO.getId()) == null) {
                throw exception(LEGAL_ENTITY_NOT_EXISTS);
            }
            legalEntityMapper.updateById(entity);
        }
        return entity.getId();
    }

    @Override
    public List<LegalEntityDO> getLegalEntityList() {
        return legalEntityMapper.selectList();
    }

    @Override
    public void updateLegalEntityStatus(Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw exception(LEGAL_ENTITY_STATUS_INVALID);
        }
        if (id == null || legalEntityMapper.selectById(id) == null) {
            throw exception(LEGAL_ENTITY_NOT_EXISTS);
        }
        LegalEntityDO update = new LegalEntityDO();
        update.setId(id);
        update.setStatus(status);
        legalEntityMapper.updateById(update);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteLegalEntity(Long id) {
        if (id == null || legalEntityMapper.selectByIdForUpdate(id) == null) {
            throw exception(LEGAL_ENTITY_NOT_EXISTS);
        }
        long stores = storeMapper.selectCountByLegalEntity(id);
        if (stores > 0) {
            throw exception(LEGAL_ENTITY_IN_USE, stores);
        }
        legalEntityMapper.deleteById(id);
    }

    @Override
    public List<StoreBrandRespVO> getBrandStoreList(Collection<Long> accessibleStoreIds, String keyword, Integer status,
                                                    Long legalEntityId) {
        if (CollUtil.isEmpty(accessibleStoreIds)) {
            return Collections.emptyList();
        }
        List<StoreDO> stores = storeMapper.selectListByIds(accessibleStoreIds, keyword, status, legalEntityId);
        if (stores.isEmpty()) {
            return Collections.emptyList();
        }
        Map<Long, String> entityNames = new HashMap<>();
        legalEntityMapper.selectList().forEach(e -> entityNames.put(e.getId(), e.getName()));
        // 跨门店统计：包房是门店级表，显式忽略门店隔离（仍受租户隔离），并且只统计上面已按可访问门店过滤后的门店
        List<Long> storeIds = stores.stream().map(StoreDO::getId).toList();
        Map<Long, Map<String, Object>> stats = new HashMap<>();
        StoreUtils.executeIgnore(() -> roomMapper.selectRoomStatsByStoreIds(storeIds))
                .forEach(row -> {
                    // 列名大小写因数据库而异（H2 大写），统一转小写
                    Map<String, Object> lower = new HashMap<>();
                    row.forEach((k, v) -> lower.put(k.toLowerCase(Locale.ROOT), v));
                    stats.put(toLong(lower.get("store_id")), lower);
                });
        List<StoreBrandRespVO> result = new ArrayList<>(stores.size());
        for (StoreDO store : stores) {
            StoreBrandRespVO vo = BeanUtils.toBean(store, StoreBrandRespVO.class);
            vo.setLegalEntityName(entityNames.get(store.getLegalEntityId()));
            Map<String, Object> row = stats.getOrDefault(store.getId(), Map.of());
            vo.setRoomCount(toLong(row.getOrDefault("room_count", 0L)));
            vo.setDisabledRoomCount(toLong(row.getOrDefault("disabled_count", 0L)));
            vo.setSeatCount(toLong(row.getOrDefault("seat_count", 0L)));
            result.add(vo);
        }
        return result;
    }

    private static Long toLong(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long setupStore(StoreSetupReqVO reqVO) {
        // 锁主体行：与删除主体互斥（删除时数门店，开店时插门店）
        LegalEntityDO legalEntity = legalEntityMapper.selectByIdForUpdate(reqVO.getLegalEntityId());
        if (legalEntity == null) {
            throw exception(LEGAL_ENTITY_NOT_EXISTS);
        }
        if (Objects.equals(legalEntity.getStatus(), 1)) {
            throw exception(LEGAL_ENTITY_DISABLED);
        }
        if (storeMapper.selectByCode(reqVO.getCode()) != null) {
            throw exception(STORE_CODE_DUPLICATE);
        }
        validateTimezone(reqVO.getTimezone());
        // 校验楼层号不重复、房型合法、总包房数不超配额
        Set<Integer> floorNos = new HashSet<>();
        int totalRooms = 0;
        for (StoreSetupReqVO.FloorSetup floor : reqVO.getFloors()) {
            if (!floorNos.add(floor.getFloorNo())) {
                throw exception(FLOOR_NO_DUPLICATE, floor.getFloorNo());
            }
            for (StoreSetupReqVO.RoomGroup group : floor.getRoomGroups()) {
                RoomTypeEnum.parse(group.getRoomType());
                totalRooms += group.getCount();
            }
        }
        if (reqVO.getRoomQuota() != null && totalRooms > reqVO.getRoomQuota()) {
            throw exception(STORE_ROOM_QUOTA_EXCEEDED, reqVO.getRoomQuota());
        }

        // 订阅门店配额：新增门店是管理操作，超配额直接拒绝
        long storeCount = storeMapper.selectCount();
        quotaHooks.orderedStream().forEach(h -> h.beforeCreateStore(storeCount));

        StoreDO store = BeanUtils.toBean(reqVO, StoreDO.class);
        store.setStatus(0);
        storeMapper.insert(store);

        // 门店下的数据在该门店上下文中写入：store_id 由拦截器自动填充
        StoreUtils.execute(store.getId(), () -> createFloorsAndRooms(reqVO));
        // 订阅包房配额：不阻断，超出部分由平台记超额
        if (totalRooms > 0) {
            int added = totalRooms;
            quotaHooks.orderedStream().forEach(h -> h.afterRoomsAdded(store.getId(), added));
        }
        return store.getId();
    }

    private void createFloorsAndRooms(StoreSetupReqVO reqVO) {
        Set<String> roomNos = new HashSet<>();
        int floorSort = 0;
        for (StoreSetupReqVO.FloorSetup floorSetup : reqVO.getFloors()) {
            StoreFloorDO floor = new StoreFloorDO();
            floor.setFloorNo(floorSetup.getFloorNo());
            floor.setName(StrUtil.blankToDefault(floorSetup.getName(),
                    floorSetup.getFloorNo() < 0 ? "B" + (-floorSetup.getFloorNo()) : floorSetup.getFloorNo() + "F"));
            floor.setSort(floorSort++);
            floorMapper.insert(floor);

            int seq = 1;
            for (StoreSetupReqVO.RoomGroup group : floorSetup.getRoomGroups()) {
                RoomTypeEnum type = RoomTypeEnum.parse(group.getRoomType());
                int seatCount = group.getSeatCount() != null ? group.getSeatCount() : type.getDefaultSeatCount();
                for (int i = 0; i < group.getCount(); i++, seq++) {
                    String roomNo = StoreService.formatRoomNo(reqVO.getRoomNoPattern(), floorSetup.getFloorNo(), seq);
                    if (!roomNos.add(roomNo)) {
                        throw exception(ROOM_NO_DUPLICATE, roomNo);
                    }
                    RoomDO room = new RoomDO();
                    room.setFloorId(floor.getId());
                    room.setRoomNo(roomNo);
                    room.setName(roomNo);
                    room.setRoomType(type.name());
                    room.setSeatCount(seatCount);
                    room.setStatus(0);
                    room.setSort(seq);
                    roomMapper.insert(room);
                    createSeats(room.getId(), seatCount);
                }
            }
        }
    }

    private void createSeats(Long roomId, int seatCount) {
        for (int i = 1; i <= seatCount; i++) {
            RoomSeatDO seat = new RoomSeatDO();
            seat.setRoomId(roomId);
            seat.setSeatNo(i);
            seat.setName(i + "号床");
            seatMapper.insert(seat);
        }
    }

    @Override
    public void updateStore(StoreUpdateReqVO reqVO) {
        validateStoreExists(reqVO.getId());
        if (reqVO.getTimezone() != null) {
            validateTimezone(reqVO.getTimezone());
        }
        storeMapper.updateById(BeanUtils.toBean(reqVO, StoreDO.class));
    }

    @Override
    public StoreDO getStore(Long id) {
        return storeMapper.selectById(id);
    }

    @Override
    public StoreDO validateStoreExists(Long id) {
        StoreDO store = storeMapper.selectById(id);
        if (store == null) {
            throw exception(STORE_NOT_EXISTS);
        }
        return store;
    }

    @Override
    public List<StoreDO> getStoreList(Collection<Long> ids) {
        return CollUtil.isEmpty(ids) ? Collections.emptyList() : storeMapper.selectListByIds(ids);
    }

    private static void validateTimezone(String timezone) {
        try {
            ZoneId.of(timezone);
        } catch (DateTimeException e) {
            throw exception(TIMEZONE_INVALID, timezone);
        }
    }

}
