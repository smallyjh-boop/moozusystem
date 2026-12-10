package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcCallDO;
import cn.iocoder.yudao.module.store.service.map.RoomOverlayProvider;
import cn.iocoder.yudao.module.store.service.map.RoomStatusService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

/**
 * 房态叠加标记（实现门店模块的 SPI，门店模块不依赖本模块）：
 * 有未完成呼叫 → CALL，其中有超时未接单 → CALL_TIMEOUT；指定包房的预订在 soonMinutes 内开始 → RESERVATION_SOON。
 * 顺带惰性收敛呼叫超时标记与预订超时释放（房态每几秒轮询一次，相当于定时任务）。
 */
@Component
public class SvcRoomOverlayProvider implements RoomOverlayProvider {

    @Resource
    private SvcCallService svcCallService;
    @Resource
    private ReservationService reservationService;
    @Resource
    private SvcContext svcContext;

    @Override
    public Map<Long, List<String>> roomOverlays(Instant now) {
        Map<Long, List<String>> result = new HashMap<>();
        for (SvcCallDO call : svcCallService.activeList()) {
            List<String> list = result.computeIfAbsent(call.getRoomId(), k -> new ArrayList<>());
            add(list, RoomStatusService.OVERLAY_CALL);
            if (Boolean.TRUE.equals(call.getTimedOut()) && SvcCallDO.PENDING.equals(call.getStatus())) {
                add(list, RoomStatusService.OVERLAY_CALL_TIMEOUT);
            }
        }
        reservationService.releaseOverdue();
        for (ReservationDO r : reservationService.upcoming(svcContext.nowUtc())) {
            add(result.computeIfAbsent(r.getRoomId(), k -> new ArrayList<>()), RoomStatusService.OVERLAY_RESERVATION_SOON);
        }
        return result;
    }

    private static void add(List<String> list, String overlay) {
        if (!list.contains(overlay)) {
            list.add(overlay);
        }
    }

}
