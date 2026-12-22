package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.fee.RoomFeeCalculator;
import cn.iocoder.yudao.module.trade.service.rule.RoomPricingService;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 应收预估的批量版（房态轮询用，只读）：结果与逐个调用 {@link BillService#estimateDue(Long, BillDO)} 完全一致，
 * 但一次房态只查固定几条 SQL（并入会话、账单、明细、占用段、门店各一次），不再每间包房 7–8 条（容量压测 E1 发现的 N+1）。
 */
@Component
public class BillDueEstimator {

    @Resource
    private BillMapper billMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomFeeCalculator feeCalculator;
    @Resource
    private RoomPricingService roomPricingService;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private TradeClock clock;

    /**
     * @param bills 结账会话编号 → 该会话的账单（可为 null）
     * @return 结账会话编号 → 应收预估（与 estimateDue 相同：没有账单为 null；非消费中取已定应收；算不出为 null）
     */
    public Map<Long, Long> estimate(Map<Long, BillDO> bills) {
        Map<Long, Long> result = new HashMap<>();
        List<Long> open = new ArrayList<>();
        bills.forEach((sessionId, bill) -> {
            if (bill == null) {
                result.put(sessionId, null);
            } else if (!RoomSessionService.OPEN.equals(bill.getStatus())) {
                result.put(sessionId, bill.getAmountDue());
            } else {
                open.add(sessionId);
            }
        });
        if (open.isEmpty()) {
            return result;
        }
        try {
            LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
            // 会话组 = 会话本身 + 并入它的会话
            Map<Long, List<Long>> groups = new LinkedHashMap<>();
            open.forEach(id -> groups.put(id, new ArrayList<>(List.of(id))));
            for (RoomSessionDO child : sessionMapper.selectList(new LambdaQueryWrapperX<RoomSessionDO>()
                    .in(RoomSessionDO::getMergedIntoSessionId, open))) {
                List<Long> g = groups.get(child.getMergedIntoSessionId());
                if (g != null) {
                    g.add(child.getId());
                }
            }
            Set<Long> allSessions = groups.values().stream().flatMap(List::stream).collect(Collectors.toSet());
            Map<Long, Long> billIdBySession = billMapper.selectList(new LambdaQueryWrapperX<BillDO>()
                            .in(BillDO::getSessionId, allSessions)).stream()
                    .collect(Collectors.toMap(BillDO::getSessionId, BillDO::getId, (a, b) -> a));
            Map<Long, List<BillItemDO>> itemsByBill = billIdBySession.isEmpty() ? Map.of()
                    : itemMapper.selectListByBillIds(billIdBySession.values()).stream()
                    .collect(Collectors.groupingBy(BillItemDO::getBillId));
            Map<Long, List<RoomOccupancyDO>> segsBySession = occupancyMapper.selectListBySessions(allSessions).stream()
                    .collect(Collectors.groupingBy(RoomOccupancyDO::getSessionId));
            StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
            for (Map.Entry<Long, List<Long>> e : groups.entrySet()) {
                result.put(e.getKey(), estimateOne(e.getValue(), billIdBySession, itemsByBill, segsBySession, store, nowUtc));
            }
        } catch (RuntimeException e) {
            open.forEach(id -> result.putIfAbsent(id, null));
        }
        return result;
    }

    private Long estimateOne(List<Long> sessionIds, Map<Long, Long> billIdBySession, Map<Long, List<BillItemDO>> itemsByBill,
                             Map<Long, List<RoomOccupancyDO>> segsBySession, StoreDO store, LocalDateTime nowUtc) {
        try {
            List<BillItemDO> items = new ArrayList<>();
            List<RoomOccupancyDO> segments = new ArrayList<>();
            for (Long sid : sessionIds) {
                Long billId = billIdBySession.get(sid);
                if (billId != null) {
                    items.addAll(itemsByBill.getOrDefault(billId, List.of()));
                }
                segments.addAll(segsBySession.getOrDefault(sid, List.of()));
            }
            segments.sort(Comparator.comparing(RoomOccupancyDO::getStartAtUtc));
            long itemSum = items.stream().mapToLong(BillItemDO::getAmount).reduce(0L, Math::addExact);
            long fee = 0;
            if (store.getRoomPricingRuleId() != null) {
                RoomPricingService.Result priced = roomPricingService.price(store, sessionIds.get(0), segments, nowUtc,
                        BillService.goodsAmountOf(items));
                for (RoomPricingService.Line line : priced.getRoomLines()) {
                    fee = Math.addExact(fee, line.getAmount());
                }
                fee = fee - priced.getDiscountAmount() + priced.getMinChargeTopUp();
            } else {
                for (RoomOccupancyDO seg : segments) {
                    LocalDateTime end = seg.getEndAtUtc() != null ? seg.getEndAtUtc() : nowUtc;
                    fee = Math.addExact(fee, feeCalculator.fee(seg.getRoomType(), seg.getStartAtUtc(), end));
                }
            }
            return Math.max(0, Math.addExact(itemSum, fee));
        } catch (RuntimeException e) {
            return null;
        }
    }

}
