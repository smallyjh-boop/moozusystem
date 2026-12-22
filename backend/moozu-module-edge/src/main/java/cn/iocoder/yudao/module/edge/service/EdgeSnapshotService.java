package cn.iocoder.yudao.module.edge.service;

import cn.iocoder.yudao.framework.common.util.collection.CollectionUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;
import cn.iocoder.yudao.module.member.api.BrandMemberTradeApi;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcCallDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderLineDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcCallMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcOrderLineMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcOrderMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.fee.RoomFeeCalculator;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import cn.iocoder.yudao.module.trade.service.rule.RuleService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 门店网关用的会话快照（只读，断网收银的依据）：一次返回本店全部未结会话（消费中 / 结账中）与断网计价所需的配置。
 *
 * <p>固定条数的批量查询（不随包房数增长），在一个可重复读只读事务里读，避免读到"账单已结清、占用段还没关"的中间状态。
 * 并入的会话合在主会话里返回（账单由主会话统一结）。不含任何密钥、手机号等敏感信息。
 */
@Service
public class EdgeSnapshotService {

    @Resource
    private StoreMapper edgeStoreMapper;
    @Resource
    private RoomMapper edgeRoomMapper;
    @Resource
    private RoomSessionMapper edgeSessionMapper;
    @Resource
    private RoomOccupancyMapper edgeOccupancyMapper;
    @Resource
    private BillMapper edgeBillMapper;
    @Resource
    private BillItemMapper edgeBillItemMapper;
    @Resource
    private BillPaymentMapper edgeBillPaymentMapper;
    @Resource
    private ClockOrderMapper edgeClockOrderMapper;
    @Resource
    private SvcOrderMapper edgeSvcOrderMapper;
    @Resource
    private SvcOrderLineMapper edgeSvcOrderLineMapper;
    @Resource
    private SvcCallMapper edgeSvcCallMapper;
    @Resource
    private ReservationMapper edgeReservationMapper;
    @Resource
    private BrandMemberTradeApi edgeMemberApi;
    @Resource
    private RuleService edgeRuleService;
    @Resource
    private RoomFeeCalculator edgeRoomFeeCalculator;
    @Resource
    private MoozuConfigService edgeConfigService;
    @Resource
    private PlatformTransactionManager transactionManager;

    @Data
    public static class Snapshot {
        private long serverTimeMs;
        private Pricing pricing;
        private ClockPolicy clockPolicy;
        private List<Room> rooms = new ArrayList<>();
        private List<Session> sessions = new ArrayList<>();
        /** 未完成的呼叫 */
        private List<Call> calls = new ArrayList<>();
    }

    /** 房费计价：RULE = 门店绑定的已发布规则（与结账同一份）；HOURLY = 门店没绑定规则，按云端配置的每小时单价 */
    @Data
    public static class Pricing {
        private String mode;
        private String ruleId;
        private String timezone;
        private String currency;
        /** 该规则全部已发布版本的原文（JSON 字符串），网关按开台时间选版本 */
        private List<String> ruleSets = new ArrayList<>();
        private long defaultPerHour;
        private Map<String, Long> perHour = Map.of();
    }

    /** 影响断网下钟计费、加钟确认、派钟的钟房配置 */
    @Data
    public static class ClockPolicy {
        private String earlyChargeMode;
        private int earlyToleranceMinutes;
        private boolean requireCustomerConfirm;
        private int confirmTtlMinutes;
        private boolean seatAllowConcurrent;
    }

    @Data
    public static class Room {
        private Long id;
        private String roomNo;
        private String name;
        private String roomType;
        private Integer status;
    }

    @Data
    public static class Session {
        private Long id;
        private String idempotencyKey;
        /** OPEN / SETTLING */
        private String status;
        private Integer guestCount;
        private long openedAtMs;
        /** 当前所在包房（转房后为新包房） */
        private Long roomId;
        private String roomType;
        /** 并入本会话的会话 */
        private List<Long> mergedSessionIds = new ArrayList<>();
        /** 占用段（含转房前的、并入会话的），按开始时间排序 */
        private List<Segment> segments = new ArrayList<>();
        private Long billId;
        private long amountDue;
        private long paidAmount;
        private List<Item> items = new ArrayList<>();
        private List<Payment> payments = new ArrayList<>();
        private Member member;
        /** 已收、还没抵扣的预订定金 */
        private List<Deposit> deposits = new ArrayList<>();
        private List<ClockOrderDO> clockOrders = new ArrayList<>();
        private List<Order> orders = new ArrayList<>();
    }

