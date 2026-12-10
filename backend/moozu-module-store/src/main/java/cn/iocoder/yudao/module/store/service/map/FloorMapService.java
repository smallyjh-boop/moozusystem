package cn.iocoder.yudao.module.store.service.map;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.controller.admin.map.vo.FloorMapVOs;
import cn.iocoder.yudao.module.store.dal.dataobject.FloorMapDO;
import cn.iocoder.yudao.module.store.dal.dataobject.FloorMapLocatorDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.dal.mysql.FloorMapLocatorMapper;
import cn.iocoder.yudao.module.store.dal.mysql.FloorMapMapper;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreFloorMapper;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;

/**
 * 楼层地图：草稿 / 已发布两态（架构方案 10.2）。门店级，必须在门店上下文中调用。
 *
 * <ul>
 *     <li>草稿：每层一行，保存时校验元素结构（类型、形状、坐标在画布内、编号唯一），带修订号乐观锁</li>
 *     <li>发布：校验每个 ROOM 元素的 roomId 存在、属于本门店本楼层、同一包房不重复；版本号 +1，
 *     同时生成员工版与顾客版两份 JSON；历史版本保留（只追加）</li>
 *     <li>定位码：电梯口、楼梯口二维码（带朝向），随发布写进两版 JSON</li>
 * </ul>
 */
@Service
public class FloorMapService {

    static final TypeReference<List<FloorMapElement>> ELEMENTS_TYPE = new TypeReference<>() {
    };

    @Resource
    private FloorMapMapper floorMapMapper;
    @Resource
    private FloorMapLocatorMapper locatorMapper;
    @Resource
    private StoreFloorMapper floorMapper;
    @Resource
    private RoomMapper roomMapper;

    private Clock clock = Clock.systemUTC();

    // ==================== 查询 ====================

    public List<FloorMapVOs.FloorSummary> listFloors() {
        List<StoreFloorDO> floors = floorMapper.selectListOrdered();
        Map<Long, Long> roomCount = roomMapper.selectList().stream()
                .collect(Collectors.groupingBy(RoomDO::getFloorId, Collectors.counting()));
        Map<Long, FloorMapDO> drafts = floorMapMapper.selectDraftHeads().stream()
                .collect(Collectors.toMap(FloorMapDO::getFloorId, Function.identity(), (a, b) -> a));
        Map<Long, FloorMapDO> published = latestPublishedHeads();
        List<FloorMapVOs.FloorSummary> result = new ArrayList<>();
        for (StoreFloorDO floor : floors) {
            FloorMapVOs.FloorSummary s = new FloorMapVOs.FloorSummary();
            s.setFloorId(floor.getId());
            s.setFloorNo(floor.getFloorNo());
            s.setFloorName(floor.getName());
            s.setRoomCount(roomCount.getOrDefault(floor.getId(), 0L).intValue());
            FloorMapDO draft = drafts.get(floor.getId());
            s.setHasDraft(draft != null);
            if (draft != null) {
                s.setDraftRevision(draft.getRevision());
                s.setDraftBaseVersion(draft.getVersion());
            }
            FloorMapDO pub = published.get(floor.getId());
            if (pub != null) {
                s.setPublishedVersion(pub.getVersion());
                s.setPublishedAtUtc(pub.getPublishedAtUtc());
            }
            result.add(s);
        }
        return result;
    }

    public FloorMapVOs.DraftResp getDraft(Long floorId) {
        FloorMapDO draft = floorMapMapper.selectDraft(floorId);
        if (draft == null) {
            return null;
        }
        FloorMapVOs.DraftResp resp = new FloorMapVOs.DraftResp();
        resp.setId(draft.getId());
        resp.setFloorId(draft.getFloorId());
        resp.setVersion(draft.getVersion());
        resp.setRevision(draft.getRevision());
        resp.setCanvasWidth(draft.getCanvasWidth());
        resp.setCanvasHeight(draft.getCanvasHeight());
        resp.setBackgroundUrl(draft.getBackgroundUrl());
        resp.setElements(parseElements(draft.getElements()));
        resp.setUpdateTime(draft.getUpdateTime());
        return resp;
    }

    /** 最新已发布版（员工版或顾客版） */
    public PublishedFloorMap getPublished(Long floorId, String audience) {
        FloorMapDO pub = floorMapMapper.selectLatestPublished(floorId);
        if (pub == null) {
            throw exception(FLOOR_MAP_NOT_PUBLISHED);
        }
        return JsonUtils.parseObject(audienceJson(pub, audience), PublishedFloorMap.class);
    }

