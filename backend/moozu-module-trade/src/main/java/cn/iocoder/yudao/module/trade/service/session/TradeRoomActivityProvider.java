package cn.iocoder.yudao.module.trade.service.session;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.service.map.RoomActivityProvider;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 房态用的包房占用信息（实现门店模块的 SPI）：占用中的占用段（active_room_id 非空）→ 会话 → 结账会话（并房时取目标会话）→ 账单。
 * 门店级，只读。
 */
@Component
public class TradeRoomActivityProvider implements RoomActivityProvider {

    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private BillMapper billMapper;
    @Resource
    private BillService billService;
    @Resource
    private TradeClock clock;

    @Override
    public Instant now() {
        return clock.now();
    }

    @Override
    public List<RoomActivity> activeRooms() {
        List<RoomOccupancyDO> active = occupancyMapper.selectList(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .isNotNull(RoomOccupancyDO::getActiveRoomId));
        if (active.isEmpty()) {
            return List.of();
        }
        Map<Long, RoomSessionDO> sessions = sessionsById(active.stream().map(RoomOccupancyDO::getSessionId).toList());
        // 并房：被并入的会话（MERGED）的包房仍占用，结账会话取目标会话
        Set<Long> ownerIds = new HashSet<>();
        for (RoomSessionDO s : sessions.values()) {
            ownerIds.add(owner(s));
        }
        ownerIds.removeAll(sessions.keySet());
        sessions.putAll(sessionsById(ownerIds));

        Map<Long, BillDO> bills = new HashMap<>();
        Map<Long, Long> estimates = new HashMap<>();
        List<RoomActivity> result = new ArrayList<>();
        for (RoomOccupancyDO seg : active) {
            RoomSessionDO occupying = sessions.get(seg.getSessionId());
            if (occupying == null) {
                continue;
            }
            RoomSessionDO session = sessions.getOrDefault(owner(occupying), occupying);
            BillDO bill = bills.computeIfAbsent(session.getId(), billMapper::selectBySessionId);
            Long estimate = estimates.computeIfAbsent(session.getId(), id -> billService.estimateDue(id, bill));
            result.add(new RoomActivity(seg.getRoomId(), session.getId(), occupying.getId(), session.getStatus(),
                    bill != null ? bill.getId() : null, session.getGuestCount(), session.getOpenedAtUtc(),
                    bill != null ? bill.getSettleStartedAtUtc() : null, estimate,
                    bill != null ? bill.getPaidAmount() : null, bill != null ? bill.getCurrency() : null));
        }
        return result;
    }

    private static Long owner(RoomSessionDO s) {
        return RoomSessionService.MERGED.equals(s.getStatus()) && s.getMergedIntoSessionId() != null
                ? s.getMergedIntoSessionId() : s.getId();
    }

    private Map<Long, RoomSessionDO> sessionsById(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return new HashMap<>();
        }
        return sessionMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(RoomSessionDO::getId, Function.identity(), (a, b) -> a, HashMap::new));
    }

}