    @Data
    public static class Segment {
        /** 占用段所属的原会话：并房时各会话分开计价（各房各算再相加） */
        private Long sessionId;
        private Long roomId;
        private String roomType;
        /** 微秒：按小时计价时分钟向下取整，截到毫秒会差一分钟 */
        private long startUs;
        private Long endUs;
    }

    @Data
    public static class Item {
        private Long id;
        private String idempotencyKey;
        private String itemType;
        private String name;
        private Integer quantity;
        private Long unitPrice;
        private Long amount;
        private Long reversesItemId;
        private long createdAtMs;
        private boolean offline;
    }

    @Data
    public static class Payment {
        private Long id;
        private String idempotencyKey;
        private String method;
        private Long amount;
        private long paidAtMs;
        private boolean offline;
    }

    /** 会话绑定会员的计价身份（已按停用、通用范围判定，与结账相同） */
    @Data
    public static class Member {
        private Long id;
        private boolean member;
        private String level;
        private String note;
    }

    @Data
    public static class Deposit {
        private Long reservationId;
        private long amount;
    }

    @Data
    public static class Order {
        private Long id;
        private String idempotencyKey;
        private String channel;
        private Long totalAmount;
        private Long roomId;
        private long placedAtMs;
        private List<SvcOrderLineDO> lines;
    }

    @Data
    public static class Call {
        private Long id;
        private Long sessionId;
        private Long roomId;
        private String callType;
        private String note;
        private String channel;
        private String status;
        private long createdAtMs;
    }