    /** 门店所有楼层的最新已发布版 */
    public List<PublishedFloorMap> listPublished(String audience) {
        List<PublishedFloorMap> result = new ArrayList<>();
        Map<Long, FloorMapDO> heads = latestPublishedHeads();
        for (StoreFloorDO floor : floorMapper.selectListOrdered()) {
            FloorMapDO head = heads.get(floor.getId());
            if (head != null) {
                FloorMapDO pub = floorMapMapper.selectById(head.getId());
                result.add(JsonUtils.parseObject(audienceJson(pub, audience), PublishedFloorMap.class));
            }
        }
        return result;
    }

    // ==================== 草稿 ====================

    /** 保存草稿，返回新的修订号 */
    @Transactional(rollbackFor = Exception.class)
    public int saveDraft(FloorMapVOs.SaveDraftReq req) {
        validateFloor(req.getFloorId());
        validateElements(req.getCanvasWidth(), req.getCanvasHeight(), req.getElements());
        String json = JsonUtils.toJsonString(req.getElements());
        FloorMapDO draft = floorMapMapper.selectDraft(req.getFloorId());
        if (draft == null) {
            FloorMapDO latest = floorMapMapper.selectLatestPublished(req.getFloorId());
            draft = new FloorMapDO();
            draft.setFloorId(req.getFloorId());
            draft.setStatus(FloorMapDO.STATUS_DRAFT);
            draft.setVersion(latest != null ? latest.getVersion() : 0);
            draft.setRevision(1);
            draft.setCanvasWidth(req.getCanvasWidth());
            draft.setCanvasHeight(req.getCanvasHeight());
            draft.setBackgroundUrl(StrUtil.emptyToNull(req.getBackgroundUrl()));
            draft.setElements(json);
            try {
                floorMapMapper.insert(draft);
            } catch (DuplicateKeyException e) {
                throw exception(FLOOR_MAP_DRAFT_STALE, "?");
            }
            return 1;
        }
        int current = draft.getRevision();
        if (req.getRevision() != null && req.getRevision() != current) {
            throw exception(FLOOR_MAP_DRAFT_STALE, current);
        }
        FloorMapDO update = new FloorMapDO();
        update.setId(draft.getId());
        update.setRevision(current + 1);
        update.setCanvasWidth(req.getCanvasWidth());
        update.setCanvasHeight(req.getCanvasHeight());
        update.setBackgroundUrl(StrUtil.emptyToNull(req.getBackgroundUrl()));
        update.setElements(json);
        if (floorMapMapper.updateDraftIfRevision(update, current) != 1) {
            throw exception(FLOOR_MAP_DRAFT_STALE, current);
        }
        return current + 1;
    }

    /**
     * 按楼层与包房自动生成方格草稿。floorId 为空则为所有楼层生成；已有草稿且不覆盖时报错（整体回滚）。
     *
     * @return 生成了草稿的楼层
     */
    @Transactional(rollbackFor = Exception.class)
    public List<Long> generateDraft(Long floorId, boolean overwrite) {
        List<StoreFloorDO> floors = floorMapper.selectListOrdered();
        if (floorId != null) {
            validateFloor(floorId);
        }
        StoreFloorDO ground = floors.stream()
                .min(Comparator.comparing((StoreFloorDO f) -> f.getFloorNo() <= 0 ? Integer.MAX_VALUE : f.getFloorNo()))
                .orElse(null);
        List<Long> generated = new ArrayList<>();
        for (StoreFloorDO floor : floors) {
            if (floorId != null && !floorId.equals(floor.getId())) {
                continue;
            }
            FloorMapDO existing = floorMapMapper.selectDraft(floor.getId());
            if (existing != null && !overwrite) {
                throw exception(FLOOR_MAP_DRAFT_EXISTS, floor.getName());
            }
            FloorMapGridGenerator.Result grid = FloorMapGridGenerator.generate(floor,
                    roomMapper.selectListByFloor(floor.getId()), ground != null && ground.getId().equals(floor.getId()));
            FloorMapVOs.SaveDraftReq req = new FloorMapVOs.SaveDraftReq();
            req.setFloorId(floor.getId());
            req.setCanvasWidth(grid.canvasWidth());
            req.setCanvasHeight(grid.canvasHeight());
            req.setElements(grid.elements());
            if (existing != null) {
                req.setBackgroundUrl(existing.getBackgroundUrl());
            }
            saveDraft(req);
            generated.add(floor.getId());
        }
        return generated;
    }

    // ==================== 发布 ====================

