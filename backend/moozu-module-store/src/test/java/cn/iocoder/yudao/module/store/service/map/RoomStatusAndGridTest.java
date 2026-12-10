package cn.iocoder.yudao.module.store.service.map;

import cn.iocoder.yudao.module.store.controller.admin.map.vo.RoomStatusVOs;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 房态推导（基础状态 + 叠加标记）与方格地图排布（纯函数） */
class RoomStatusAndGridTest {

    static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

    private static RoomDO room(long id, String type, int status) {
        RoomDO r = new RoomDO();
        r.setId(id);
        r.setFloorId(1L);
        r.setRoomNo("V" + id);
        r.setName("V" + id);
        r.setRoomType(type);
        r.setStatus(status);
        r.setSort((int) id);
        return r;
    }

    private static RoomActivityProvider.RoomActivity activity(long roomId, long sessionId, long occupying, String status,
                                                              int openedMinutesAgo, Integer settleMinutesAgo) {
        LocalDateTime opened = LocalDateTime.ofInstant(NOW.minusSeconds(openedMinutesAgo * 60L), ZoneOffset.UTC);
        LocalDateTime settle = settleMinutesAgo == null ? null
                : LocalDateTime.ofInstant(NOW.minusSeconds(settleMinutesAgo * 60L), ZoneOffset.UTC);
        return new RoomActivityProvider.RoomActivity(roomId, sessionId, occupying, status, 9L, 2, opened, settle,
                12000L, 0L, "CNY");
    }

    private static RoomStatusVOs.RoomStatus build(RoomDO room, RoomActivityProvider.RoomActivity a) {
        return RoomStatusService.build(room, null, a, NOW, 360, 15);
    }

    @Test
    void baseStatus() {
        assertEquals("IDLE", build(room(1, "KTV_SMALL", 0), null).getBaseStatus());
        assertEquals("MAINTENANCE", build(room(1, "KTV_SMALL", 1), null).getBaseStatus());
        assertEquals("KTV", build(room(1, "KTV_VIP", 0), activity(1, 5, 5, "OPEN", 30, null)).getBaseStatus());
        assertEquals("SPA", build(room(1, "SPA", 0), activity(1, 5, 5, "OPEN", 30, null)).getBaseStatus());
        assertEquals("KTV_SPA", build(room(1, "KTV_SPA", 0), activity(1, 5, 5, "OPEN", 30, null)).getBaseStatus());
        RoomStatusVOs.RoomStatus s = build(room(1, "KTV_SMALL", 0), activity(1, 5, 5, "OPEN", 30, null));
        assertEquals(30L, s.getOpenMinutes());
        assertEquals(5L, s.getSessionId());
        assertEquals(12000L, s.getEstimatedDue());
        assertTrue(s.getOverlays().isEmpty());
    }

    @Test
    void overlays() {
        assertEquals(List.of("OVERTIME"), build(room(1, "KTV_SMALL", 0), activity(1, 5, 5, "OPEN", 360, null)).getOverlays());
        assertEquals(List.of("SETTLING"), build(room(1, "KTV_SMALL", 0), activity(1, 5, 5, "SETTLING", 400, 3)).getOverlays(),
                "结账中不再标超时未结");
        assertEquals(List.of("SETTLING", "SETTLE_STALE"),
                build(room(1, "KTV_SMALL", 0), activity(1, 5, 5, "SETTLING", 60, 20)).getOverlays());
        assertEquals(List.of("MERGED"), build(room(2, "KTV_SMALL", 0), activity(2, 5, 6, "OPEN", 10, null)).getOverlays());
    }

    @Test
    void extraOverlaysFromOtherModules() {
        // 预订将至：空闲包房基础状态显示为预订；使用中的包房只加标记
        RoomStatusVOs.RoomStatus idle = build(room(1, "KTV_SMALL", 0), null);
        RoomStatusService.applyExtraOverlays(idle, List.of("RESERVATION_SOON"));
        assertEquals("RESERVED", idle.getBaseStatus());
        assertEquals(List.of("RESERVATION_SOON"), idle.getOverlays());
        RoomStatusVOs.RoomStatus using = build(room(1, "KTV_SMALL", 0), activity(1, 5, 5, "OPEN", 360, null));
        RoomStatusService.applyExtraOverlays(using, List.of("CALL", "CALL_TIMEOUT", "RESERVATION_SOON", "CALL"));
        assertEquals("KTV", using.getBaseStatus());
        assertEquals(List.of("OVERTIME", "CALL", "CALL_TIMEOUT", "RESERVATION_SOON"), using.getOverlays(), "去重、保留原有标记");
        RoomStatusVOs.RoomStatus none = build(room(1, "KTV_SMALL", 0), null);
        RoomStatusService.applyExtraOverlays(none, null);
        assertEquals("IDLE", none.getBaseStatus());
    }

    @Test
    void gridPlacesEveryRoomWithoutOverlapInsideCanvas() {
        StoreFloorDO floor = new StoreFloorDO();
        floor.setId(1L);
        floor.setFloorNo(3);
        floor.setName("3F");
        for (int n : List.of(0, 1, 5, 16, 37)) {
            List<RoomDO> rooms = new ArrayList<>();
            for (int i = 1; i <= n; i++) {
                rooms.add(room(i, "KTV_SMALL", 0));
            }
            FloorMapGridGenerator.Result r = FloorMapGridGenerator.generate(floor, rooms, n == 5);
            List<FloorMapElement> roomEls = r.elements().stream().filter(FloorMapElement::isRoom).toList();
            assertEquals(n, roomEls.size());
            Set<Long> ids = new HashSet<>();
            roomEls.forEach(e -> assertTrue(ids.add(e.getRoomId())));
            // 不越界，可以通过保存草稿的结构校验
            FloorMapService.validateElements(r.canvasWidth(), r.canvasHeight(), r.elements());
            for (FloorMapElement e : r.elements()) {
                assertTrue(e.getX() + e.getWidth() <= r.canvasWidth() && e.getY() + e.getHeight() <= r.canvasHeight(), e.getId());
            }
            for (int i = 0; i < roomEls.size(); i++) {
                for (int j = i + 1; j < roomEls.size(); j++) {
                    assertFalse(overlap(roomEls.get(i), roomEls.get(j)), roomEls.get(i).getId() + " 与 " + roomEls.get(j).getId() + " 重叠");
                }
            }
            assertEquals(n == 5, r.elements().stream().anyMatch(e -> e.getType().equals("FRONT_DESK")));
        }
        assertEquals("3F：出电梯沿走廊直走，左手边第 2 间（V302）", FloorMapGridGenerator.guide("3F", 0, true, 2, "V302"));
    }

    private static boolean overlap(FloorMapElement a, FloorMapElement b) {
        return a.getX() < b.getX() + b.getWidth() && b.getX() < a.getX() + a.getWidth()
                && a.getY() < b.getY() + b.getHeight() && b.getY() < a.getY() + a.getHeight();
    }

}
