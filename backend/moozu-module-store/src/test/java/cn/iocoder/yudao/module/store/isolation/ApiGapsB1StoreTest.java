package cn.iocoder.yudao.module.store.isolation;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.store.api.room.RoomSeatUsageChecker;
import cn.iocoder.yudao.module.store.api.room.RoomUsageChecker;
import cn.iocoder.yudao.module.store.controller.admin.vo.FloorSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.RoomSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.SeatSaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreBrandRespVO;
import cn.iocoder.yudao.module.store.dal.dataobject.*;
import cn.iocoder.yudao.module.store.dal.mysql.*;
import cn.iocoder.yudao.module.store.service.room.RoomService;
import cn.iocoder.yudao.module.store.service.room.RoomServiceImpl;
import cn.iocoder.yudao.module.store.service.store.StoreService;
import cn.iocoder.yudao.module.store.service.store.StoreServiceImpl;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.function.Supplier;

import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * B1 补的门店接口（H2）：楼层增删改、客位增删改与修改包房时增减客位、包房批量新增、品牌门店列表、经营主体停用 / 删除。
 * 两个租户 × 每租户两家门店，覆盖"别的门店 / 别的品牌查不到、改不到"，以及不能删的约束。
 */
@Import({IsolationDbTestConfiguration.class, RoomServiceImpl.class, StoreServiceImpl.class,
        ApiGapsB1StoreTest.SeatCheckerConfig.class})