    @Transactional(rollbackFor = Exception.class)
    public FloorMapVOs.PublishResp publish(Long floorId) {
        StoreFloorDO floor = validateFloor(floorId);
        FloorMapDO draft = floorMapMapper.selectDraft(floorId);
        if (draft == null) {
            throw exception(FLOOR_MAP_DRAFT_NOT_EXISTS);
        }
        List<FloorMapElement> elements = parseElements(draft.getElements());
        validateElements(draft.getCanvasWidth(), draft.getCanvasHeight(), elements);
        Map<Long, RoomDO> rooms = validateRooms(floorId, elements);

        FloorMapVOs.PublishResp resp = new FloorMapVOs.PublishResp();
        resp.setFloorId(floorId);
        for (RoomDO room : roomMapper.selectListByFloor(floorId)) {
            if (!rooms.containsKey(room.getId())) {
                resp.getWarnings().add("包房 " + room.getRoomNo() + " 没有放到地图上");
            }
        }

        FloorMapDO latest = floorMapMapper.selectLatestPublished(floorId);
        int version = (latest != null ? latest.getVersion() : 0) + 1;
        LocalDateTime nowUtc = LocalDateTime.now(clock);
        List<FloorMapLocatorDO> locators = locatorMapper.selectListByFloor(floorId).stream()
                .filter(l -> l.getStatus() == null || l.getStatus() == 0).toList();
        PublishedFloorMap staff = buildPublished(PublishedFloorMap.AUDIENCE_STAFF, floor, draft, version, nowUtc,
                elements, rooms, locators);
        PublishedFloorMap customer = buildPublished(PublishedFloorMap.AUDIENCE_CUSTOMER, floor, draft, version, nowUtc,
                elements, rooms, locators);

        FloorMapDO pub = new FloorMapDO();
        pub.setFloorId(floorId);
        pub.setStatus(FloorMapDO.STATUS_PUBLISHED);
        pub.setVersion(version);
        pub.setRevision(draft.getRevision());
        pub.setCanvasWidth(draft.getCanvasWidth());
        pub.setCanvasHeight(draft.getCanvasHeight());
        pub.setBackgroundUrl(draft.getBackgroundUrl());
        pub.setElements(draft.getElements());
        pub.setStaffJson(JsonUtils.toJsonString(staff));
        pub.setCustomerJson(JsonUtils.toJsonString(customer));
        pub.setPublishedAtUtc(nowUtc);
        try {
            floorMapMapper.insert(pub);
        } catch (DuplicateKeyException e) {
            // 唯一索引 (tenant_id, store_id, floor_id, version) WHERE status = 'PUBLISHED'：并发发布只有一个成功
            throw exception(FLOOR_MAP_PUBLISH_CONFLICT);
        }
        FloorMapDO draftUpdate = new FloorMapDO();
        draftUpdate.setId(draft.getId());
        draftUpdate.setVersion(version);
        floorMapMapper.updateById(draftUpdate);
        resp.setVersion(version);
        return resp;
    }

    static PublishedFloorMap buildPublished(String audience, StoreFloorDO floor, FloorMapDO draft, int version,
                                            LocalDateTime publishedAtUtc, List<FloorMapElement> elements,
                                            Map<Long, RoomDO> rooms, List<FloorMapLocatorDO> locators) {
        boolean staff = PublishedFloorMap.AUDIENCE_STAFF.equals(audience);
        PublishedFloorMap map = new PublishedFloorMap();
        map.setAudience(audience);
        map.setStoreId(String.valueOf(StoreContextHolder.getRequiredStoreId()));
        map.setFloorId(String.valueOf(floor.getId()));
        map.setFloorNo(floor.getFloorNo());
        map.setFloorName(floor.getName());
        map.setVersion(version);
        map.setPublishedAt(publishedAtUtc.toInstant(ZoneOffset.UTC).toEpochMilli());
        PublishedFloorMap.Canvas canvas = new PublishedFloorMap.Canvas();
        canvas.setWidth(draft.getCanvasWidth());
        canvas.setHeight(draft.getCanvasHeight());
        canvas.setBackgroundUrl(draft.getBackgroundUrl());
        map.setCanvas(canvas);
        for (FloorMapElement e : elements) {
            if (!staff && e.staffOnly()) {
                continue; // 顾客版去掉员工通道等仅员工元素
            }
            PublishedFloorMap.Element pe = new PublishedFloorMap.Element();
            pe.setId(e.getId());
            pe.setType(e.getType());
            pe.setShape(e.getShape());
            pe.setX(e.getX());
            pe.setY(e.getY());
            pe.setWidth(e.getWidth());
            pe.setHeight(e.getHeight());
            pe.setRotation(e.getRotation());
            pe.setPoints(e.getPoints());
            pe.setLabel(e.getLabel());
            if (e.isRoom()) {
                RoomDO room = rooms.get(e.getRoomId());
                pe.setRoomId(String.valueOf(room.getId()));
                pe.setRoomNo(room.getRoomNo());
                pe.setRoomName(room.getName());
                pe.setGuide(e.getGuide());
                if (staff) {
                    pe.setRoomType(room.getRoomType());
                    pe.setSeatCount(room.getSeatCount());
                    pe.setAreaId(room.getAreaId() != null ? String.valueOf(room.getAreaId()) : null);
                }
            }
            if (staff) {
                pe.setStaffOnly(e.staffOnly());
                pe.setStaffNote(e.getStaffNote());
            }
            map.getElements().add(pe);
        }
        for (FloorMapLocatorDO l : locators) {
            PublishedFloorMap.Locator pl = new PublishedFloorMap.Locator();
            pl.setCode(l.getCode());
            pl.setName(l.getName());
            pl.setX(l.getX());
            pl.setY(l.getY());
            pl.setHeadingDeg(l.getHeadingDeg());
            map.getLocators().add(pl);
        }
        return map;
    }