    public Snapshot snapshot() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setReadOnly(true);
        return tx.execute(status -> load());
    }

    private Snapshot load() {
        StoreDO store = edgeStoreMapper.selectById(StoreContextHolder.getRequiredStoreId());
        Snapshot out = new Snapshot();
        out.setServerTimeMs(System.currentTimeMillis());
        out.setPricing(pricing(store));
        out.setClockPolicy(clockPolicy());
        for (RoomDO r : edgeRoomMapper.selectList()) {
            Room room = new Room();
            room.setId(r.getId());
            room.setRoomNo(r.getRoomNo());
            room.setName(r.getName());
            room.setRoomType(r.getRoomType());
            room.setStatus(r.getStatus());
            out.getRooms().add(room);
        }
        for (SvcCallDO c : edgeSvcCallMapper.selectActiveList()) {
            Call call = new Call();
            call.setId(c.getId());
            call.setSessionId(c.getSessionId());
            call.setRoomId(c.getRoomId());
            call.setCallType(c.getCallType());
            call.setNote(c.getNote());
            call.setChannel(c.getChannel());
            call.setStatus(c.getStatus());
            call.setCreatedAtMs(ms(c.getCreatedAtUtc()));
            out.getCalls().add(call);
        }
        List<RoomSessionDO> mains = edgeSessionMapper.selectList(new LambdaQueryWrapperX<RoomSessionDO>()
                .in(RoomSessionDO::getStatus, RoomSessionService.OPEN, RoomSessionService.SETTLING)
                .orderByAsc(RoomSessionDO::getOpenedAtUtc));
        if (!mains.isEmpty()) {
            loadSessions(out, store, mains);
        }
        return out;
    }

    private void loadSessions(Snapshot out, StoreDO store, List<RoomSessionDO> mains) {
        // 会话编号（含并入的）→ 主会话；与结账的"会话组"口径一致（BillService.sessionGroup）
        Map<Long, Session> owner = new LinkedHashMap<>();
        for (RoomSessionDO s : mains) {
            Session v = new Session();
            v.setId(s.getId());
            v.setIdempotencyKey(s.getIdempotencyKey());
            v.setStatus(s.getStatus());
            v.setGuestCount(s.getGuestCount());
            v.setOpenedAtMs(ms(s.getOpenedAtUtc()));
            owner.put(s.getId(), v);
            out.getSessions().add(v);
        }
        for (RoomSessionDO child : edgeSessionMapper.selectList(new LambdaQueryWrapperX<RoomSessionDO>()
                .in(RoomSessionDO::getMergedIntoSessionId, CollectionUtils.convertList(mains, RoomSessionDO::getId)))) {
            Session main = owner.get(child.getMergedIntoSessionId());
            main.getMergedSessionIds().add(child.getId());
            owner.put(child.getId(), main);
        }
        Set<Long> ids = new HashSet<>(owner.keySet());

        for (RoomOccupancyDO o : edgeOccupancyMapper.selectListBySessions(ids)) {
            Session v = owner.get(o.getSessionId());
            Segment seg = new Segment();
            seg.setSessionId(o.getSessionId());
            seg.setRoomId(o.getRoomId());
            seg.setRoomType(o.getRoomType());
            seg.setStartUs(us(o.getStartAtUtc()));
            seg.setEndUs(o.getEndAtUtc() == null ? null : us(o.getEndAtUtc()));
            v.getSegments().add(seg);
            if (o.getSessionId().equals(v.getId()) && (o.getEndAtUtc() == null || v.getRoomId() == null)) {
                v.setRoomId(o.getRoomId());
                v.setRoomType(o.getRoomType());
            }
        }

        Map<Long, Session> byBill = new HashMap<>();
        Set<Long> mainBills = new HashSet<>();
        for (BillDO b : edgeBillMapper.selectList(new LambdaQueryWrapperX<BillDO>().in(BillDO::getSessionId, ids))) {
            Session v = owner.get(b.getSessionId());
            byBill.put(b.getId(), v);
            if (b.getSessionId().equals(v.getId())) {
                mainBills.add(b.getId());
                v.setBillId(b.getId());
                v.setAmountDue(b.getAmountDue());
                v.setPaidAmount(b.getPaidAmount());
            }
        }
        if (!byBill.isEmpty()) {
            for (BillItemDO i : edgeBillItemMapper.selectListByBillIds(byBill.keySet())) {
                Item item = new Item();
                item.setId(i.getId());
                item.setIdempotencyKey(i.getIdempotencyKey());
                item.setItemType(i.getItemType());
                item.setName(i.getName());
                item.setQuantity(i.getQuantity());
                item.setUnitPrice(i.getUnitPrice());
                item.setAmount(i.getAmount());
                item.setReversesItemId(i.getReversesItemId());
                item.setCreatedAtMs(ms(i.getCreatedAtUtc()));
                item.setOffline(TradeOrigin.GATEWAY_OFFLINE.equals(i.getOrigin()));
                byBill.get(i.getBillId()).getItems().add(item);
            }
            for (BillPaymentDO p : edgeBillPaymentMapper.selectList(new LambdaQueryWrapperX<BillPaymentDO>()
                    .in(BillPaymentDO::getBillId, mainBills).eq(BillPaymentDO::getStatus, "SUCCESS")
                    .orderByAsc(BillPaymentDO::getId))) {
                Payment pay = new Payment();
                pay.setId(p.getId());
                pay.setIdempotencyKey(p.getIdempotencyKey());
                pay.setMethod(p.getMethod());
                pay.setAmount(p.getAmount());
                pay.setPaidAtMs(ms(p.getPaidAtUtc()));
                pay.setOffline(TradeOrigin.GATEWAY_OFFLINE.equals(p.getOrigin()));
                byBill.get(p.getBillId()).getPayments().add(pay);
            }
        }

        // 会员计价身份：只看主会话绑定的会员（与结账一致）
        Set<Long> memberIds = new HashSet<>();
        mains.stream().map(RoomSessionDO::getMemberId).filter(Objects::nonNull).forEach(memberIds::add);
        Map<Long, BrandMemberTradeApi.MemberPricing> pricing = edgeMemberApi.pricingAll(memberIds, store.getId());
        for (RoomSessionDO s : mains) {
            BrandMemberTradeApi.MemberPricing mp = s.getMemberId() == null ? null : pricing.get(s.getMemberId());
            if (mp != null) {
                Member m = new Member();
                m.setId(mp.memberId());
                m.setMember(mp.isMember());
                m.setLevel(mp.level());
                m.setNote(mp.note());
                owner.get(s.getId()).setMember(m);
            }
        }

        for (ReservationDO r : edgeReservationMapper.selectList(new LambdaQueryWrapperX<ReservationDO>()
                .in(ReservationDO::getSessionId, ids).eq(ReservationDO::getStatus, ReservationDO.ARRIVED)
                .eq(ReservationDO::getDepositStatus, ReservationDO.DEPOSIT_PAID).orderByAsc(ReservationDO::getId))) {
            Deposit d = new Deposit();
            d.setReservationId(r.getId());
            d.setAmount(r.getDepositAmount());
            owner.get(r.getSessionId()).getDeposits().add(d);
        }

        edgeClockOrderMapper.selectListBySessionIds(ids).forEach(o -> owner.get(o.getSessionId()).getClockOrders().add(o));

        List<SvcOrderDO> orders = edgeSvcOrderMapper.selectListBySessionIds(ids);
        Map<Long, List<SvcOrderLineDO>> lines = orders.isEmpty() ? Map.of() : CollectionUtils.convertMultiMap(
                edgeSvcOrderLineMapper.selectListByOrderIds(CollectionUtils.convertList(orders, SvcOrderDO::getId)),
                SvcOrderLineDO::getOrderId);
        for (SvcOrderDO o : orders) {
            Order order = new Order();
            order.setId(o.getId());
            order.setIdempotencyKey(o.getIdempotencyKey());
            order.setChannel(o.getChannel());
            order.setTotalAmount(o.getTotalAmount());
            order.setRoomId(o.getRoomId());
            order.setPlacedAtMs(ms(o.getPlacedAtUtc()));
            order.setLines(lines.getOrDefault(o.getId(), List.of()));
            owner.get(o.getSessionId()).getOrders().add(order);
        }
    }

    private Pricing pricing(StoreDO store) {
        Pricing p = new Pricing();
        p.setTimezone(store.getTimezone());
        p.setCurrency(store.getCurrency());
        p.setDefaultPerHour(edgeRoomFeeCalculator.getDefaultPerHour());
        p.setPerHour(edgeRoomFeeCalculator.getPerHour());
        p.setMode("HOURLY");
        if (store.getRoomPricingRuleId() != null) {
            p.setMode("RULE");
            p.setRuleId(store.getRoomPricingRuleId());
            p.setRuleSets(CollectionUtils.convertList(edgeRuleService.list(store.getRoomPricingRuleId()),
                    RuleSetDO::getContentJson));
        }
        return p;
    }

    private ClockPolicy clockPolicy() {
        ClockPolicy c = new ClockPolicy();
        c.setEarlyChargeMode(edgeConfigService.getEnum(ClockConfigKeys.EARLY_CHARGE_MODE,
                ClockConfigKeys.EarlyChargeMode.class).name());
        c.setEarlyToleranceMinutes(edgeConfigService.getInt(ClockConfigKeys.EARLY_TOLERANCE_MINUTES));
        c.setRequireCustomerConfirm(edgeConfigService.getBool(ClockConfigKeys.EXTENSION_REQUIRE_CONFIRM));
        c.setConfirmTtlMinutes(edgeConfigService.getInt(ClockConfigKeys.EXTENSION_CONFIRM_TTL_MINUTES));
        c.setSeatAllowConcurrent(edgeConfigService.getBool(ClockConfigKeys.SEAT_ALLOW_CONCURRENT));
        return c;
    }

    private static long ms(LocalDateTime utc) {
        return utc == null ? 0 : utc.toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    static long us(LocalDateTime utc) {
        return ChronoUnit.MICROS.between(LocalDateTime.of(1970, 1, 1, 0, 0), utc);
    }

}
