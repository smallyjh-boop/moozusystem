package cn.iocoder.yudao.module.app.isolation;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.app.dal.dataobject.*;
import cn.iocoder.yudao.module.app.dal.mysql.*;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 顾客侧 app-api 跨租户、跨门店交叉测试（H2）：两个租户 × 每租户两家门店，每张门店级表每家门店一行，品牌级表每租户一行，
 * 且故意用相同的业务键（同一令牌摘要、同一 scene 摘要、同一商户单号、同一 openid）。
 * 覆盖每个 Mapper 的通用 CRUD 和全部自定义方法（含手写 @Update）：在 A 的上下文里查不到、改不到、删不到 B 的数据；插入时
 * tenant_id / store_id 来自上下文；缺上下文报错。
 */
@Import(MiniAppIsolationDbTestConfiguration.class)
class MiniAppCrossTenantIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final String SAME_HASH = "a".repeat(64);
    static final String SAME_OPEN_ID = "same-openid";
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 10, 12, 0);

    @Resource
    private MiniRoomTokenMapper roomTokenMapper;
    @Resource
    private MiniSceneMapper sceneMapper;
    @Resource
    private StoreGuestWifiMapper wifiMapper;
    @Resource
    private RoomStickerPrintMapper stickerMapper;
    @Resource
    private MiniMemberTokenMapper memberTokenMapper;
    @Resource
    private MiniSubscribeMapper subscribeMapper;
    @Resource
    private MiniMessageMapper messageMapper;
    @Resource
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private final Map<Long, List<Long>> stores = Map.of(T1, List.of(11L, 12L), T2, List.of(21L, 22L));
    /** 表 → 门店（或租户）→ 行 id */
    private final Map<String, Map<Long, Long>> rows = new LinkedHashMap<>();

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        for (long tenant : List.of(T1, T2)) {
            TenantUtils.execute(tenant, () -> {
                MiniMemberTokenDO mt = memberToken();
                memberTokenMapper.insert(mt);
                put("moozu_app_member_token", tenant, mt.getId());
                MiniSubscribeDO sub = subscribe();
                subscribeMapper.insert(sub);
                put("moozu_app_wx_subscribe", tenant, sub.getId());
                MiniMessageDO msg = message();
                messageMapper.insert(msg);
                put("moozu_app_wx_message", tenant, msg.getId());
                for (long store : stores.get(tenant)) {
                    StoreUtils.execute(store, () -> {
                        MiniRoomTokenDO rt = roomToken();
                        roomTokenMapper.insert(rt);
                        put("moozu_app_room_token", store, rt.getId());
                        MiniSceneDO sc = scene();
                        sceneMapper.insert(sc);
                        put("moozu_app_scene", store, sc.getId());
                        StoreGuestWifiDO wifi = wifi();
                        wifiMapper.insert(wifi);
                        put("moozu_app_guest_wifi", store, wifi.getId());
                        RoomStickerPrintDO sticker = sticker();
                        stickerMapper.insert(sticker);
                        put("moozu_app_room_sticker", store, sticker.getId());
                    });
                }
            });
        }
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    // ========== 工厂（相同业务键） ==========

    private MiniRoomTokenDO roomToken() {
        MiniRoomTokenDO t = new MiniRoomTokenDO();
        t.setTokenHash(SAME_HASH);
        t.setRoomId(1L);
        t.setSessionId(900L);
        t.setOpenId(SAME_OPEN_ID);
        t.setExpiresAtUtc(T0.plusHours(12));
        t.setRevoked(0);
        return t;
    }

    private MiniSceneDO scene() {
        MiniSceneDO s = new MiniSceneDO();
        s.setCodeHash(SAME_HASH);
        s.setSceneType(MiniSceneDO.TYPE_ROOM);
        s.setRoomId(1L);
        s.setExpiresAtUtc(T0.plusDays(30));
        s.setRevoked(0);
        s.setUseCount(0);
        s.setCodeCipher("cipher");
        return s;
    }

    private StoreGuestWifiDO wifi() {
        StoreGuestWifiDO w = new StoreGuestWifiDO();
        w.setSsid("same-wifi");
        w.setSecurity(StoreGuestWifiDO.WPA);
        w.setPasswordCipher("cipher");
        w.setHidden(false);
        w.setRevision(1);
        return w;
    }

    private RoomStickerPrintDO sticker() {
        RoomStickerPrintDO p = new RoomStickerPrintDO();
        p.setRoomId(1L);
        p.setSceneId(1L);
        p.setRoomNo("V101");
        p.setWifiRevision(1);
        p.setPrintedAtUtc(T0);
        return p;
    }

    private MiniMemberTokenDO memberToken() {
        MiniMemberTokenDO t = new MiniMemberTokenDO();
        t.setTokenHash(SAME_HASH);
        t.setAppId("wx-app");
        t.setOpenId(SAME_OPEN_ID);
        t.setExpiresAtUtc(T0.plusDays(7));
        t.setRevoked(0);
        return t;
    }

    private MiniSubscribeDO subscribe() {
        MiniSubscribeDO s = new MiniSubscribeDO();
        s.setOpenId(SAME_OPEN_ID);
        s.setTemplateKey("BILL_DUE");
        s.setQuota(1);
        return s;
    }

    private MiniMessageDO message() {
        MiniMessageDO m = new MiniMessageDO();
        m.setOpenId(SAME_OPEN_ID);
        m.setTemplateKey("BILL_DUE");
        m.setDataJson("{}");
        m.setChannel("MOCK");
        m.setStatus(MiniMessageDO.SENT);
        m.setBizKey("same-biz");
        m.setSentAtUtc(T0);
        return m;
    }

    // ========== 工具 ==========

    private void put(String table, long owner, Long id) {
        rows.computeIfAbsent(table, k -> new LinkedHashMap<>()).put(owner, id);
    }

    private Long row(String table, long owner) {
        return rows.get(table).get(owner);
    }

    private List<Long> others(String table, long own) {
        return rows.get(table).entrySet().stream().filter(e -> e.getKey() != own).map(Map.Entry::getValue).toList();
    }

    private <R> R in(long tenant, long store, Supplier<R> supplier) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, supplier));
    }

    private Map<String, Object> raw(String table, Long id) {
        List<Map<String, Object>> list = jdbc.queryForList("SELECT * FROM " + table + " WHERE id = ?", id);
        return list.isEmpty() ? null : list.get(0);
    }

    private static boolean deleted(Map<String, Object> row) {
        Object v = row.get("deleted");
        return v instanceof Boolean b ? b : ((Number) v).intValue() != 0;
    }

    // ========== 门店级通用 CRUD ==========

    @Test
    void storeLevelCrudStaysInCurrentStore() {
        storeCrud("moozu_app_room_token", roomTokenMapper, this::roomToken, MiniRoomTokenDO::getId, MiniRoomTokenDO::setId);
        storeCrud("moozu_app_scene", sceneMapper, this::scene, MiniSceneDO::getId, MiniSceneDO::setId);
        storeCrud("moozu_app_guest_wifi", wifiMapper, this::wifi, StoreGuestWifiDO::getId, StoreGuestWifiDO::setId);
        storeCrud("moozu_app_room_sticker", stickerMapper, this::sticker, RoomStickerPrintDO::getId, RoomStickerPrintDO::setId);
    }

    @Test
    void stickerCustomMethods() {
        assertEquals(row("moozu_app_guest_wifi", 12L), in(T1, 12L, () -> wifiMapper.selectCurrent()).getId());
        assertEquals(row("moozu_app_room_sticker", 22L), in(T2, 22L, () -> stickerMapper.selectByRoom(1L)).getId());
        assertEquals(List.of(row("moozu_app_scene", 11L)), in(T1, 11L, () -> sceneMapper.selectPrintable(List.of(1L), T0))
                .stream().map(MiniSceneDO::getId).toList(), "同包房编号：只查到本店的包房码");
    }

    private <T extends cn.iocoder.yudao.framework.store.core.db.StoreBaseDO> void storeCrud(
            String table, BaseMapperX<T> mapper, Supplier<T> factory, Function<T, Long> id,
            java.util.function.BiConsumer<T, Long> setId) {
        long own = 11L;
        Long ownId = row(table, own);
        List<Long> all = new ArrayList<>(rows.get(table).values());
        assertEquals(List.of(ownId), in(T1, own, () -> mapper.selectList()).stream().map(id).toList(), table);
        assertEquals(List.of(ownId), in(T1, own, () -> mapper.selectByIds(all)).stream().map(id).toList(), table);
        assertEquals(List.of(ownId), in(T1, own, () -> mapper.selectList(new QueryWrapper<T>().in("id", all)
                .or().eq("store_id", 21L))).stream().map(id).toList(), table + "：手写 store_id / OR 条件不能越过上下文");
        for (Long other : others(table, own)) {
            assertNull(in(T1, own, () -> mapper.selectById(other)), table + " 跨店 selectById");
            Map<String, Object> before = raw(table, other);
            T update = factory.get();
            setId.accept(update, other);
            assertEquals(0, in(T1, own, () -> mapper.updateById(update)), table + " 跨店 updateById");
            assertEquals(before, raw(table, other), table);
            assertEquals(0, in(T1, own, () -> mapper.deleteById(other)), table + " 跨店 deleteById");
            assertFalse(deleted(raw(table, other)), table);
        }
        assertEquals(1, in(T1, own, () -> mapper.update(new UpdateWrapper<T>().set("creator", "x").in("id", all))), table);
        T entity = factory.get();
        entity.setStoreId(22L);
        in(T1, 12L, () -> mapper.insert(entity));
        Map<String, Object> inserted = raw(table, id.apply(entity));
        assertEquals(12L, ((Number) inserted.get("store_id")).longValue(), table + " store_id 必须来自上下文");
        assertEquals(T1, ((Number) inserted.get("tenant_id")).longValue(), table + " tenant_id 必须来自上下文");
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> mapper.selectList()), table + " 缺门店上下文必须报错");
    }

    // ========== 门店级自定义方法 ==========

    @Test
    void roomTokenCustomMethods() {
        String t = "moozu_app_room_token";
        assertEquals(row(t, 11L), in(T1, 11L, () -> roomTokenMapper.selectByTokenHash(SAME_HASH)).getId(),
                "同一令牌摘要：只查到本店的");
        assertEquals(row(t, 22L), in(T2, 22L, () -> roomTokenMapper.selectByTokenHash(SAME_HASH)).getId());
        assertEquals(List.of(row(t, 11L)), in(T1, 11L, () -> roomTokenMapper.selectListBySession(900L)).stream()
                .map(MiniRoomTokenDO::getId).toList(), "同一会话编号：只查到本店的");
        for (Long other : others(t, 11L)) {
            assertEquals(0, in(T1, 11L, () -> roomTokenMapper.revoke(other)), "跨店吊销");
            assertEquals(0, in(T1, 11L, () -> roomTokenMapper.touch(other, T0)), "跨店 touch");
            assertEquals(0, in(T1, 11L, () -> roomTokenMapper.attachMember(other, 1L, 77L, "x")), "跨店补记会员");
            assertEquals(0, ((Number) raw(t, other).get("revoked")).intValue());
            assertNull(raw(t, other).get("member_id"));
        }
        assertEquals(1, in(T1, 11L, () -> roomTokenMapper.attachMember(row(t, 11L), 1L, 77L, "x")));
        assertEquals(0, in(T1, 11L, () -> roomTokenMapper.attachMember(row(t, 11L), 2L, 88L, "y")), "已有会员不覆盖");
        assertEquals(77L, ((Number) raw(t, row(t, 11L)).get("member_id")).longValue());
        assertEquals(SAME_OPEN_ID, raw(t, row(t, 11L)).get("open_id"), "已有 openid 不覆盖");
        assertEquals(1, in(T1, 11L, () -> roomTokenMapper.revoke(row(t, 11L))));
    }

    @Test
    void sceneCustomMethods() {
        String t = "moozu_app_scene";
        assertEquals(row(t, 12L), in(T1, 12L, () -> sceneMapper.selectByCodeHash(SAME_HASH)).getId());
        assertEquals(List.of(row(t, 12L)), in(T1, 12L, () -> sceneMapper.selectListByType(MiniSceneDO.TYPE_ROOM, 1L))
                .stream().map(MiniSceneDO::getId).toList());
        for (Long other : others(t, 12L)) {
            assertEquals(0, in(T1, 12L, () -> sceneMapper.markUsed(other, T0)));
            assertEquals(0, in(T1, 12L, () -> sceneMapper.revoke(other, T0)));
            assertEquals(0, ((Number) raw(t, other).get("use_count")).intValue());
        }
        assertEquals(1, in(T1, 12L, () -> sceneMapper.markUsed(row(t, 12L), T0)));
    }

    @Test
    void rotateRevokesOnlyCurrentStore() {
        // 各店都有包房 1 的包房码和顾客令牌：换码只吊销本店的
        assertEquals(1, in(T1, 12L, () -> sceneMapper.revokeRoomScenes(1L, T0)));
        assertEquals(1, in(T1, 12L, () -> roomTokenMapper.revokeByRoom(1L)));
        for (Long other : others("moozu_app_scene", 12L)) {
            assertEquals(0, ((Number) raw("moozu_app_scene", other).get("revoked")).intValue(), "跨店吊销包房码");
        }
        for (Long other : others("moozu_app_room_token", 12L)) {
            assertEquals(0, ((Number) raw("moozu_app_room_token", other).get("revoked")).intValue(), "跨店吊销顾客令牌");
        }
    }

    // ========== 品牌级 ==========

    @Test
    void brandLevelStaysInCurrentTenant() {
        TenantUtils.execute(T1, () -> {
            assertEquals(row("moozu_app_member_token", T1), memberTokenMapper.selectByTokenHash(SAME_HASH).getId());
            assertEquals(1, memberTokenMapper.selectList().size());
            Long other = row("moozu_app_member_token", T2);
            assertNull(memberTokenMapper.selectById(other));
            assertEquals(0, memberTokenMapper.revoke(other));
            assertEquals(0, memberTokenMapper.touch(other, T0));
            assertEquals(0, memberTokenMapper.updateIdentity(other, 1L, 1L));
            assertEquals(0, memberTokenMapper.deleteById(other));

            assertEquals(row("moozu_app_wx_subscribe", T1), subscribeMapper.selectByOpenIdAndKey(SAME_OPEN_ID, "BILL_DUE").getId());
            Long otherSub = row("moozu_app_wx_subscribe", T2);
            assertEquals(0, subscribeMapper.consume(otherSub));
            assertEquals(0, subscribeMapper.increase(otherSub));
            assertEquals(1, subscribeMapper.consume(row("moozu_app_wx_subscribe", T1)));
            assertEquals(0, subscribeMapper.consume(row("moozu_app_wx_subscribe", T1)), "额度扣到 0 为止");

            assertEquals(row("moozu_app_wx_message", T1), messageMapper.selectByBizKey("same-biz").getId());
            assertEquals(List.of(row("moozu_app_wx_message", T1)), messageMapper.selectRecent(SAME_OPEN_ID, null).stream()
                    .map(MiniMessageDO::getId).toList());
            assertNull(messageMapper.selectById(row("moozu_app_wx_message", T2)));

            MiniMemberTokenDO forged = memberToken();
            forged.setTokenHash("b".repeat(64));
            forged.setTenantId(T2);
            assertThrows(Exception.class, () -> memberTokenMapper.insert(forged), "写入守卫：手写别的租户的 tenant_id 被拒");
            MiniMemberTokenDO inserted = memberToken();
            inserted.setTokenHash("c".repeat(64));
            memberTokenMapper.insert(inserted);
            assertEquals(T1, ((Number) raw("moozu_app_member_token", inserted.getId()).get("tenant_id")).longValue());
        });
        assertEquals(1, ((Number) raw("moozu_app_wx_subscribe", row("moozu_app_wx_subscribe", T2)).get("quota")).intValue());
        assertFalse(deleted(raw("moozu_app_member_token", row("moozu_app_member_token", T2))));
        assertThrows(Exception.class, () -> memberTokenMapper.selectList(), "缺租户上下文必须报错");
    }

}