    // ==================== 定位码 ====================

    public List<FloorMapLocatorDO> listLocators(Long floorId) {
        return locatorMapper.selectListByFloor(floorId);
    }

    public Long saveLocator(FloorMapVOs.LocatorSaveReq req) {
        validateFloor(req.getFloorId());
        FloorMapLocatorDO sameCode = locatorMapper.selectByCode(req.getCode());
        if (sameCode != null && !sameCode.getId().equals(req.getId())) {
            throw exception(FLOOR_MAP_LOCATOR_CODE_DUPLICATE, req.getCode());
        }
        FloorMapLocatorDO o = new FloorMapLocatorDO();
        o.setCode(req.getCode());
        o.setName(req.getName());
        o.setFloorId(req.getFloorId());
        o.setX(req.getX());
        o.setY(req.getY());
        o.setHeadingDeg(req.getHeadingDeg());
        o.setStatus(req.getStatus() == null ? 0 : req.getStatus());
        try {
            if (req.getId() == null) {
                locatorMapper.insert(o);
            } else {
                if (locatorMapper.selectById(req.getId()) == null) {
                    throw exception(FLOOR_MAP_LOCATOR_NOT_EXISTS, req.getId());
                }
                o.setId(req.getId());
                locatorMapper.updateById(o);
            }
        } catch (DuplicateKeyException e) {
            throw exception(FLOOR_MAP_LOCATOR_CODE_DUPLICATE, req.getCode());
        }
        return o.getId();
    }

    public void deleteLocator(Long id) {
        if (locatorMapper.selectById(id) == null) {
            throw exception(FLOOR_MAP_LOCATOR_NOT_EXISTS, id);
        }
        locatorMapper.deleteById(id);
    }

