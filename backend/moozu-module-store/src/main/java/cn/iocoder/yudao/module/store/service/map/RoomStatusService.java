package cn.iocoder.yudao.module.store.service.map;

import cn.iocoder.yudao.module.store.controller.admin.map.vo.RoomStatusVOs;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreFloorMapper;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 房态聚合（架构方案 10.2）：房态 = 基础状态 + 叠加标记，一次返回门店所有包房。门店级。
 *
 * 基础状态目前按已有数据推导：维修停用（moozu_room.status = 1）优先；有活动会话 = 使用中，房型 SPA 为足疗中、
 * KTV_SPA 为 K歌+足疗，其余为 K歌中；否则空闲。
 * TODO 待清洁（结账后清洁任务）；叠加标记 即将到钟、设备离线由对应模块提供。呼叫、预订将至由包房服务模块经 RoomOverlayProvider 提供
 * （预订将至时空闲包房基础状态显示为 RESERVED）；实时推送（WebSocket）做好后前端改为订阅，轮询只做兜底。
 */
@Service
public class RoomStatusService {

    public static final String BASE_IDLE = "IDLE";
    public static final String BASE_KTV = "KTV";
    public static final String BASE_SPA = "SPA";
    public static final String BASE_KTV_SPA = "KTV_SPA";
    /** TODO 待清洁：等清洁任务落地 */
    public static final String BASE_CLEANING = "CLEANING";
    /** TODO 预订：等预订模块落地 */
    public static final String BASE_RESERVED = "RESERVED";
    public static final String BASE_MAINTENANCE = "MAINTENANCE";
    public static final List<String> BASE_ALL = List.of(BASE_IDLE, BASE_KTV, BASE_SPA, BASE_KTV_SPA, BASE_CLEANING,
            BASE_RESERVED, BASE_MAINTENANCE);

    /** 结账中 */
    public static final String OVERLAY_SETTLING = "SETTLING";
    /** 结账超时：开始结账超过 settleStaleMinutes 仍未收齐 */
    public static final String OVERLAY_SETTLE_STALE = "SETTLE_STALE";
    /** 超时未结：开台超过 overtimeMinutes 仍未结账 */
    public static final String OVERLAY_OVERTIME = "OVERTIME";
    /** 并房：这间包房的消费并到了别的会话 */
    public static final String OVERLAY_MERGED = "MERGED";
    /** 有未处理的顾客呼叫（包房服务模块，经 RoomOverlayProvider） */
    public static final String OVERLAY_CALL = "CALL";
    /** 呼叫超时未接单 */
    public static final String OVERLAY_CALL_TIMEOUT = "CALL_TIMEOUT";
    /** 预订将至（包房服务模块）；包房空闲时基础状态显示为 RESERVED */
    public static final String OVERLAY_RESERVATION_SOON = "RESERVATION_SOON";

    @Resource
    private RoomMapper roomMapper;
    @Resource
    private StoreFloorMapper floorMapper;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private ObjectProvider<RoomActivityProvider> activityProvider;
    @Resource
    private ObjectProvider<RoomOverlayProvider> overlayProviders;

    public RoomStatusVOs.StoreRoomStatus list() {
        RoomActivityProvider provider = activityProvider.getIfAvailable();
        Instant now = provider != null ? provider.now() : Instant.now();
        Map<Long, RoomActivityProvider.RoomActivity> activities = provider == null ? Map.of()
                : provider.activeRooms().stream().collect(Collectors.toMap(RoomActivityProvider.RoomActivity::roomId,
                Function.identity(), (a, b) -> a));
        int overtime = configService.getInt(RoomStatusConfigKeys.OVERTIME_MINUTES);
        int settleStale = configService.getInt(RoomStatusConfigKeys.SETTLE_STALE_MINUTES);
        Map<Long, StoreFloorDO> floors = floorMapper.selectListOrdered().stream()
                .collect(Collectors.toMap(StoreFloorDO::getId, Function.identity()));

        RoomStatusVOs.StoreRoomStatus result = new RoomStatusVOs.StoreRoomStatus();
        result.setServerTime(now.toEpochMilli());
        result.setOvertimeMinutes(overtime);
        result.setSettleStaleMinutes(settleStale);
        BASE_ALL.forEach(s -> result.getSummary().put(s, 0));
        List<RoomDO> rooms = new ArrayList<>(roomMapper.selectList());
        rooms.sort(Comparator.comparing((RoomDO r) -> {
            StoreFloorDO f = floors.get(r.getFloorId());
            return f == null || f.getSort() == null ? Integer.MAX_VALUE : f.getSort();
        }).thenComparing(r -> r.getSort() == null ? 0 : r.getSort()).thenComparing(RoomDO::getRoomNo));
        Map<Long, List<String>> extra = extraOverlays(now);
        for (RoomDO room : rooms) {
            RoomStatusVOs.RoomStatus s = build(room, floors.get(room.getFloorId()), activities.get(room.getId()), now,
                    overtime, settleStale);
            applyExtraOverlays(s, extra.get(room.getId()));
            result.getRooms().add(s);
            result.getSummary().merge(s.getBaseStatus(), 1, Integer::sum);
        }
        return result;
    }

