package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderLineDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcProductDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcTicketDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcOrderLineMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcOrderMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcTicketMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 点单（顾客扫码与员工代下单同一路径）：校验会话在消费中 → 按门店可售菜单报价（门店价优先、售罄拒绝）→
 * 同一事务内插点单 + 明细、经 {@link BillService#addItem} 写入当前账单（幂等键 svc:点单号:行号，账单头行锁与结账互斥）、
 * 按档口拆出品单；提交后调用打印扩展点。
 *
 * 幂等：同一幂等键只会产生一张点单（唯一键兜底：并发重放时后到者插点单撞唯一键 → 整个事务回滚 → 返回先到者的点单）。
 */
@Service
public class SvcOrderService {

    /** 网关离线重放的点单：出品单离线时已由店内网关本地打印，重放时不再打印，标记已打印（打印引用 = 本值） */
    public static final String PRINTED_BY_GATEWAY = "gateway-offline";

    @Resource
    private SvcOrderMapper svcOrderMapper;
    @Resource
    private SvcOrderLineMapper svcOrderLineMapper;
    @Resource
    private SvcTicketMapper svcTicketMapper;
    @Resource
    private SvcMenuService svcMenuService;
    @Resource
    private SvcSessionResolver svcSessionResolver;
    @Resource
    private SvcContext svcContext;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private BillService billService;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private ObjectProvider<SvcTicketPrinter> svcTicketPrinters;

    public record LineInput(Long skuId, int quantity) {}

    @Data
    public static class OrderView {
        private SvcOrderDO order;
        private List<SvcOrderLineDO> lines = new ArrayList<>();
        private List<SvcTicketDO> tickets = new ArrayList<>();
    }

    /**
     * 下单。
     *
     * @param sessionId    会话（顾客令牌绑定的会话 / 员工选择的会话）；并房后写入目标会话
     * @param channel      GUEST / STAFF
     * @param guestTokenId 顾客令牌（员工代下单为空）
     * @param operator     员工（顾客下单为空）
     */
    public OrderView place(Long sessionId, List<LineInput> lines, String remark, String channel, Long guestTokenId,
                           Long operator, String idempotencyKey) {
        return doPlace(sessionId, lines, remark, channel, guestTokenId, operator, idempotencyKey, null);
    }

    /**
     * 店内网关离线期间的点单，恢复后重放（门店网关模块调用；业务时间由调用方固定为网关记录的发生时间）。
     * 与 {@link #place} 同一路径（报价、写账、拆出品单、幂等），只是不再打印。
     */
    public OrderView placeReplayed(Long sessionId, List<LineInput> lines, String remark, String channel,
                                   String idempotencyKey) {
        return placeReplayed(sessionId, lines, remark, channel, idempotencyKey, null);
    }

    /** 同上，带操作人（员工断网页代客点单，H2） */
    public OrderView placeReplayed(Long sessionId, List<LineInput> lines, String remark, String channel,
                                   String idempotencyKey, Long operator) {
        return doPlace(sessionId, lines, remark, channel, null, operator, idempotencyKey, PRINTED_BY_GATEWAY);
    }

    private OrderView doPlace(Long sessionId, List<LineInput> lines, String remark, String channel, Long guestTokenId,
                              Long operator, String idempotencyKey, String printedRef) {
        SvcOrderDO existing = svcOrderMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return view(existing);
        }
        if (lines == null || lines.isEmpty()) {
            throw exception(ORDER_EMPTY);
        }
        int maxQty = configService.getInt(SvcConfigKeys.ORDER_MAX_QUANTITY);
        for (LineInput l : lines) {
            if (l.skuId() == null || l.quantity() < 1 || l.quantity() > maxQty) {
                throw exception(ORDER_QUANTITY_INVALID, maxQty);
            }
        }
        RoomSessionDO session = svcSessionResolver.openBillingSession(sessionId);
        if (session == null) {
            throw exception(SESSION_NOT_OPEN);
        }
        BillDO bill = billService.getBillBySession(session.getId());
        if (bill == null) {
            throw exception(SESSION_NOT_OPEN);
        }
        Long roomId = svcSessionResolver.currentRoomId(sessionId);
        if (roomId == null) {
            roomId = svcSessionResolver.currentRoomId(session.getId());
        }
        if (roomId == null) {
            throw exception(SESSION_NOT_OPEN);
        }
        StoreDO store = svcContext.store();
        Map<Long, SvcMenuService.SellableSku> menu = svcMenuService.sellable(lines.stream().map(LineInput::skuId).distinct().toList());
        List<SvcOrderLineDO> rows = new ArrayList<>();
        // 行号 → 商品编号：写账单明细时带上（SVC_PRODUCT），次卡按它匹配适用项
        Map<Integer, Long> productIdByLine = new HashMap<>();
        long total = 0;
        int no = 1;
        for (LineInput l : lines) {
            SvcMenuService.SellableSku s = menu.get(l.skuId());
            if (s == null) {
                throw exception(SKU_UNAVAILABLE, String.valueOf(l.skuId()));
            }
            if (s.soldOut()) {
                throw exception(SKU_SOLD_OUT, s.productName() + "（" + s.specName() + "）");
            }
            if (!s.currency().equals(store.getCurrency())) {
                throw exception(SKU_CURRENCY_MISMATCH, s.currency(), store.getCurrency());
            }
            SvcOrderLineDO row = new SvcOrderLineDO();
            row.setLineNo(no++);
            row.setSkuId(s.skuId());
            row.setProductName(s.productName());
            row.setSpecName(s.specName());
            row.setQuantity(l.quantity());
            row.setUnitPrice(s.price());
            row.setAmount(Math.multiplyExact(s.price(), (long) l.quantity()));
            row.setStation(s.station());
            productIdByLine.put(row.getLineNo(), s.productId());
            rows.add(row);
            total = Math.addExact(total, row.getAmount());
        }
        RoomDO room = roomMapper.selectById(roomId);
        Long finalRoomId = roomId;
        long finalTotal = total;
        List<SvcTicketDO> tickets = new ArrayList<>();
        SvcOrderDO order;
        try {
            order = transactionTemplate.execute(tx -> {
                LocalDateTime now = svcContext.nowUtc();
                SvcOrderDO o = new SvcOrderDO();
                o.setId(IdWorker.getId());
                o.setSessionId(session.getId());
                o.setRoomId(finalRoomId);
                o.setChannel(channel);
                o.setStatus(SvcOrderDO.PLACED);
                o.setTotalAmount(finalTotal);
                o.setCurrency(store.getCurrency());
                o.setBusinessDate(bill.getBusinessDate());
                o.setPlacedAtUtc(now);
                o.setGuestTokenId(guestTokenId);
                o.setOperatorUserId(operator);
                o.setRemark(StrUtil.trimToNull(remark));
                o.setIdempotencyKey(idempotencyKey);
                // 先插点单（同一幂等键的并发请求在唯一键上排队，后到者失败回滚，不会重复写账）
                svcOrderMapper.insert(o);
                for (SvcOrderLineDO row : rows) {
                    // 账单明细只追加；账单头 OPEN 条件更新 = 行锁，与结账互斥（结账中 / 已结清则整单失败）
                    BillItemDO item = billService.addItem(session.getId(), BillService.TYPE_PRODUCT,
                            row.getProductName() + "（" + row.getSpecName() + "）", row.getQuantity(), row.getUnitPrice(),
                            BillService.REF_SVC_PRODUCT, productIdByLine.get(row.getLineNo()),
                            "svc:" + o.getId() + ":" + row.getLineNo());
                    row.setOrderId(o.getId());
                    row.setBillItemId(item.getId());
                    svcOrderLineMapper.insert(row);
                }
                Map<String, List<SvcOrderLineDO>> byStation = rows.stream()
                        .filter(r -> !SvcProductDO.STATION_NONE.equals(r.getStation()))
                        .collect(Collectors.groupingBy(SvcOrderLineDO::getStation, TreeMap::new, Collectors.toList()));
                byStation.forEach((station, stationLines) -> {
                    SvcTicketDO t = new SvcTicketDO();
                    t.setOrderId(o.getId());
                    t.setRoomId(finalRoomId);
                    t.setStation(station);
                    t.setContent(ticketContent(room, o, stationLines));
                    t.setStatus(SvcTicketDO.PENDING);
                    t.setCreatedAtUtc(now);
                    svcTicketMapper.insert(t);
                    tickets.add(t);
                });
                return o;
            });
        } catch (DuplicateKeyException e) {
            SvcOrderDO winner = svcOrderMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return view(winner);
            }
            throw exception(ORDER_IDEMPOTENCY_CONFLICT);
        }
        if (printedRef == null) {
            print(tickets, order);
        } else {
            LocalDateTime printedAt = svcContext.nowUtc();
            tickets.forEach(t -> svcTicketMapper.markPrinted(t.getId(), printedAt, printedRef));
        }
        return view(order);
    }

    static String ticketContent(RoomDO room, SvcOrderDO order, List<SvcOrderLineDO> lines) {
        StringBuilder sb = new StringBuilder();
        sb.append("包房 ").append(room != null ? room.getRoomNo() : String.valueOf(order.getRoomId()))
                .append("｜").append(SvcOrderDO.CHANNEL_GUEST.equals(order.getChannel()) ? "扫码" : "代下单")
                .append("｜单号 ").append(order.getId()).append('\n');
        for (SvcOrderLineDO l : lines) {
            sb.append(l.getProductName()).append("（").append(l.getSpecName()).append("） × ").append(l.getQuantity()).append('\n');
        }
        if (order.getRemark() != null) {
            sb.append("备注：").append(order.getRemark()).append('\n');
        }
        String s = sb.toString();
        return s.length() > 2000 ? s.substring(0, 2000) : s;
    }

    /** 提交后打印（扩展点）：失败或没有打印机时保持待出品 */
    private void print(List<SvcTicketDO> tickets, SvcOrderDO order) {
        SvcTicketPrinter printer = svcTicketPrinters.getIfAvailable();
        if (printer == null) {
            return;
        }
        for (SvcTicketDO t : tickets) {
            try {
                String ref = printer.print(t, order);
                if (ref != null) {
                    svcTicketMapper.markPrinted(t.getId(), svcContext.nowUtc(), ref);
                }
            } catch (RuntimeException ignored) {
                // 打印失败不影响点单，出品单留在待出品列表里补打
            }
        }
    }

    // ==================== 查询 ====================

    public OrderView view(SvcOrderDO order) {
        OrderView v = new OrderView();
        v.setOrder(order);
        v.setLines(svcOrderLineMapper.selectListByOrderIds(List.of(order.getId())));
        v.setTickets(svcTicketMapper.selectListByOrderId(order.getId()));
        return v;
    }

    public SvcOrderDO get(Long id) {
        return svcOrderMapper.selectById(id);
    }

    /** 会话（含并入它的会话）的点单 */
    public List<OrderView> listBySession(Long sessionId) {
        RoomSessionDO billing = svcSessionResolver.billingSession(sessionId);
        List<Long> ids = billing == null ? List.of(sessionId) : billService.getSessionGroup(billing.getId());
        List<SvcOrderDO> orders = svcOrderMapper.selectListBySessionIds(ids);
        if (orders.isEmpty()) {
            return List.of();
        }
        Map<Long, List<SvcOrderLineDO>> lines = svcOrderLineMapper.selectListByOrderIds(orders.stream().map(SvcOrderDO::getId).toList())
                .stream().collect(Collectors.groupingBy(SvcOrderLineDO::getOrderId));
        return orders.stream().map(o -> {
            OrderView v = new OrderView();
            v.setOrder(o);
            v.setLines(lines.getOrDefault(o.getId(), List.of()));
            return v;
        }).toList();
    }

    /**
     * 这些会话的点单里还没出品完成（PENDING / PRINTED）的出品单数（E4 顾客自助结账前检查：未出品不能自助结账）。
     */
    public long countUndeliveredTickets(Collection<Long> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return 0;
        }
        List<Long> orderIds = svcOrderMapper.selectListBySessionIds(sessionIds).stream().map(SvcOrderDO::getId).toList();
        if (orderIds.isEmpty()) {
            return 0;
        }
        return svcTicketMapper.selectCountUndeliveredByOrderIds(orderIds);
    }

    // ==================== 出品 ====================

    public List<SvcTicketDO> tickets(String station, boolean includeDone) {
        List<String> statuses = includeDone ? List.of(SvcTicketDO.PENDING, SvcTicketDO.PRINTED, SvcTicketDO.DONE)
                : List.of(SvcTicketDO.PENDING, SvcTicketDO.PRINTED);
        return svcTicketMapper.selectListByStation(StrUtil.isBlank(station) ? null : station.toUpperCase(), statuses);
    }

    // ==================== 出品单异步打印确认（G3，供 SvcTicketPrinter 实现用） ====================

    /** 出品单已下发给打印端（如门店网关），记任务号，等待确认；仍是待出品 */
    public void markTicketDispatched(Long ticketId, String ref) {
        svcTicketMapper.markDispatched(ticketId, ref);
    }

    /** 打印端确认已打印（幂等；已出品完成 / 已标记的不变） */
    public boolean confirmTicketPrinted(Long ticketId, String ref) {
        return svcTicketMapper.markPrinted(ticketId, svcContext.nowUtc(), ref) == 1;
    }

    /** 已下发、未确认的出品单（任务号前缀 refPrefix，创建于 minAgeMs 到 maxAgeMs 之前，每次最多 50 张），供打印端重发 */
    public List<SvcTicketDO> listUnconfirmedTickets(String refPrefix, long minAgeMs, long maxAgeMs) {
        LocalDateTime now = svcContext.nowUtc();
        return svcTicketMapper.selectListUnconfirmed(refPrefix, now.minusNanos(maxAgeMs * 1_000_000L),
                now.minusNanos(minAgeMs * 1_000_000L));
    }

    /** 补打 / 手工标记已打印 */
    public SvcTicketDO markPrinted(Long ticketId, String ref) {
        SvcTicketDO t = validateTicket(ticketId);
        if (svcTicketMapper.markPrinted(ticketId, svcContext.nowUtc(), StrUtil.blankToDefault(ref, "manual")) != 1
                && !SvcTicketDO.PRINTED.equals(t.getStatus())) {
            throw exception(TICKET_STATUS_INVALID, t.getStatus(), "标记已打印");
        }
        return svcTicketMapper.selectById(ticketId);
    }

    /** 出品完成（幂等） */
    public SvcTicketDO markDone(Long ticketId) {
        SvcTicketDO t = validateTicket(ticketId);
        if (SvcTicketDO.DONE.equals(t.getStatus())) {
            return t;
        }
        if (svcTicketMapper.markDone(ticketId, svcContext.nowUtc()) != 1) {
            throw exception(TICKET_STATUS_INVALID, svcTicketMapper.selectById(ticketId).getStatus(), "出品");
        }
        return svcTicketMapper.selectById(ticketId);
    }

    private SvcTicketDO validateTicket(Long ticketId) {
        SvcTicketDO t = svcTicketMapper.selectById(ticketId);
        if (t == null) {
            throw exception(TICKET_NOT_EXISTS);
        }
        return t;
    }

}