    /** 扫定位码：返回定位码与所在楼层的顾客版地图（"你在这里"） */
    public Map<String, Object> resolveLocator(String code) {
        FloorMapLocatorDO locator = locatorMapper.selectByCode(code);
        if (locator == null || (locator.getStatus() != null && locator.getStatus() != 0)) {
            throw exception(FLOOR_MAP_LOCATOR_NOT_EXISTS, code);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("locator", locator);
        result.put("map", getPublished(locator.getFloorId(), PublishedFloorMap.AUDIENCE_CUSTOMER));
        return result;
    }

    // ==================== 校验 ====================

    /** 写地图 / 定位码前锁楼层行：与删除楼层（同样锁楼层行，再清草稿、标记已发布版失效）串行 */
    private StoreFloorDO validateFloor(Long floorId) {
        StoreFloorDO floor = floorId == null ? null : floorMapper.selectByIdForUpdate(floorId);
        if (floor == null) {
            throw exception(FLOOR_NOT_EXISTS);
        }
        return floor;
    }

    /** 结构校验（保存草稿、发布时都做） */
    static void validateElements(int canvasWidth, int canvasHeight, List<FloorMapElement> elements) {
        if (elements == null) {
            throw exception(FLOOR_MAP_ELEMENT_INVALID, "elements 不能为空");
        }
        if (elements.size() > 2000) {
            throw exception(FLOOR_MAP_ELEMENT_INVALID, "单张地图最多 2000 个元素");
        }
        Set<String> ids = new HashSet<>();
        for (FloorMapElement e : elements) {
            if (e == null || StrUtil.isBlank(e.getId()) || e.getId().length() > 64) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, "元素编号不能为空且不超过 64 个字符");
            }
            String id = e.getId();
            if (!ids.add(id)) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, "元素编号重复：" + id);
            }
            if (!FloorMapElement.TYPES.contains(e.getType())) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的类型不合法：" + e.getType());
            }
            if (e.getShape() == null) {
                e.setShape(FloorMapElement.SHAPE_RECT);
            }
            if (e.getX() == null || e.getY() == null || e.getX() < 0 || e.getY() < 0
                    || e.getX() > canvasWidth || e.getY() > canvasHeight) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的坐标超出画布");
            }
            if (FloorMapElement.SHAPE_RECT.equals(e.getShape())) {
                if (e.getWidth() == null || e.getHeight() == null || e.getWidth() <= 0 || e.getHeight() <= 0
                        || e.getWidth() > canvasWidth || e.getHeight() > canvasHeight) {
                    throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的宽高不合法");
                }
                e.setPoints(null);
            } else if (FloorMapElement.SHAPE_POLYGON.equals(e.getShape())) {
                List<Integer> p = e.getPoints();
                if (p == null || p.size() < 6 || p.size() > 400 || p.size() % 2 != 0 || p.stream().anyMatch(Objects::isNull)) {
                    throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的多边形顶点不合法（至少 3 个点，最多 200 个点）");
                }
            } else {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的形状不合法：" + e.getShape());
            }
            if (e.getRotation() != null && (e.getRotation() < -360 || e.getRotation() > 360)) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的旋转角度不合法");
            }
            if (e.getLabel() != null && e.getLabel().length() > 64) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的文字超过 64 个字符");
            }
            if (e.getGuide() != null && e.getGuide().length() > 500) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的文字指引超过 500 个字符");
            }
            if (e.getStaffNote() != null && e.getStaffNote().length() > 255) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 的员工备注超过 255 个字符");
            }
            if (!e.isRoom() && (e.getRoomId() != null || e.getGuide() != null)) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, id + " 不是包房，不能关联包房或文字指引");
            }
        }
    }

    /** 发布校验：ROOM 元素必须关联本门店本楼层存在的包房，且同一包房不重复出现 */
    private Map<Long, RoomDO> validateRooms(Long floorId, List<FloorMapElement> elements) {
        List<FloorMapElement> roomElements = elements.stream().filter(FloorMapElement::isRoom).toList();
        Set<Long> seen = new HashSet<>();
        for (FloorMapElement e : roomElements) {
            if (e.getRoomId() == null) {
                throw exception(FLOOR_MAP_ELEMENT_INVALID, "包房元素 " + e.getId() + " 没有关联包房");
            }
            if (!seen.add(e.getRoomId())) {
                throw exception(FLOOR_MAP_ROOM_DUPLICATE, e.getRoomId());
            }
        }
        // 门店拦截器自动加 store_id 条件：别的门店（或别的租户）的包房查不到，视为不存在
        Map<Long, RoomDO> rooms = seen.isEmpty() ? new HashMap<>() : roomMapper.selectByIds(seen).stream()
                .collect(Collectors.toMap(RoomDO::getId, Function.identity()));
        for (FloorMapElement e : roomElements) {
            RoomDO room = rooms.get(e.getRoomId());
            if (room == null) {
                throw exception(FLOOR_MAP_ROOM_INVALID, e.getId(), e.getRoomId());
            }
            if (!Objects.equals(room.getFloorId(), floorId)) {
                throw exception(FLOOR_MAP_ROOM_FLOOR_MISMATCH, room.getRoomNo());
            }
        }
        return rooms;
    }

    // ==================== 内部 ====================

    private Map<Long, FloorMapDO> latestPublishedHeads() {
        Map<Long, FloorMapDO> latest = new HashMap<>();
        for (FloorMapDO head : floorMapMapper.selectPublishedHeads()) {
            latest.merge(head.getFloorId(), head, (a, b) -> a.getVersion() >= b.getVersion() ? a : b);
        }
        return latest;
    }

    private static String audienceJson(FloorMapDO pub, String audience) {
        return PublishedFloorMap.AUDIENCE_CUSTOMER.equals(audience) ? pub.getCustomerJson() : pub.getStaffJson();
    }

    static List<FloorMapElement> parseElements(String json) {
        if (StrUtil.isBlank(json)) {
            return new ArrayList<>();
        }
        return JsonUtils.parseObject(json, ELEMENTS_TYPE);
    }

    /** 测试用：固定时钟 */
    void setClock(Clock clock) {
        this.clock = clock;
    }

}