    static RoomStatusVOs.RoomStatus build(RoomDO room, StoreFloorDO floor, RoomActivityProvider.RoomActivity activity,
                                          Instant now, int overtimeMinutes, int settleStaleMinutes) {
        RoomStatusVOs.RoomStatus s = new RoomStatusVOs.RoomStatus();
        s.setRoomId(room.getId());
        s.setRoomNo(room.getRoomNo());
        s.setRoomName(room.getName());
        s.setRoomType(room.getRoomType());
        s.setSeatCount(room.getSeatCount());
        s.setFloorId(room.getFloorId());
        s.setAreaId(room.getAreaId());
        if (floor != null) {
            s.setFloorNo(floor.getFloorNo());
            s.setFloorName(floor.getName());
        }
        if (activity != null) {
            s.setBaseStatus(usingStatus(room.getRoomType()));
            s.setSessionId(activity.sessionId());
            s.setOccupyingSessionId(activity.occupyingSessionId());
            s.setSessionStatus(activity.sessionStatus());
            s.setBillId(activity.billId());
            s.setGuestCount(activity.guestCount());
            s.setEstimatedDue(activity.estimatedDue());
            s.setPaidAmount(activity.paidAmount());
            s.setCurrency(activity.currency());
            if (activity.openedAtUtc() != null) {
                Instant opened = activity.openedAtUtc().toInstant(ZoneOffset.UTC);
                s.setOpenedAt(opened.toEpochMilli());
                s.setOpenMinutes(Math.max(0, Duration.between(opened, now).toMinutes()));
            }
            if (!Objects.equals(activity.sessionId(), activity.occupyingSessionId())) {
                s.getOverlays().add(OVERLAY_MERGED);
            }
            if ("SETTLING".equals(activity.sessionStatus())) {
                s.getOverlays().add(OVERLAY_SETTLING);
                if (minutesSince(activity.settleStartedAtUtc(), now) >= settleStaleMinutes) {
                    s.getOverlays().add(OVERLAY_SETTLE_STALE);
                }
            } else if (s.getOpenMinutes() != null && s.getOpenMinutes() >= overtimeMinutes) {
                s.getOverlays().add(OVERLAY_OVERTIME);
            }
        } else {
            s.setBaseStatus(BASE_IDLE);
        }
        // 维修停用优先（理论上停用的包房不能开台；若停用前已开台，仍保留会话信息和叠加标记）
        if (room.getStatus() != null && room.getStatus() == 1) {
            s.setBaseStatus(BASE_MAINTENANCE);
        }
        return s;
    }

    /** 其他模块提供的叠加标记（呼叫、预订将至）；某个提供方失败不影响房态 */
    private Map<Long, List<String>> extraOverlays(Instant now) {
        Map<Long, List<String>> result = new HashMap<>();
        overlayProviders.orderedStream().forEach(p -> {
            try {
                p.roomOverlays(now).forEach((roomId, list) -> result.computeIfAbsent(roomId, k -> new ArrayList<>()).addAll(list));
            } catch (RuntimeException ignored) {
                // 叠加标记只是提示，提供方异常时忽略
            }
        });
        return result;
    }

    static void applyExtraOverlays(RoomStatusVOs.RoomStatus s, List<String> overlays) {
        if (overlays == null) {
            return;
        }
        for (String o : overlays) {
            if (!s.getOverlays().contains(o)) {
                s.getOverlays().add(o);
            }
        }
        if (overlays.contains(OVERLAY_RESERVATION_SOON) && BASE_IDLE.equals(s.getBaseStatus())) {
            s.setBaseStatus(BASE_RESERVED);
        }
    }

    static String usingStatus(String roomType) {
        if (RoomTypeEnum.SPA.name().equals(roomType)) {
            return BASE_SPA;
        }
        if (RoomTypeEnum.KTV_SPA.name().equals(roomType)) {
            return BASE_KTV_SPA;
        }
        return BASE_KTV;
    }

    private static long minutesSince(LocalDateTime utc, Instant now) {
        return utc == null ? 0 : Math.max(0, Duration.between(utc.toInstant(ZoneOffset.UTC), now).toMinutes());
    }

}
