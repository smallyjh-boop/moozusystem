package cn.iocoder.yudao.module.store.isolation;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.store.dal.dataobject.*;
import cn.iocoder.yudao.module.store.dal.mysql.*;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 跨租户、跨门店交叉测试（H2）：两个租户 × 每个租户两家门店，每张表每家门店一行数据。
 * 覆盖 moozu-module-store 每个 Mapper 的通用 CRUD 和自定义方法：在 A 的上下文里查不到、改不到、删不到 B 的数据；
 * 插入时 tenant_id / store_id 来自上下文而不是实体。
 */
@Import(IsolationDbTestConfiguration.class)
class CrossTenantStoreIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final long STAFF_USER_ID = 100L;

    @Resource
    private LegalEntityMapper legalEntityMapper;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private StoreAreaMapper areaMapper;
    @Resource
    private StoreFloorMapper floorMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private RoomSeatMapper seatMapper;
    @Resource
    private StoreStaffMapper staffMapper;
    @Resource
    private GlobalAccountMapper globalAccountMapper;
    @Resource
    private GlobalAccountWechatMapper wechatMapper;
    @Resource
    private AccountLinkMapper accountLinkMapper;
    @Resource
    private StoreConfigMapper storeConfigMapper;
    @Resource
    private BrandConfigMapper brandConfigMapper;
    @Resource
    private FloorMapMapper floorMapMapper;
    @Resource
    private FloorMapLocatorMapper locatorMapper;
    @Resource
    private DataSource dataSource;

    private JdbcTemplate jdbc;

    /** 门店：tenant → [store1, store2] */
    private final Map<Long, List<Long>> stores = new LinkedHashMap<>();
    /** 表名 → 门店编号 → 该门店的那一行的 id */
    private final Map<String, Map<Long, Long>> rows = new LinkedHashMap<>();
    /** 租户级表 → 租户 → id */
    private final Map<String, Map<Long, Long>> tenantRows = new LinkedHashMap<>();
    private final Map<Long, Long> floorByStore = new HashMap<>();

    /** 门店级 Mapper 的统一描述，用来对每个 Mapper 跑同一套交叉用例 */
    private record StoreLevel<T extends StoreBaseDO>(String table, BaseMapperX<T> mapper, Supplier<T> factory) {
    }

    private List<StoreLevel<? extends StoreBaseDO>> storeLevels;

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        storeLevels = List.of(
                new StoreLevel<>("moozu_store_area", areaMapper, () -> {
                    StoreAreaDO o = new StoreAreaDO();
                    o.setName("A区");
                    o.setSort(0);
                    return o;
                }),
                new StoreLevel<>("moozu_store_floor", floorMapper, () -> {
                    StoreFloorDO o = new StoreFloorDO();
                    o.setFloorNo(new Random().nextInt(1000) + 10);
                    o.setName("F");
                    o.setSort(0);
                    return o;
                }),
                new StoreLevel<>("moozu_room", roomMapper, () -> {
                    RoomDO o = new RoomDO();
                    o.setFloorId(0L);
                    o.setRoomNo("N" + System.nanoTime());
                    o.setName("新房");
                    o.setRoomType("KTV_SMALL");
                    o.setSeatCount(0);
                    o.setStatus(0);
                    o.setSort(0);
                    return o;
                }),
                new StoreLevel<>("moozu_room_seat", seatMapper, () -> {
                    RoomSeatDO o = new RoomSeatDO();
                    o.setRoomId(0L);
                    o.setSeatNo(new Random().nextInt(1000) + 10);
                    o.setName("床");
                    return o;
                }),
                new StoreLevel<>("moozu_store_staff", staffMapper, () -> {
                    StoreStaffDO o = new StoreStaffDO();
                    o.setUserId(System.nanoTime());
                    o.setStaffRole("WAITER");
                    o.setStatus(0);
                    return o;
                }),
                new StoreLevel<>("moozu_config_store", storeConfigMapper, () -> {
                    StoreConfigDO o = new StoreConfigDO();
                    o.setConfigKey("k" + System.nanoTime());
                    o.setConfigValue("v");
                    return o;
                }),
                new StoreLevel<>("moozu_floor_map", floorMapMapper, () -> newFloorMap(0L)),
                new StoreLevel<>("moozu_floor_map_locator", locatorMapper, () -> newLocator("L" + System.nanoTime(), 0L)));

        for (long tenant : List.of(T1, T2)) {
            TenantUtils.execute(tenant, () -> {
                LegalEntityDO entity = new LegalEntityDO();
                entity.setName("主体" + tenant);
                entity.setEntityType(1);
                entity.setCountryCode("CN");
                entity.setStatus(0);
                legalEntityMapper.insert(entity);
                tenantRows.computeIfAbsent("moozu_legal_entity", k -> new HashMap<>()).put(tenant, entity.getId());

                for (int i = 1; i <= 2; i++) {
                    StoreDO store = new StoreDO();
                    store.setLegalEntityId(entity.getId());
                    store.setCode("S" + i); // 两个租户用相同门店编码，验证按租户区分
                    store.setName("门店" + tenant + "-" + i);
                    store.setStatus(0);
                    store.setCountryCode("CN");
                    store.setTimezone("Asia/Shanghai");
                    store.setCurrency("CNY");
                    store.setLocale("zh-CN");
                    store.setBusinessDayCutover(java.time.LocalTime.of(6, 0));
                    storeMapper.insert(store);
                    stores.computeIfAbsent(tenant, k -> new ArrayList<>()).add(store.getId());
                    StoreUtils.execute(store.getId(), () -> seedStore(store.getId()));
                }
            });
        }
    }

    private void seedStore(Long storeId) {
        StoreAreaDO area = new StoreAreaDO();
        area.setName("大厅");
        area.setSort(1);
        areaMapper.insert(area);
        put("moozu_store_area", storeId, area.getId());

        StoreFloorDO floor = new StoreFloorDO();
        floor.setFloorNo(3);
        floor.setName("3F");
        floor.setSort(1);
        floorMapper.insert(floor);
        put("moozu_store_floor", storeId, floor.getId());
        floorByStore.put(storeId, floor.getId());

        RoomDO room = new RoomDO();
        room.setFloorId(floor.getId());
        room.setRoomNo("V308"); // 每家门店都有 V308
        room.setName("V308");
        room.setRoomType("KTV_VIP");
        room.setSeatCount(1);
        room.setStatus(0);
        room.setSort(1);
        roomMapper.insert(room);
        put("moozu_room", storeId, room.getId());

        RoomSeatDO seat = new RoomSeatDO();
        seat.setRoomId(room.getId());
        seat.setSeatNo(1);
        seat.setName("1号床");
        seatMapper.insert(seat);
        put("moozu_room_seat", storeId, seat.getId());

        StoreStaffDO staff = new StoreStaffDO();
        staff.setUserId(STAFF_USER_ID); // 同一员工在每家门店都有任职
        staff.setStaffRole("STORE_MANAGER");
        staff.setStatus(0);
        staffMapper.insert(staff);
        put("moozu_store_staff", storeId, staff.getId());

        StoreConfigDO config = new StoreConfigDO();
        config.setConfigKey("trade.session.cancelGraceMinutes"); // 每家门店都覆盖同一个键
        config.setConfigValue(String.valueOf(storeId % 50));
        storeConfigMapper.insert(config);
        put("moozu_config_store", storeId, config.getId());

        FloorMapDO map = newFloorMap(floor.getId()); // 每家门店的 3F 都有草稿
        floorMapMapper.insert(map);
        put("moozu_floor_map", storeId, map.getId());

        FloorMapLocatorDO locator = newLocator("3F-LIFT", floor.getId()); // 每家门店都有同一个定位码编码
        locatorMapper.insert(locator);
        put("moozu_floor_map_locator", storeId, locator.getId());
    }

    private static FloorMapDO newFloorMap(Long floorId) {
        FloorMapDO o = new FloorMapDO();
        o.setFloorId(floorId);
        o.setStatus(FloorMapDO.STATUS_DRAFT);
        o.setVersion(0);
        o.setRevision(1);
        o.setCanvasWidth(800);
        o.setCanvasHeight(600);
        o.setElements("[]");
        return o;
    }

    private static FloorMapLocatorDO newLocator(String code, Long floorId) {
        FloorMapLocatorDO o = new FloorMapLocatorDO();
        o.setCode(code);
        o.setName("电梯口");
        o.setFloorId(floorId);
        o.setX(10);
        o.setY(10);
        o.setHeadingDeg(90);
        o.setStatus(0);
        return o;
    }

    private void put(String table, Long storeId, Long id) {
        rows.computeIfAbsent(table, k -> new LinkedHashMap<>()).put(storeId, id);
    }

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    // ========== 工具 ==========

    private long s(long tenant, int index) {
        return stores.get(tenant).get(index - 1);
    }

    /** 在 tenant + store 上下文中执行 */
    private <R> R in(long tenant, long store, Supplier<R> supplier) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, supplier));
    }

    private Map<String, Object> raw(String table, Long id) {
        List<Map<String, Object>> list = jdbc.queryForList("SELECT * FROM " + table + " WHERE id = ?", id);
        return list.isEmpty() ? null : list.get(0);
    }

    private static long longOf(Map<String, Object> row, String column) {
        return ((Number) row.get(column)).longValue();
    }

    private static boolean deleted(Map<String, Object> row) {
        Object v = row.get("deleted");
        return v instanceof Boolean b ? b : ((Number) v).intValue() != 0;
    }

    private List<Long> allIds(String table) {
        return new ArrayList<>(rows.get(table).values());
    }

    private static Throwable rootCause(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }

    // ========== 门店级：每个 Mapper 的通用 CRUD ==========

    @Test
    void storeLevelSelectsOnlySeeCurrentTenantAndStore() {
        for (StoreLevel<? extends StoreBaseDO> level : storeLevels) {
            selectCase(level);
        }
    }

    private <T extends StoreBaseDO> void selectCase(StoreLevel<T> level) {
        long own = s(T1, 1);
        Long ownId = rows.get(level.table()).get(own);
        List<T> list = in(T1, own, () -> level.mapper().selectList());
        assertEquals(1, list.size(), level.table());
        assertEquals(ownId, idOf(list.get(0)), level.table());
        assertEquals(own, list.get(0).getStoreId(), level.table());
        assertEquals(T1, list.get(0).getTenantId(), level.table());

        assertEquals(1L, in(T1, own, () -> level.mapper().selectCount()), level.table());
        assertNotNull(in(T1, own, () -> level.mapper().selectById(ownId)), level.table());
        for (Long other : List.of(s(T1, 2), s(T2, 1), s(T2, 2))) {
            Long otherId = rows.get(level.table()).get(other);
            assertNull(in(T1, own, () -> level.mapper().selectById(otherId)), level.table() + " 跨店/跨租户 selectById");
        }
        List<T> byIds = in(T1, own, () -> level.mapper().selectByIds(allIds(level.table())));
        assertEquals(List.of(ownId), byIds.stream().map(CrossTenantStoreIsolationTest::idOf).toList(), level.table());
        List<T> byWrapper = in(T1, own, () -> level.mapper().selectList(
                new QueryWrapper<T>().in("id", allIds(level.table())).or().eq("store_id", s(T2, 1))));
        assertEquals(List.of(ownId), byWrapper.stream().map(CrossTenantStoreIsolationTest::idOf).toList(),
                level.table() + "：手写 store_id 条件 / OR 条件也不能越过上下文");
    }

    @Test
    void storeLevelUpdatesCannotTouchOtherStores() {
        for (StoreLevel<? extends StoreBaseDO> level : storeLevels) {
            updateCase(level);
        }
    }

    private <T extends StoreBaseDO> void updateCase(StoreLevel<T> level) {
        long own = s(T1, 1);
        for (Long other : List.of(s(T1, 2), s(T2, 1))) {
            Long otherId = rows.get(level.table()).get(other);
            Map<String, Object> before = raw(level.table(), otherId);
            T update = level.factory().get();
            setId(update, otherId);
            assertEquals(0, in(T1, own, () -> level.mapper().updateById(update)), level.table() + " 跨店 updateById");
            assertEquals(before, raw(level.table(), otherId), level.table() + " 跨店数据不能被改");
        }
        // 批量 update 只影响本店
        int affected = in(T1, own, () -> level.mapper().update(new UpdateWrapper<T>().set("creator", "hacked")
                .in("id", allIds(level.table()))));
        assertEquals(1, affected, level.table() + " 批量 update");
        for (Map.Entry<Long, Long> e : rows.get(level.table()).entrySet()) {
            Object creator = raw(level.table(), e.getValue()).get("creator");
            assertEquals(e.getKey() == own, "hacked".equals(creator), level.table() + " 门店 " + e.getKey());
        }
        // 改自己的行时，实体上的 storeId 不能把数据挪到别的门店
        Long ownId = rows.get(level.table()).get(own);
        T move = level.factory().get();
        setId(move, ownId);
        move.setStoreId(s(T1, 2));
        assertEquals(1, in(T1, own, () -> level.mapper().updateById(move)));
        assertEquals(own, longOf(raw(level.table(), ownId), "store_id"), level.table() + " updateById 不能改 store_id");
    }

    @Test
    void storeLevelDeletesCannotTouchOtherStores() {
        for (StoreLevel<? extends StoreBaseDO> level : storeLevels) {
            deleteCase(level);
        }
    }

    private <T extends StoreBaseDO> void deleteCase(StoreLevel<T> level) {
        long own = s(T1, 1);
        for (Long other : List.of(s(T1, 2), s(T2, 1))) {
            Long otherId = rows.get(level.table()).get(other);
            assertEquals(0, in(T1, own, () -> level.mapper().deleteById(otherId)), level.table() + " 跨店 deleteById");
            assertFalse(deleted(raw(level.table(), otherId)), level.table());
        }
        int affected = in(T1, own, () -> level.mapper().delete(new QueryWrapper<T>().in("id", allIds(level.table()))));
        assertEquals(1, affected, level.table() + " 批量 delete");
        for (Map.Entry<Long, Long> e : rows.get(level.table()).entrySet()) {
            assertEquals(e.getKey() == own, deleted(raw(level.table(), e.getValue())), level.table() + " 门店 " + e.getKey());
        }
    }

    @Test
    void storeLevelInsertTakesTenantAndStoreFromContext() {
        for (StoreLevel<? extends StoreBaseDO> level : storeLevels) {
            insertCase(level);
        }
    }

    private <T extends StoreBaseDO> void insertCase(StoreLevel<T> level) {
        T entity = level.factory().get();
        entity.setStoreId(s(T2, 2)); // 实体上故意填别的门店
        in(T1, s(T1, 1), () -> level.mapper().insert(entity));
        Map<String, Object> raw = raw(level.table(), idOf(entity));
        assertEquals(s(T1, 1), longOf(raw, "store_id"), level.table() + " store_id 必须来自门店上下文");
        assertEquals(T1, longOf(raw, "tenant_id"), level.table() + " tenant_id 必须来自租户上下文");
    }

    @Test
    void storeLevelRequiresStoreContext() {
        for (StoreLevel<? extends StoreBaseDO> level : storeLevels) {
            requireContextCase(level);
        }
    }

    private <T extends StoreBaseDO> void requireContextCase(StoreLevel<T> level) {
        // 只有租户、没有门店：报错而不是查全租户
        Throwable e = assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> level.mapper().selectList()));
        assertInstanceOf(IllegalStateException.class, rootCause(e), level.table());
        // 有门店、没有租户：报错
        e = assertThrows(Exception.class, () -> StoreUtils.execute(s(T1, 1), () -> level.mapper().selectList()));
        assertInstanceOf(NullPointerException.class, rootCause(e), level.table());
        // 插入也一样
        e = assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> level.mapper().insert(level.factory().get())));
        assertInstanceOf(IllegalStateException.class, rootCause(e), level.table());
    }

    @Test
    void storeIgnoreStillRespectsTenant() {
        for (StoreLevel<? extends StoreBaseDO> level : storeLevels) {
            storeIgnoreCase(level);
        }
    }

    private <T extends StoreBaseDO> void storeIgnoreCase(StoreLevel<T> level) {
        List<T> list = TenantUtils.execute(T1, () -> StoreUtils.executeIgnore(() -> level.mapper().selectList()));
        assertEquals(Set.of(s(T1, 1), s(T1, 2)), list.stream().map(StoreBaseDO::getStoreId).collect(java.util.stream.Collectors.toSet()),
                level.table() + "：@StoreIgnore 只放开门店，不放开租户");
    }

    @Test
    void tenantIgnoreAlsoIgnoresStore() {
        // 平台级（TenantUtils.executeIgnore）同时忽略门店：这是设计行为，所以 executeIgnore 必须登记白名单
        List<RoomDO> list = TenantUtils.executeIgnore(() -> roomMapper.selectList());
        assertEquals(4, list.size());
    }

    // ========== 门店级：自定义方法 ==========

    @Test
    void roomMapperCustomMethods() {
        long own = s(T1, 1);
        RoomDO room = in(T1, own, () -> roomMapper.selectByRoomNo("V308"));
        assertEquals(rows.get("moozu_room").get(own), room.getId(), "每家门店都有 V308，只能拿到本店的");
        assertEquals(1, in(T1, own, () -> roomMapper.selectListByFloor(null)).size());
        assertEquals(1, in(T1, own, () -> roomMapper.selectListByFloor(floorByStore.get(own))).size());
        assertTrue(in(T1, own, () -> roomMapper.selectListByFloor(floorByStore.get(s(T1, 2)))).isEmpty());
        assertTrue(in(T1, own, () -> roomMapper.selectListByFloor(floorByStore.get(s(T2, 1)))).isEmpty());
    }

    @Test
    void configMapperCustomMethods() {
        String key = "trade.session.cancelGraceMinutes";
        long own = s(T1, 1);
        StoreConfigDO mine = in(T1, own, () -> storeConfigMapper.selectByKey(key));
        assertEquals(rows.get("moozu_config_store").get(own), mine.getId(), "每家门店都覆盖了同一个键，只能拿到本店的");
        // 物理删除（手写 @Delete）只删本店本租户
        assertEquals(1, in(T1, own, () -> storeConfigMapper.deleteByKey(key)));
        assertNull(raw("moozu_config_store", rows.get("moozu_config_store").get(own)));
        for (Long other : List.of(s(T1, 2), s(T2, 1), s(T2, 2))) {
            assertNotNull(raw("moozu_config_store", rows.get("moozu_config_store").get(other)), "其他门店的覆盖不受影响");
        }
        // 品牌级：两个租户各设同一个键，互不可见、删除互不影响
        for (long tenant : List.of(T1, T2)) {
            TenantUtils.execute(tenant, () -> {
                BrandConfigDO b = new BrandConfigDO();
                b.setConfigKey(key);
                b.setConfigValue(String.valueOf(tenant));
                brandConfigMapper.insert(b);
            });
        }
        assertEquals("1", TenantUtils.execute(T1, () -> brandConfigMapper.selectByKey(key)).getConfigValue());
        assertEquals(1, TenantUtils.execute(T1, () -> brandConfigMapper.deleteByKey(key)));
        assertNull(TenantUtils.execute(T1, () -> brandConfigMapper.selectByKey(key)));
        assertEquals("2", TenantUtils.execute(T2, () -> brandConfigMapper.selectByKey(key)).getConfigValue());
    }

    @Test
    void floorMapperCustomMethods() {
        List<StoreFloorDO> floors = in(T2, s(T2, 2), () -> floorMapper.selectListOrdered());
        assertEquals(List.of(floorByStore.get(s(T2, 2))), floors.stream().map(StoreFloorDO::getId).toList());
    }

    @Test
    void floorMapMapperCustomMethods() {
        long own = s(T1, 1);
        Long floorId = floorByStore.get(own);
        FloorMapDO draft = in(T1, own, () -> floorMapMapper.selectDraft(floorId));
        assertEquals(rows.get("moozu_floor_map").get(own), draft.getId());
        // 别的门店的楼层编号在本店上下文里查不到草稿
        assertNull(in(T1, own, () -> floorMapMapper.selectDraft(floorByStore.get(s(T2, 1)))));
        assertEquals(List.of(draft.getId()),
                in(T1, own, () -> floorMapMapper.selectDraftHeads()).stream().map(FloorMapDO::getId).toList());
        assertTrue(in(T1, own, () -> floorMapMapper.selectPublishedHeads()).isEmpty());
        assertNull(in(T1, own, () -> floorMapMapper.selectLatestPublished(floorId)));
        // 乐观锁更新只能改到本店的草稿
        for (Long otherId : allIds("moozu_floor_map")) {
            if (otherId.equals(draft.getId())) {
                continue;
            }
            FloorMapDO update = new FloorMapDO();
            update.setId(otherId);
            update.setRevision(9);
            assertEquals(0, in(T1, own, () -> floorMapMapper.updateDraftIfRevision(update, 1)));
            assertEquals(1, longOf(raw("moozu_floor_map", otherId), "revision"));
        }
        FloorMapDO update = new FloorMapDO();
        update.setId(draft.getId());
        update.setRevision(2);
        assertEquals(1, in(T1, own, () -> floorMapMapper.updateDraftIfRevision(update, 1)));
        assertEquals(0, in(T1, own, () -> floorMapMapper.updateDraftIfRevision(update, 1)), "修订号已变，乐观锁失败");
    }

    @Test
    void locatorMapperCustomMethods() {
        for (long tenant : List.of(T1, T2)) {
            for (int i = 1; i <= 2; i++) {
                long own = s(tenant, i);
                FloorMapLocatorDO byCode = in(tenant, own, () -> locatorMapper.selectByCode("3F-LIFT"));
                assertEquals(rows.get("moozu_floor_map_locator").get(own), byCode.getId(), "每家门店同一编码，只能拿到本店的");
                assertEquals(List.of(byCode.getId()), in(tenant, own, () -> locatorMapper.selectListByFloor(null))
                        .stream().map(FloorMapLocatorDO::getId).toList());
            }
        }
    }

    @Test
    void staffMapperCustomMethods() {
        long own = s(T1, 2);
        StoreStaffDO staff = in(T1, own, () -> staffMapper.selectByUserId(STAFF_USER_ID));
        assertEquals(rows.get("moozu_store_staff").get(own), staff.getId());
        // 没有忽略门店时，"跨门店"方法也只能看到本店
        assertEquals(1, in(T1, own, () -> staffMapper.selectListByUserIdAcrossStores(STAFF_USER_ID)).size());
        // 忽略门店后能看到本租户两家门店，看不到另一个租户
        List<StoreStaffDO> across = TenantUtils.execute(T1,
                () -> StoreUtils.executeIgnore(() -> staffMapper.selectListByUserIdAcrossStores(STAFF_USER_ID)));
        assertEquals(Set.of(s(T1, 1), s(T1, 2)), across.stream().map(StoreStaffDO::getStoreId).collect(java.util.stream.Collectors.toSet()));
        // 缺门店上下文直接报错
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> staffMapper.selectListByUserIdAcrossStores(STAFF_USER_ID)));
    }

    // ========== 品牌级（租户级）Mapper ==========

    @Test
    void tenantLevelMappersSeeOnlyCurrentTenant() {
        for (long tenant : List.of(T1, T2)) {
            long other = tenant == T1 ? T2 : T1;
            List<LegalEntityDO> entities = TenantUtils.execute(tenant, () -> legalEntityMapper.selectList());
            assertEquals(List.of(tenantRows.get("moozu_legal_entity").get(tenant)), entities.stream().map(LegalEntityDO::getId).toList());
            assertNull(TenantUtils.execute(tenant, () -> legalEntityMapper.selectById(tenantRows.get("moozu_legal_entity").get(other))));

            List<StoreDO> storeList = TenantUtils.execute(tenant, () -> storeMapper.selectList());
            assertEquals(new HashSet<>(stores.get(tenant)), storeList.stream().map(StoreDO::getId).collect(java.util.stream.Collectors.toSet()));
            // 门店本身是品牌级：有没有门店上下文都一样
            assertEquals(2, in(tenant, stores.get(tenant).get(0), () -> storeMapper.selectList()).size());
            for (Long otherStore : stores.get(other)) {
                assertNull(TenantUtils.execute(tenant, () -> storeMapper.selectById(otherStore)));
            }
            // 自定义方法：两个租户的门店编码相同
            assertEquals(stores.get(tenant).get(0), TenantUtils.execute(tenant, () -> storeMapper.selectByCode("S1")).getId());
            List<Long> all = new ArrayList<>(stores.get(T1));
            all.addAll(stores.get(T2));
            assertEquals(stores.get(tenant), TenantUtils.execute(tenant, () -> storeMapper.selectListByIds(all)).stream()
                    .map(StoreDO::getId).toList());
        }
    }

    @Test
    void tenantLevelWritesCannotTouchOtherTenant() {
        Long otherEntity = tenantRows.get("moozu_legal_entity").get(T2);
        LegalEntityDO update = new LegalEntityDO();
        update.setId(otherEntity);
        update.setName("hacked");
        assertEquals(0, TenantUtils.execute(T1, () -> legalEntityMapper.updateById(update)));
        assertEquals(0, TenantUtils.execute(T1, () -> legalEntityMapper.deleteById(otherEntity)));
        assertNotEquals("hacked", raw("moozu_legal_entity", otherEntity).get("name"));

        Long otherStore = s(T2, 1);
        StoreDO storeUpdate = new StoreDO();
        storeUpdate.setId(otherStore);
        storeUpdate.setName("hacked");
        assertEquals(0, TenantUtils.execute(T1, () -> storeMapper.updateById(storeUpdate)));
        assertEquals(0, TenantUtils.execute(T1, () -> storeMapper.deleteById(otherStore)));
        assertEquals(2, TenantUtils.execute(T1, () -> storeMapper.update(new UpdateWrapper<StoreDO>().set("creator", "hacked"))));
        assertFalse(deleted(raw("moozu_store", otherStore)));
        assertNotEquals("hacked", raw("moozu_store", otherStore).get("creator"));

        // 插入：tenant_id 来自上下文
        LegalEntityDO entity = new LegalEntityDO();
        entity.setName("新主体");
        entity.setEntityType(1);
        entity.setCountryCode("CN");
        entity.setStatus(0);
        TenantUtils.execute(T1, () -> legalEntityMapper.insert(entity));
        assertEquals(T1, longOf(raw("moozu_legal_entity", entity.getId()), "tenant_id"));

        // 缺租户上下文：报错
        Throwable e = assertThrows(Exception.class, () -> legalEntityMapper.selectList());
        assertInstanceOf(NullPointerException.class, rootCause(e));
        e = assertThrows(Exception.class, () -> storeMapper.selectById(otherStore));
        assertInstanceOf(NullPointerException.class, rootCause(e));
    }

    private LegalEntityDO newEntity(String name, Long tenantId) {
        LegalEntityDO entity = new LegalEntityDO();
        entity.setName(name);
        entity.setEntityType(1);
        entity.setCountryCode("CN");
        entity.setStatus(0);
        entity.setTenantId(tenantId);
        return entity;
    }

    private static void assertCrossTenantWriteRejected(Executable write) {
        Throwable e = assertThrows(Exception.class, write);
        Throwable root = rootCause(e);
        assertInstanceOf(IllegalStateException.class, root, String.valueOf(root));
        assertTrue(root.getMessage().contains("禁止跨租户写入"), root.getMessage());
    }

    /**
     * 已修复（芋道原有风险，见 backend/UPSTREAM.md "租户写入守卫"）：实体上显式设置的 tenantId 会进入 INSERT
     * （TenantLineInnerInterceptor 发现列已存在就不再填充）和 UPDATE 的 SET，可以把数据写到 / 挪到别的租户。
     * 现在 TenantWriteGuardInnerInterceptor 在有租户上下文且未 ignore 时，要求显式写入的 tenant_id 等于上下文租户。
     */
    @Test
    void fixed_explicitTenantIdOnEntityCannotOverrideContext() {
        // INSERT：显式写别的租户 → 拒绝，且没有落库
        LegalEntityDO foreign = newEntity("越权主体", T2);
        assertCrossTenantWriteRejected(() -> TenantUtils.execute(T1, () -> legalEntityMapper.insert(foreign)));
        assertTrue(jdbc.queryForList("SELECT id FROM moozu_legal_entity WHERE name = '越权主体'").isEmpty());
        // 批量 INSERT：逐条检查
        assertCrossTenantWriteRejected(() -> TenantUtils.execute(T1, () -> legalEntityMapper.insertBatch(
                List.of(newEntity("批量1", T1), newEntity("批量2", T2)))));
        // INSERT：与上下文一致或为空 → 正常，tenant_id 为上下文租户
        LegalEntityDO same = newEntity("同租户", T1);
        TenantUtils.execute(T1, () -> legalEntityMapper.insert(same));
        assertEquals(T1, longOf(raw("moozu_legal_entity", same.getId()), "tenant_id"));
        LegalEntityDO empty = newEntity("空租户", null);
        TenantUtils.execute(T1, () -> legalEntityMapper.insert(empty));
        assertEquals(T1, longOf(raw("moozu_legal_entity", empty.getId()), "tenant_id"));

        // updateById：把自己的数据挪到别的租户 → 拒绝，行不变
        Long ownId = tenantRows.get("moozu_legal_entity").get(T1);
        LegalEntityDO move = new LegalEntityDO();
        move.setId(ownId);
        move.setTenantId(T2);
        assertCrossTenantWriteRejected(() -> TenantUtils.execute(T1, () -> legalEntityMapper.updateById(move)));
        assertEquals(T1, longOf(raw("moozu_legal_entity", ownId), "tenant_id"));
        // updateById 带一致的 tenantId（如先查后改）→ 正常
        LegalEntityDO keep = new LegalEntityDO();
        keep.setId(ownId);
        keep.setTenantId(T1);
        keep.setName("改名");
        assertEquals(1, TenantUtils.execute(T1, () -> legalEntityMapper.updateById(keep)));

        // update(wrapper) 的 SET tenant_id：参数形式、字面量形式都拒绝
        assertCrossTenantWriteRejected(() -> TenantUtils.execute(T1, () -> legalEntityMapper.update(
                new UpdateWrapper<LegalEntityDO>().set("tenant_id", T2).eq("id", ownId))));
        assertCrossTenantWriteRejected(() -> TenantUtils.execute(T1, () -> legalEntityMapper.update(
                new UpdateWrapper<LegalEntityDO>().setSql("tenant_id = " + T2).eq("id", ownId))));
        assertCrossTenantWriteRejected(() -> TenantUtils.execute(T1, () -> legalEntityMapper.update(
                new UpdateWrapper<LegalEntityDO>().setSql("tenant_id = NULL").eq("id", ownId))));
        assertEquals(T1, longOf(raw("moozu_legal_entity", ownId), "tenant_id"));
        // 门店级表同样受保护
        Long ownRoom = rows.get("moozu_room").get(s(T1, 1));
        assertCrossTenantWriteRejected(() -> in(T1, s(T1, 1), () -> roomMapper.update(
                new UpdateWrapper<RoomDO>().set("tenant_id", T2).eq("id", ownRoom))));
        assertEquals(T1, longOf(raw("moozu_room", ownRoom), "tenant_id"));

        // 平台显式跨租户写（executeIgnore）放行
        LegalEntityDO platformMove = new LegalEntityDO();
        platformMove.setId(ownId);
        platformMove.setTenantId(T2);
        assertEquals(1, TenantUtils.execute(T1, () -> TenantUtils.executeIgnore(() -> legalEntityMapper.updateById(platformMove))));
        assertEquals(T2, longOf(raw("moozu_legal_entity", ownId), "tenant_id"));
    }

    // ========== 平台级（@TenantIgnore）Mapper ==========

    @Test
    void platformMappersWorkWithoutTenantAndAreNotRewritten() {
        GlobalAccountDO account = new GlobalAccountDO();
        account.setMobileCipher("cipher");
        account.setMobileBlindIndex("b".repeat(64));
        account.setCountryCallingCode("86");
        account.setStatus(0);
        globalAccountMapper.insert(account); // 无租户上下文
        assertNotNull(globalAccountMapper.selectByBlindIndex("b".repeat(64)));
        assertNotNull(TenantUtils.execute(T2, () -> globalAccountMapper.selectByBlindIndex("b".repeat(64))),
                "全局账号跨品牌可查（平台级表）");

        GlobalAccountWechatDO wechat = new GlobalAccountWechatDO();
        wechat.setAccountId(account.getId());
        wechat.setAppId("wx1");
        wechat.setOpenId("o1");
        TenantUtils.execute(T1, () -> wechatMapper.insert(wechat));
        assertEquals(1, TenantUtils.execute(T2, () -> wechatMapper.selectList()).size());

        // link_tenant_id 不会被租户拦截器改写：在 T1 上下文里写 T2 的关联，存进去仍是 T2
        AccountLinkDO link = new AccountLinkDO();
        link.setAccountId(account.getId());
        link.setLinkTenantId(T2);
        link.setUserType(AccountLinkDO.USER_TYPE_STAFF);
        link.setUserId(STAFF_USER_ID);
        TenantUtils.execute(T1, () -> accountLinkMapper.insert(link));
        assertEquals(T2, longOf(raw("moozu_account_link", link.getId()), "link_tenant_id"));
        assertEquals(1, accountLinkMapper.selectList().size());
    }

    // ========== 非 Web 线程 ==========

    @Test
    void mapperCallsInOtherThreadsFailWithoutContext() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            // 在租户 + 门店上下文里创建工作线程，之后的任务也不能继承门店
            in(T1, s(T1, 1), () -> {
                try {
                    return pool.submit(() -> { }).get();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            Future<?> f = pool.submit(() -> TenantUtils.execute(T1, () -> roomMapper.selectList()));
            ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, rootCause(e));

            Future<?> f2 = CompletableFuture.runAsync(() -> legalEntityMapper.selectList());
            ExecutionException e2 = assertThrows(ExecutionException.class, () -> f2.get(10, TimeUnit.SECONDS));
            assertInstanceOf(NullPointerException.class, rootCause(e2));
        } finally {
            pool.shutdownNow();
        }
    }

    // ========== 工具 ==========

    private static Long idOf(Object entity) {
        try {
            return (Long) entity.getClass().getMethod("getId").invoke(entity);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void setId(Object entity, Long id) {
        try {
            entity.getClass().getMethod("setId", Long.class).invoke(entity, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

}