class ApiGapsB1StoreTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;

    /** 测试里"在用"的客位 */
    static final Set<Long> BUSY_SEATS = Collections.synchronizedSet(new HashSet<>());
    /** 测试里"在用"的包房（C1：有开台会话 / 进行中的钟） */
    static final Set<Long> BUSY_ROOMS = Collections.synchronizedSet(new HashSet<>());

    @TestConfiguration(proxyBeanMethods = false)
    static class SeatCheckerConfig {
        @Bean
        RoomSeatUsageChecker testSeatUsageChecker() {
            return (roomId, seatId) -> BUSY_SEATS.contains(seatId) ? "有进行中的钟" : null;
        }

        @Bean
        RoomUsageChecker testRoomUsageChecker() {
            return roomId -> BUSY_ROOMS.contains(roomId) ? "有进行中或结账中的开台会话" : null;
        }
    }

    @Resource
    private RoomService roomService;
    @Resource
    private StoreService storeService;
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
    @Resource
    private FloorMapMapper floorMapMapper;
    @Resource
    private FloorMapLocatorMapper floorMapLocatorMapper;

    private final Map<Long, List<Long>> stores = new HashMap<>();
    private final Map<Long, Long> entities = new HashMap<>();
    private final Map<Long, Long> floorByStore = new HashMap<>();
    private final Map<Long, Long> roomByStore = new HashMap<>();

    @BeforeEach
    void seed() {
        BUSY_SEATS.clear();
        BUSY_ROOMS.clear();
        for (long tenant : List.of(T1, T2)) {
            TenantUtils.execute(tenant, () -> {
                LegalEntityDO entity = new LegalEntityDO();
                entity.setName("主体" + tenant);
                entity.setEntityType(1);
                entity.setCountryCode("CN");
                entity.setStatus(0);
                legalEntityMapper.insert(entity);
                entities.put(tenant, entity.getId());
                for (int i = 1; i <= 2; i++) {
                    StoreDO store = new StoreDO();
                    store.setLegalEntityId(entity.getId());
                    store.setCode("S" + i);
                    store.setName("门店" + tenant + "-" + i);
                    store.setStatus(0);
                    store.setCountryCode("CN");
                    store.setTimezone("Asia/Shanghai");
                    store.setCurrency("CNY");
                    store.setLocale("zh-CN");
                    store.setBusinessDayCutover(LocalTime.of(6, 0));
                    storeMapper.insert(store);
                    stores.computeIfAbsent(tenant, k -> new ArrayList<>()).add(store.getId());
                    StoreUtils.execute(store.getId(), () -> {
                        StoreFloorDO floor = new StoreFloorDO();
                        floor.setFloorNo(3);
                        floor.setName("3F");
                        floor.setSort(1);
                        floorMapper.insert(floor);
                        floorByStore.put(store.getId(), floor.getId());
                        RoomSaveReqVO room = new RoomSaveReqVO();
                        room.setFloorId(floor.getId());
                        room.setRoomNo("V308");
                        room.setRoomType("SPA");
                        room.setSeatCount(2);
                        roomByStore.put(store.getId(), roomService.createRoom(room));
                    });
                }
            });
        }
    }

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private Long store(long tenant, int index) {
        return stores.get(tenant).get(index);
    }

    private <T> T in(long tenant, Long storeId, Supplier<T> action) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(storeId, action));
    }

    private void inRun(long tenant, Long storeId, Runnable action) {
        TenantUtils.execute(tenant, () -> StoreUtils.execute(storeId, action));
    }

    private static void assertCode(int code, Executable executable) {
        ServiceException e = assertThrows(ServiceException.class, executable);
        assertEquals(code, e.getCode(), e.getMessage());
    }

    private static FloorSaveReqVO floor(Long id, int floorNo, String name) {
        FloorSaveReqVO vo = new FloorSaveReqVO();
        vo.setId(id);
        vo.setFloorNo(floorNo);
        vo.setName(name);
        return vo;
    }

    private static RoomSaveReqVO room(Long floorId, String roomNo, Integer seatCount) {
        RoomSaveReqVO vo = new RoomSaveReqVO();
        vo.setFloorId(floorId);
        vo.setRoomNo(roomNo);
        vo.setRoomType("SPA");
        vo.setSeatCount(seatCount);
        return vo;
    }

    // ==================== 楼层 ====================

    @Test
    void floorCrudAndCannotDeleteWithRooms() {
        Long s11 = store(T1, 0);
        Long f5 = in(T1, s11, () -> roomService.createFloor(floor(null, 5, null)));
        assertEquals("5F", in(T1, s11, () -> floorMapper.selectById(f5)).getName());
        Long fb1 = in(T1, s11, () -> roomService.createFloor(floor(null, -1, "")));
        assertEquals("B1", in(T1, s11, () -> floorMapper.selectById(fb1)).getName());
        // 楼层号门店内唯一
        assertCode(FLOOR_NO_DUPLICATE.getCode(), () -> inRun(T1, s11, () -> roomService.createFloor(floor(null, 3, "x"))));
        // 别的门店可以有同号楼层
        assertNotNull(in(T1, store(T1, 1), () -> roomService.createFloor(floor(null, 5, "五楼"))));
        // 修改
        inRun(T1, s11, () -> roomService.updateFloor(floor(f5, 6, "六楼")));
        assertEquals(6, in(T1, s11, () -> floorMapper.selectById(f5)).getFloorNo());
        assertCode(FLOOR_NO_DUPLICATE.getCode(), () -> inRun(T1, s11, () -> roomService.updateFloor(floor(f5, 3, "x"))));
        // 有包房的楼层不能删
        assertCode(FLOOR_HAS_ROOMS.getCode(), () -> inRun(T1, s11, () -> roomService.deleteFloor(floorByStore.get(s11))));
        // 空楼层可以删
        inRun(T1, s11, () -> roomService.deleteFloor(f5));
        assertNull(in(T1, s11, () -> floorMapper.selectById(f5)));
    }

    @Test
    void floorOfOtherStoreOrBrandIsInvisible() {
        Long s11 = store(T1, 0);
        Long target = in(T1, s11, () -> roomService.createFloor(floor(null, 8, "八楼")));
        // 同品牌别的门店：改不到、删不到
        assertCode(FLOOR_NOT_EXISTS.getCode(), () -> inRun(T1, store(T1, 1), () -> roomService.updateFloor(floor(target, 9, "x"))));
        assertCode(FLOOR_NOT_EXISTS.getCode(), () -> inRun(T1, store(T1, 1), () -> roomService.deleteFloor(target)));
        // 别的品牌（即使带上这家门店编号）：查不到、删不到
        assertCode(FLOOR_NOT_EXISTS.getCode(), () -> inRun(T2, s11, () -> roomService.deleteFloor(target)));
        assertTrue(in(T2, s11, () -> roomService.getFloorList()).isEmpty());
        assertEquals(8, in(T1, s11, () -> floorMapper.selectById(target)).getFloorNo());
        // 在别的门店删同品牌门店 A 的楼层也无效：A 的楼层仍在
        assertEquals(2, in(T1, s11, () -> roomService.getFloorList()).size());
    }

    // ==================== C1：删除包房 / 删除楼层清理地图 ====================

    @Test
    void deleteRoomRejectedWhileInUseAndRemovesSeats() {
        Long s11 = store(T1, 0);
        Long roomId = roomByStore.get(s11);
        // 有开台会话 / 进行中的钟：不能删，客位也不动
        BUSY_ROOMS.add(roomId);
        assertCode(ROOM_IN_USE.getCode(), () -> inRun(T1, s11, () -> roomService.deleteRoom(roomId)));
        assertNotNull(in(T1, s11, () -> roomMapper.selectById(roomId)));
        BUSY_ROOMS.clear();
        // 某个客位上有进行中的钟：同样不能删
        Long seat2 = seatId(T1, s11, roomId, 2);
        BUSY_SEATS.add(seat2);
        assertCode(SEAT_IN_USE.getCode(), () -> inRun(T1, s11, () -> roomService.deleteRoom(roomId)));
        assertEquals(List.of(1, 2), seatNos(T1, s11, roomId));
        BUSY_SEATS.clear();
        // 别的门店 / 别的品牌删不到
        assertCode(ROOM_NOT_EXISTS.getCode(), () -> inRun(T1, store(T1, 1), () -> roomService.deleteRoom(roomId)));
        assertCode(ROOM_NOT_EXISTS.getCode(), () -> inRun(T2, s11, () -> roomService.deleteRoom(roomId)));
        // 空闲：连同客位一起删
        inRun(T1, s11, () -> roomService.deleteRoom(roomId));
        assertNull(in(T1, s11, () -> roomMapper.selectById(roomId)));
        assertTrue(seatNos(T1, s11, roomId).isEmpty());
        // 别的门店同房号包房不受影响
        assertNotNull(in(T1, store(T1, 1), () -> roomMapper.selectById(roomByStore.get(store(T1, 1)))));
    }

    @Test
    void deleteFloorCleansMapDraftAndRetiresPublished() {
        Long s11 = store(T1, 0);
        Long s12 = store(T1, 1);
        Long f5 = in(T1, s11, () -> roomService.createFloor(floor(null, 5, null)));
        Long draftId = in(T1, s11, () -> insertMap(f5, FloorMapDO.STATUS_DRAFT, 1));
        Long pub1 = in(T1, s11, () -> insertMap(f5, FloorMapDO.STATUS_PUBLISHED, 1));
        Long pub2 = in(T1, s11, () -> insertMap(f5, FloorMapDO.STATUS_PUBLISHED, 2));
        Long locatorId = in(T1, s11, () -> insertLocator(f5, "L5"));
        // 别的门店的楼层地图（用 s11 的楼层编号，模拟撞号）不能被波及
        Long otherDraft = in(T1, s12, () -> insertMap(f5, FloorMapDO.STATUS_DRAFT, 1));
        Long otherPub = in(T1, s12, () -> insertMap(f5, FloorMapDO.STATUS_PUBLISHED, 1));
        assertEquals(pub2, in(T1, s11, () -> floorMapMapper.selectLatestPublished(f5)).getId());

        inRun(T1, s11, () -> roomService.deleteFloor(f5));

        assertNull(in(T1, s11, () -> floorMapMapper.selectById(draftId)));
        assertNull(in(T1, s11, () -> floorMapMapper.selectDraft(f5)));
        // 已发布版本保留（历史），但打上失效时间、不再对外提供
        FloorMapDO kept = in(T1, s11, () -> floorMapMapper.selectById(pub1));
        assertNotNull(kept);
        assertNotNull(kept.getRetiredAtUtc());
        assertNotNull(in(T1, s11, () -> floorMapMapper.selectById(pub2)).getRetiredAtUtc());
        assertNull(in(T1, s11, () -> floorMapMapper.selectLatestPublished(f5)));
        assertTrue(in(T1, s11, () -> floorMapMapper.selectPublishedHeads()).stream()
                .noneMatch(h -> f5.equals(h.getFloorId())));
        assertNull(in(T1, s11, () -> floorMapLocatorMapper.selectById(locatorId)));
        // 别的门店不受影响
        assertNotNull(in(T1, s12, () -> floorMapMapper.selectById(otherDraft)));
        assertNull(in(T1, s12, () -> floorMapMapper.selectById(otherPub)).getRetiredAtUtc());
    }

    private Long insertMap(Long floorId, String status, int version) {
        FloorMapDO map = new FloorMapDO();
        map.setFloorId(floorId);
        map.setStatus(status);
        map.setVersion(version);
        map.setRevision(1);
        map.setCanvasWidth(800);
        map.setCanvasHeight(600);
        map.setElements("[]");
        if (FloorMapDO.STATUS_PUBLISHED.equals(status)) {
            map.setStaffJson("{}");
            map.setCustomerJson("{}");
            map.setPublishedAtUtc(LocalDateTime.now());
        }
        floorMapMapper.insert(map);
        return map.getId();
    }

    private Long insertLocator(Long floorId, String code) {
        FloorMapLocatorDO locator = new FloorMapLocatorDO();
        locator.setFloorId(floorId);
        locator.setCode(code);
        locator.setName(code);
        locator.setX(1);
        locator.setY(1);
        locator.setHeadingDeg(0);
        locator.setStatus(0);
        floorMapLocatorMapper.insert(locator);
        return locator.getId();
    }

    // ==================== 客位 ====================

    @Test
    void updateRoomAdjustsSeats() {
        Long s11 = store(T1, 0);
        Long roomId = roomByStore.get(s11);
        assertEquals(List.of(1, 2), seatNos(T1, s11, roomId));
        // 增加到 4：接着最大号往后建
        RoomSaveReqVO update = room(floorByStore.get(s11), "V308", 4);
        update.setId(roomId);
        inRun(T1, s11, () -> roomService.updateRoom(update));
        assertEquals(List.of(1, 2, 3, 4), seatNos(T1, s11, roomId));
        assertEquals(4, in(T1, s11, () -> roomMapper.selectById(roomId)).getSeatCount());
        // 减少到 1：3 号床在用 → 整体失败，一个都不删
        Long seat3 = seatId(T1, s11, roomId, 3);
        BUSY_SEATS.add(seat3);
        update.setSeatCount(1);
        assertCode(SEAT_IN_USE.getCode(), () -> inRun(T1, s11, () -> roomService.updateRoom(update)));
        assertEquals(List.of(1, 2, 3, 4), seatNos(T1, s11, roomId));
        // 释放后可以减
        BUSY_SEATS.clear();
        inRun(T1, s11, () -> roomService.updateRoom(update));
        assertEquals(List.of(1), seatNos(T1, s11, roomId));
        assertEquals(1, in(T1, s11, () -> roomMapper.selectById(roomId)).getSeatCount());
        // 不传 seatCount 不动客位
        update.setSeatCount(null);
        update.setName("贵宾");
        inRun(T1, s11, () -> roomService.updateRoom(update));
        assertEquals(List.of(1), seatNos(T1, s11, roomId));
        // 别的门店的客位不受影响
        assertEquals(List.of(1, 2), seatNos(T1, store(T1, 1), roomByStore.get(store(T1, 1))));
        // 超上限
        update.setSeatCount(RoomService.MAX_SEATS + 1);
        assertCode(SEAT_COUNT_INVALID.getCode(), () -> inRun(T1, s11, () -> roomService.updateRoom(update)));
    }

    @Test
    void seatCrudAndInUseCannotDelete() {
        Long s11 = store(T1, 0);
        Long roomId = roomByStore.get(s11);
        SeatSaveReqVO create = new SeatSaveReqVO();
        create.setRoomId(roomId);
        create.setName("靠窗床");
        Long seatId = in(T1, s11, () -> roomService.createSeat(create));
        RoomSeatDO seat = in(T1, s11, () -> seatMapper.selectById(seatId));
        assertEquals(3, seat.getSeatNo());
        assertEquals("靠窗床", seat.getName());
        assertEquals(3, in(T1, s11, () -> roomMapper.selectById(roomId)).getSeatCount());
        // 改名
        SeatSaveReqVO rename = new SeatSaveReqVO();
        rename.setId(seatId);
        rename.setName("3号床");
        inRun(T1, s11, () -> roomService.updateSeat(rename));
        assertEquals("3号床", in(T1, s11, () -> seatMapper.selectById(seatId)).getName());
        // 在用不能删
        BUSY_SEATS.add(seatId);
        assertCode(SEAT_IN_USE.getCode(), () -> inRun(T1, s11, () -> roomService.deleteSeat(seatId)));
        BUSY_SEATS.clear();
        inRun(T1, s11, () -> roomService.deleteSeat(seatId));
        assertEquals(List.of(1, 2), seatNos(T1, s11, roomId));
        assertEquals(2, in(T1, s11, () -> roomMapper.selectById(roomId)).getSeatCount());
        // 删除后再新增，客位号复用（部分唯一索引）
        assertEquals(3, in(T1, s11, () -> seatMapper.selectById(in(T1, s11, () -> roomService.createSeat(create)))).getSeatNo());
    }

    @Test
    void seatsOfOtherStoreOrBrandAreInvisible() {
        Long s11 = store(T1, 0);
        Long s12 = store(T1, 1);
        Long seatOfS11 = seatId(T1, s11, roomByStore.get(s11), 1);
        // 列表只含本店
        assertEquals(2, in(T1, s11, () -> roomService.getSeatList(null)).size());
        assertTrue(in(T1, s12, () -> roomService.getSeatList(roomByStore.get(s11))).isEmpty());
        assertTrue(in(T2, s11, () -> roomService.getSeatList(null)).isEmpty());
        // 别的门店 / 别的品牌：改不到、删不到、在别人的包房上加不了
        SeatSaveReqVO rename = new SeatSaveReqVO();
        rename.setId(seatOfS11);
        rename.setName("x");
        assertCode(SEAT_NOT_EXISTS.getCode(), () -> inRun(T1, s12, () -> roomService.updateSeat(rename)));
        assertCode(SEAT_NOT_EXISTS.getCode(), () -> inRun(T1, s12, () -> roomService.deleteSeat(seatOfS11)));
        assertCode(SEAT_NOT_EXISTS.getCode(), () -> inRun(T2, store(T2, 0), () -> roomService.deleteSeat(seatOfS11)));
        SeatSaveReqVO create = new SeatSaveReqVO();
        create.setRoomId(roomByStore.get(s11));
        assertCode(ROOM_NOT_EXISTS.getCode(), () -> inRun(T1, s12, () -> roomService.createSeat(create)));
        RoomSaveReqVO update = room(floorByStore.get(s11), "V308", 5);
        update.setId(roomByStore.get(s11));
        assertCode(ROOM_NOT_EXISTS.getCode(), () -> inRun(T2, s11, () -> roomService.updateRoom(update)));
        assertEquals(List.of(1, 2), seatNos(T1, s11, roomByStore.get(s11)));
        assertEquals("1号床", in(T1, s11, () -> seatMapper.selectById(seatOfS11)).getName());
    }

    // ==================== 批量新增 ====================

    @Test
    void batchCreateIsAllOrNothing() {
        Long s11 = store(T1, 0);
        Long floorId = floorByStore.get(s11);
        List<Long> ids = in(T1, s11, () -> roomService.batchCreateRooms(List.of(
                room(floorId, "V301", 1), room(floorId, "V302", null), room(floorId, "V303", 0))));
        assertEquals(3, ids.size());
        assertEquals(4, in(T1, s11, () -> roomService.getRoomList(null)).size());
        assertEquals(List.of(1, 2), seatNos(T1, s11, ids.get(1))); // SPA 默认 2 个客位
        // 与已有房号冲突：整体失败，一间都不建
        assertCode(ROOM_NO_DUPLICATE.getCode(), () -> inRun(T1, s11, () -> roomService.batchCreateRooms(List.of(
                room(floorId, "V304", 1), room(floorId, "V308", 1)))));
        // 本批内部重复：整体失败
        assertCode(ROOM_NO_DUPLICATE.getCode(), () -> inRun(T1, s11, () -> roomService.batchCreateRooms(List.of(
                room(floorId, "V305", 1), room(floorId, "V305", 1)))));
        assertEquals(4, in(T1, s11, () -> roomService.getRoomList(null)).size());
        // 楼层属于别的门店：失败
        assertCode(FLOOR_NOT_EXISTS.getCode(), () -> inRun(T1, store(T1, 1), () -> roomService.batchCreateRooms(List.of(
                room(floorId, "V306", 1)))));
        assertCode(FLOOR_NOT_EXISTS.getCode(), () -> inRun(T2, store(T2, 0), () -> roomService.batchCreateRooms(List.of(
                room(floorId, "V306", 1)))));
        // 别的门店房号相同不冲突
        assertEquals(1, in(T1, store(T1, 1), () -> roomService.batchCreateRooms(List.of(
                room(floorByStore.get(store(T1, 1)), "V301", 1)))).size());
        // 数量上限
        assertCode(ROOM_BATCH_SIZE_INVALID.getCode(), () -> inRun(T1, s11, () -> roomService.batchCreateRooms(List.of())));
    }

    // ==================== 品牌门店列表 ====================

    @Test
    void brandStoreListOnlyAccessibleStoresOfCurrentBrand() {
        Long s11 = store(T1, 0);
        Long s12 = store(T1, 1);
        inRun(T1, s11, () -> roomService.batchCreateRooms(List.of(room(floorByStore.get(s11), "V309", 3))));
        List<StoreBrandRespVO> all = TenantUtils.execute(T1, () -> storeService.getBrandStoreList(List.of(s11, s12), null, null, null));
        assertEquals(List.of(s11, s12), all.stream().map(StoreBrandRespVO::getId).toList());
        StoreBrandRespVO a = all.get(0);
        assertEquals("主体1", a.getLegalEntityName());
        assertEquals(2L, a.getRoomCount());
        assertEquals(5L, a.getSeatCount());
        assertEquals(1L, all.get(1).getRoomCount());
        // 只给可访问的一家
        assertEquals(List.of(s12), TenantUtils.execute(T1, () -> storeService.getBrandStoreList(List.of(s12), null, null, null))
                .stream().map(StoreBrandRespVO::getId).toList());
        // 关键字 / 状态筛选
        assertEquals(List.of(s12), TenantUtils.execute(T1, () -> storeService.getBrandStoreList(List.of(s11, s12), "1-2", null, null))
                .stream().map(StoreBrandRespVO::getId).toList());
        assertTrue(TenantUtils.execute(T1, () -> storeService.getBrandStoreList(List.of(s11, s12), null, 1, null)).isEmpty());
        // 别的品牌：即使传入本品牌门店编号也看不到（租户隔离），统计也不会串
        assertTrue(TenantUtils.execute(T2, () -> storeService.getBrandStoreList(List.of(s11, s12), null, null, null)).isEmpty());
        List<StoreBrandRespVO> t2 = TenantUtils.execute(T2, () -> storeService.getBrandStoreList(
                List.of(store(T2, 0), s11), null, null, null));
        assertEquals(List.of(store(T2, 0)), t2.stream().map(StoreBrandRespVO::getId).toList());
        assertEquals(1L, t2.get(0).getRoomCount());
        // 空集合
        assertTrue(TenantUtils.execute(T1, () -> storeService.getBrandStoreList(List.of(), null, null, null)).isEmpty());
    }

    // ==================== 经营主体 ====================

    @Test
    void legalEntityInUseCannotDeleteOnlyDisable() {
        Long e1 = entities.get(T1);
        assertCode(LEGAL_ENTITY_IN_USE.getCode(), () -> TenantUtils.execute(T1, () -> storeService.deleteLegalEntity(e1)));
        TenantUtils.execute(T1, () -> storeService.updateLegalEntityStatus(e1, 1));
        assertEquals(1, TenantUtils.execute(T1, () -> legalEntityMapper.selectById(e1)).getStatus());
        assertCode(LEGAL_ENTITY_STATUS_INVALID.getCode(), () -> TenantUtils.execute(T1, () -> storeService.updateLegalEntityStatus(e1, 9)));
        // 别的品牌：改不到、删不到
        assertCode(LEGAL_ENTITY_NOT_EXISTS.getCode(), () -> TenantUtils.execute(T2, () -> storeService.updateLegalEntityStatus(e1, 0)));
        assertCode(LEGAL_ENTITY_NOT_EXISTS.getCode(), () -> TenantUtils.execute(T2, () -> storeService.deleteLegalEntity(e1)));
        assertEquals(1, TenantUtils.execute(T1, () -> legalEntityMapper.selectById(e1)).getStatus());
        // 没有门店在用的主体可以删
        Long unused = TenantUtils.execute(T1, () -> {
            LegalEntityDO e = new LegalEntityDO();
            e.setName("空主体");
            e.setEntityType(1);
            e.setCountryCode("CN");
            e.setStatus(0);
            legalEntityMapper.insert(e);
            return e.getId();
        });
        TenantUtils.execute(T1, () -> storeService.deleteLegalEntity(unused));
        assertNull(TenantUtils.execute(T1, () -> legalEntityMapper.selectById(unused)));
        // 别的品牌的主体不受影响
        assertNotNull(TenantUtils.execute(T2, () -> legalEntityMapper.selectById(entities.get(T2))));
    }

    // ==================== 工具 ====================

    private List<Integer> seatNos(long tenant, Long storeId, Long roomId) {
        return in(tenant, storeId, () -> roomService.getSeatList(roomId)).stream().map(RoomSeatDO::getSeatNo).toList();
    }

    private Long seatId(long tenant, Long storeId, Long roomId, int seatNo) {
        return in(tenant, storeId, () -> roomService.getSeatList(roomId)).stream()
                .filter(s -> s.getSeatNo() == seatNo).findFirst().orElseThrow().getId();
    }

}
