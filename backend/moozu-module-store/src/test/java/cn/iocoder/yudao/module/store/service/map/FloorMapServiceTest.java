package cn.iocoder.yudao.module.store.service.map;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.store.controller.admin.map.vo.FloorMapVOs;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreFloorMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.isolation.IsolationDbTestConfiguration;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.context.annotation.Import;

import java.time.LocalTime;
import java.util.*;
import java.util.function.Supplier;

import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 楼层地图服务（H2，带真实租户 / 门店拦截器）：方格草稿生成、草稿乐观锁、发布校验（非法 / 其他门店 / 其他楼层 / 重复包房）、
 * 版本号递增、员工版与顾客版差异、定位码。
 */
@Import({IsolationDbTestConfiguration.class, FloorMapService.class})
class FloorMapServiceTest extends BaseDbUnitTest {

    static final long TENANT = 1L;

    @Resource
    private FloorMapService service;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private StoreFloorMapper floorMapper;
    @Resource
    private RoomMapper roomMapper;

    private long storeA;
    private long storeB;
    private long floor1;
    private long floor3;
    private final Map<String, Long> roomIds = new HashMap<>();
    private long otherStoreRoom;

    @BeforeEach
    void seed() {
        TenantUtils.execute(TENANT, () -> {
            storeA = newStore("A");
            storeB = newStore("B");
            StoreUtils.execute(storeA, () -> {
                floor1 = newFloor(1, 0);
                floor3 = newFloor(3, 1);
                for (String no : List.of("V101", "V102")) {
                    roomIds.put(no, newRoom(floor1, no, "KTV_SMALL"));
                }
                for (String no : List.of("V301", "V302", "V303")) {
                    roomIds.put(no, newRoom(floor3, no, no.equals("V303") ? "SPA" : "KTV_VIP"));
                }
            });
            StoreUtils.execute(storeB, () -> {
                long f = newFloor(3, 0);
                otherStoreRoom = newRoom(f, "V301", "KTV_VIP");
            });
        });
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private <R> R inA(Supplier<R> fn) {
        return TenantUtils.execute(TENANT, () -> StoreUtils.execute(storeA, fn));
    }

    private void inA(Runnable fn) {
        inA(() -> {
            fn.run();
            return null;
        });
    }

    private static void assertError(ErrorCode code, Executable fn) {
        ServiceException e = assertThrows(ServiceException.class, fn);
        assertEquals(code.getCode(), e.getCode(), e.getMessage());
    }

    @Test
    void generatePublishAndAudienceDifference() {
        List<Long> generated = inA(() -> service.generateDraft(null, false));
        assertEquals(List.of(floor1, floor3), generated);
        // 已有草稿不覆盖时报错
        assertError(FLOOR_MAP_DRAFT_EXISTS, () -> inA(() -> service.generateDraft(floor3, false)));

        FloorMapVOs.DraftResp draft = inA(() -> service.getDraft(floor3));
        List<FloorMapElement> rooms = draft.getElements().stream().filter(FloorMapElement::isRoom).toList();
        assertEquals(3, rooms.size());
        assertTrue(rooms.stream().allMatch(e -> e.getGuide() != null && e.getGuide().startsWith("3F：")));
        assertTrue(draft.getElements().stream().noneMatch(e -> e.getType().equals("FRONT_DESK")), "前台只在首层");
        assertTrue(inA(() -> service.getDraft(floor1)).getElements().stream().anyMatch(e -> e.getType().equals("FRONT_DESK")));

        // 编辑：加一条员工通道、给包房写员工备注、改文字指引
        List<FloorMapElement> elements = new ArrayList<>(draft.getElements());
        FloorMapElement staffPassage = new FloorMapElement();
        staffPassage.setId("staff-passage");
        staffPassage.setType("CORRIDOR");
        staffPassage.setX(0);
        staffPassage.setY(0);
        staffPassage.setWidth(30);
        staffPassage.setHeight(200);
        staffPassage.setLabel("员工通道");
        staffPassage.setStaffOnly(true);
        elements.add(staffPassage);
        FloorMapElement v301 = elements.stream().filter(e -> roomIds.get("V301").equals(e.getRoomId())).findFirst().orElseThrow();
        v301.setStaffNote("音响遥控器在吧台");
        v301.setGuide("出 3 楼电梯右转第 1 间");
        int revision = inA(() -> service.saveDraft(saveReq(floor3, draft.getRevision(), draft, elements)));
        assertEquals(draft.getRevision() + 1, revision);
        // 旧修订号再保存被拒（乐观锁）
        assertError(FLOOR_MAP_DRAFT_STALE, () -> inA(() -> service.saveDraft(saveReq(floor3, draft.getRevision(), draft, elements))));

        inA(() -> service.saveLocator(locator("3F-LIFT", floor3)));

        FloorMapVOs.PublishResp published = inA(() -> service.publish(floor3));
        assertEquals(1, published.getVersion());
        assertTrue(published.getWarnings().isEmpty(), published.getWarnings().toString());

        PublishedFloorMap staff = inA(() -> service.getPublished(floor3, PublishedFloorMap.AUDIENCE_STAFF));
        PublishedFloorMap customer = inA(() -> service.getPublished(floor3, PublishedFloorMap.AUDIENCE_CUSTOMER));
        assertEquals("STAFF", staff.getAudience());
        assertEquals("CUSTOMER", customer.getAudience());
        assertEquals(1, staff.getVersion());
        assertEquals(staff.getElements().size() - 1, customer.getElements().size(), "顾客版去掉员工通道");
        assertTrue(customer.getElements().stream().noneMatch(e -> e.getId().equals("staff-passage")));
        PublishedFloorMap.Element staffRoom = staff.getElements().stream().filter(e -> "V301".equals(e.getRoomNo())).findFirst().orElseThrow();
        PublishedFloorMap.Element customerRoom = customer.getElements().stream().filter(e -> "V301".equals(e.getRoomNo())).findFirst().orElseThrow();
        assertEquals("音响遥控器在吧台", staffRoom.getStaffNote());
        assertEquals("KTV_VIP", staffRoom.getRoomType());
        assertNull(customerRoom.getStaffNote());
        assertNull(customerRoom.getRoomType());
        assertNull(customerRoom.getSeatCount());
        assertEquals("出 3 楼电梯右转第 1 间", customerRoom.getGuide());
        assertEquals(String.valueOf(roomIds.get("V301")), customerRoom.getRoomId());
        assertEquals(List.of("3F-LIFT"), customer.getLocators().stream().map(PublishedFloorMap.Locator::getCode).toList());

        // 再发布版本号 +1；草稿记录基于的版本
        assertEquals(2, inA(() -> service.publish(floor3)).getVersion());
        assertEquals(2, inA(() -> service.getDraft(floor3)).getVersion());
        FloorMapVOs.FloorSummary summary = inA(() -> service.listFloors()).stream()
                .filter(s -> s.getFloorId().equals(floor3)).findFirst().orElseThrow();
        assertEquals(2, summary.getPublishedVersion());
        assertEquals(3, summary.getRoomCount());
        assertEquals(1, inA(() -> service.listPublished(PublishedFloorMap.AUDIENCE_CUSTOMER)).size(), "只有 3F 发布过");

        // 扫定位码
        Map<String, Object> resolved = inA(() -> service.resolveLocator("3F-LIFT"));
        assertEquals(2, ((PublishedFloorMap) resolved.get("map")).getVersion());
        assertError(FLOOR_MAP_LOCATOR_NOT_EXISTS, () -> inA(() -> service.resolveLocator("NOPE")));
    }

    @Test
    void publishRejectsInvalidRooms() {
        inA(() -> service.generateDraft(floor3, false));
        FloorMapVOs.DraftResp draft = inA(() -> service.getDraft(floor3));

        // 不存在的包房
        assertPublishRejected(draft, e -> e.setRoomId(123456789L), FLOOR_MAP_ROOM_INVALID);
        // 其他门店的包房（同一租户）
        assertPublishRejected(draft, e -> e.setRoomId(otherStoreRoom), FLOOR_MAP_ROOM_INVALID);
        // 其他楼层的包房
        assertPublishRejected(draft, e -> e.setRoomId(roomIds.get("V101")), FLOOR_MAP_ROOM_FLOOR_MISMATCH);
        // 同一包房出现两次
        assertPublishRejected(draft, e -> e.setRoomId(roomIds.get("V302")), FLOOR_MAP_ROOM_DUPLICATE);
        // 包房元素没关联包房
        assertPublishRejected(draft, e -> e.setRoomId(null), FLOOR_MAP_ELEMENT_INVALID);
        assertNull(inA(() -> service.listFloors()).stream().filter(s -> s.getFloorId().equals(floor3))
                .findFirst().orElseThrow().getPublishedVersion(), "校验失败不产生发布版本");
        assertError(FLOOR_MAP_NOT_PUBLISHED, () -> inA(() -> service.getPublished(floor3, "STAFF")));

        // 去掉一间包房：可以发布，但给出提示
        List<FloorMapElement> fewer = new ArrayList<>(inA(() -> service.getDraft(floor3)).getElements());
        fewer.removeIf(e -> roomIds.get("V303").equals(e.getRoomId()));
        FloorMapVOs.DraftResp current = inA(() -> service.getDraft(floor3));
        inA(() -> service.saveDraft(saveReq(floor3, null, current, fewer)));
        FloorMapVOs.PublishResp resp = inA(() -> service.publish(floor3));
        assertEquals(1, resp.getVersion());
        assertEquals(List.of("包房 V303 没有放到地图上"), resp.getWarnings());
    }

    @Test
    void saveDraftValidatesStructure() {
        FloorMapVOs.DraftResp empty = new FloorMapVOs.DraftResp();
        empty.setCanvasWidth(400);
        empty.setCanvasHeight(300);
        FloorMapElement e = new FloorMapElement();
        e.setId("x");
        e.setType("SWIMMING_POOL");
        e.setX(1);
        e.setY(1);
        e.setWidth(10);
        e.setHeight(10);
        assertError(FLOOR_MAP_ELEMENT_INVALID, () -> inA(() -> service.saveDraft(saveReq(floor1, null, empty, List.of(e)))));
        e.setType("BAR");
        e.setX(500);
        assertError(FLOOR_MAP_ELEMENT_INVALID, () -> inA(() -> service.saveDraft(saveReq(floor1, null, empty, List.of(e)))));
        e.setX(10);
        e.setRoomId(roomIds.get("V101"));
        assertError(FLOOR_MAP_ELEMENT_INVALID, () -> inA(() -> service.saveDraft(saveReq(floor1, null, empty, List.of(e)))));
        e.setRoomId(null);
        FloorMapElement dup = new FloorMapElement();
        dup.setId("x");
        dup.setType("BAR");
        dup.setShape("POLYGON");
        dup.setX(0);
        dup.setY(0);
        dup.setPoints(List.of(0, 0, 10, 0, 10, 10));
        assertError(FLOOR_MAP_ELEMENT_INVALID, () -> inA(() -> service.saveDraft(saveReq(floor1, null, empty, List.of(e, dup)))));
        dup.setId("y");
        assertEquals(1, inA(() -> service.saveDraft(saveReq(floor1, null, empty, List.of(e, dup)))));
        // 其他门店的楼层不存在
        assertError(FLOOR_NOT_EXISTS, () -> TenantUtils.execute(TENANT, () -> StoreUtils.execute(storeB,
                () -> service.saveDraft(saveReq(floor1, null, empty, List.of(e))))));
    }

    @Test
    void locatorCodeUniquePerStore() {
        inA(() -> service.saveLocator(locator("LIFT", floor1)));
        assertError(FLOOR_MAP_LOCATOR_CODE_DUPLICATE, () -> inA(() -> service.saveLocator(locator("LIFT", floor3))));
        assertEquals(1, inA(() -> service.listLocators(floor1)).size());
        assertEquals(0, inA(() -> service.listLocators(floor3)).size());
    }

    // ========== 工具 ==========

    private interface ElementMutator {
        void mutate(FloorMapElement e);
    }

    /** 改草稿里 V301 那个包房元素后发布，断言被拒，然后恢复草稿 */
    private void assertPublishRejected(FloorMapVOs.DraftResp original, ElementMutator mutator, ErrorCode code) {
        List<FloorMapElement> elements = FloorMapService.parseElements(cn.iocoder.yudao.framework.common.util.json.JsonUtils
                .toJsonString(original.getElements()));
        FloorMapElement v301 = elements.stream().filter(e -> roomIds.get("V301").equals(e.getRoomId())).findFirst().orElseThrow();
        mutator.mutate(v301);
        inA(() -> service.saveDraft(saveReq(floor3, null, original, elements)));
        assertError(code, () -> inA(() -> service.publish(floor3)));
        inA(() -> service.saveDraft(saveReq(floor3, null, original, original.getElements())));
    }

    private static FloorMapVOs.SaveDraftReq saveReq(long floorId, Integer revision, FloorMapVOs.DraftResp draft,
                                                     List<FloorMapElement> elements) {
        FloorMapVOs.SaveDraftReq req = new FloorMapVOs.SaveDraftReq();
        req.setFloorId(floorId);
        req.setRevision(revision);
        req.setCanvasWidth(draft.getCanvasWidth());
        req.setCanvasHeight(draft.getCanvasHeight());
        req.setElements(elements);
        return req;
    }

    private static FloorMapVOs.LocatorSaveReq locator(String code, long floorId) {
        FloorMapVOs.LocatorSaveReq req = new FloorMapVOs.LocatorSaveReq();
        req.setCode(code);
        req.setName("电梯口");
        req.setFloorId(floorId);
        req.setX(60);
        req.setY(60);
        req.setHeadingDeg(90);
        return req;
    }

    private long newStore(String code) {
        StoreDO store = new StoreDO();
        store.setLegalEntityId(1L);
        store.setCode(code);
        store.setName("门店" + code);
        store.setStatus(0);
        store.setCountryCode("CN");
        store.setTimezone("Asia/Shanghai");
        store.setCurrency("CNY");
        store.setLocale("zh-CN");
        store.setBusinessDayCutover(LocalTime.of(6, 0));
        storeMapper.insert(store);
        return store.getId();
    }

    private long newFloor(int floorNo, int sort) {
        StoreFloorDO floor = new StoreFloorDO();
        floor.setFloorNo(floorNo);
        floor.setName(floorNo + "F");
        floor.setSort(sort);
        floorMapper.insert(floor);
        return floor.getId();
    }

    private long newRoom(long floorId, String roomNo, String type) {
        RoomDO room = new RoomDO();
        room.setFloorId(floorId);
        room.setRoomNo(roomNo);
        room.setName(roomNo);
        room.setRoomType(type);
        room.setSeatCount(2);
        room.setStatus(0);
        room.setSort(Integer.parseInt(roomNo.substring(1)));
        roomMapper.insert(room);
        return room.getId();
    }

}
