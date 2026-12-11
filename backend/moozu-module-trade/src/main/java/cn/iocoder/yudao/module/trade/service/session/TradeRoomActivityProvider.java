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
import cn.iocoder.yudao.module.trade.service.bill.BillDueEstimator;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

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
    private BillDueEstimator dueEstimator;
    @Resource
    private TradeClock clock;

    @Override
    public Instant now() {
        return clock.now();
    }

    /**
     * 只读事务：房态每 8 秒轮询一次、一次十几条 SQL，放进同一个连接 / 事务里，
     * 行级安全的租户变量只设一次（SET LOCAL），不再每条 SQL 借还连接各设 / 清一次
     */
    @Override
    @Transactional(readOnly = true)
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

        // 结账会话的账单一次查出，应收预估批量算（原来每间包房各查账单 + 估算 7–8 条 SQL，见 docs/perf-report.md）
        Set<Long> billingIds = new LinkedHashSet<>();
        for (RoomOccupancyDO seg : active) {
            RoomSessionDO occupying = sessions.get(seg.getSessionId());
            if (occupying != null) {
                billingIds.add(sessions.getOrDefault(owner(occupying), occupying).getId());
            }
        }
        Map<Long, BillDO> bills = new HashMap<>();
        billingIds.forEach(id -> bills.put(id, null));
        if (!billingIds.isEmpty()) {
            billMapper.selectList(new LambdaQueryWrapperX<BillDO>().in(BillDO::getSessionId, billingIds))
                    .forEach(b -> bills.putIfAbsent(b.getSessionId(), b));
        }
        Map<Long, Long> estimates = dueEstimator.estimate(bills);
        List<RoomActivity> result = new ArrayList<>();
        for (RoomOccupancyDO seg : active) {
            RoomSessionDO occupying = sessions.get(seg.getSessionId());
            if (occupying == null) {
                continue;
            }
            RoomSessionDO session = sessions.getOrDefault(owner(occupying), occupying);
            BillDO bill = bills.get(session.getId());
            Long estimate = estimates.get(session.getId());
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
