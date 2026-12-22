package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Supplier;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 线上预订（顾客小程序自助，I1）：可订门店、按日期 / 人数查可订时段与房型、下单、我的预订、取消、定金到账。
 * 与店员登记的预订同一张表、同一把门店预订锁；系统自动确认，店员不用操作。规则见 {@link SvcConfigKeys} 的 online 各项。
 *
 * <h3>能不能订</h3>
 * 某时段某房型：可用包房 = 正常包房 − 该时段已分给别的预订的 − 正在使用且预计到那时还没空出来的；
 * 再看"还没分房的预订 + 本次"按人数能否全部安排下（坐得下）。只对外返回有房 / 紧张 / 已满，不返回包房号、占用和别人的预订。
 *
 * <h3>本人与隔离</h3>
 * 一律按顾客令牌里的全局账号查，账号为空直接视为没有；跨门店只读本人的预订（租户隔离 + RLS 仍生效），写入切到预订所在门店。
 */
@Service
public class OnlineReservationService {

    public static final int SLOT_STEP_MINUTES = 30;
    /** 正在使用的包房至少认为还要用这么久 */
    static final int OCCUPIED_MIN_MINUTES = 60;
    static final String LEVEL_AVAILABLE = "AVAILABLE";
    static final String LEVEL_FEW = "FEW";
    static final String LEVEL_FULL = "FULL";

    @Resource
    private ReservationService reservationService;
    @Resource
    private ReservationMapper reservationMapper;
    @Resource
    private SvcContext svcContext;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private StoreMapper svcStoreMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private RoomOccupancyMapper svcRoomOccupancyMapper;
    @Resource
    private MoozuJobLock moozuJobLock;
    @Resource
    private TransactionTemplate transactionTemplate;

    /** 顾客（来自已校验的登录令牌，不收客户端传的编号） */
    public record Guest(Long accountId, Long memberId, String openId) {
    }

    /** 门店的线上预订规则（当前生效值） */
    public record Rules(boolean enabled, int minAdvanceMinutes, int maxAdvanceDays, int firstStartHour, int lastStartHour,
                        int durationMinutes, int maxActive, boolean depositRequired, int noShowDeposit, int noShowBlock,
                        int noShowWindowDays, int unpaidHoldMinutes, int holdMinutes, int freeCancelMinutes,
                        boolean forfeitOnNoShow) {
    }

    @Data
    public static class StoreView {
        private Long storeId;
        private String name;
        private String address;
        private String phone;
        private String timezone;
        private String currency;
    }

    @Data
    public static class TypeView {
        private String roomType;
        /** 最多几人（只有足疗房按客位数限制）；空 = 不限 */
        private Integer maxGuests;
        /** 本次要付的定金；0 = 不用付 */
        private long depositAmount;
    }

    @Data
    public static class SlotView {
        /** 门店当地时间，如 2026-12-24T19:00 */
        private String startLocal;
        private String endLocal;
        /** 房型 → AVAILABLE 有房 / FEW 紧张 / FULL 已满 */
        private Map<String, String> levels;
    }

    @Data
    public static class AvailabilityView {
        private StoreView store;
        private LocalDate date;
        /** 可选的营业日范围 */
        private LocalDate firstDate;
        private LocalDate lastDate;
        private List<TypeView> types;
        private List<SlotView> slots;
        private int holdMinutes;
        private int freeCancelMinutes;
        private int unpaidHoldMinutes;
        private boolean forfeitOnNoShow;
    }

    /** 顾客看到的自己的预订（不含店员填写的原因、操作人等内部信息） */
    @Data
    public static class MyReservation {
        private Long id;
        private String reservationNo;
        private StoreView store;
        private String roomType;
        /** 店员指定 / 已到店才有；系统提前分的房可能调整，不提前告诉顾客 */
        private String roomNo;
        private String startLocal;
        private String endLocal;
        /** 最晚到店时间（门店当地），过后自动释放 */
        private String holdUntilLocal;
        private int guestCount;
        private String guestName;
        private String remark;
        private String status;
        private String cancelType;
        private long depositAmount;
        private String currency;
        private String depositStatus;
        /** 付定金剩余秒数；不需要付时为空 */
        private Long payRemainingSeconds;
        private boolean cancellable;
        /** 现在取消，已付定金是否退 */
        private boolean refundIfCancel;
        /** 在这之前取消退定金（门店当地）；空 = 到店前随时可退 */
        private String freeCancelUntilLocal;
        private boolean forfeitOnNoShow;
    }

    public record CreateCmd(Long storeId, String roomType, LocalDateTime startLocal, int guestCount, String guestName,
                            String remark) {
    }

    // ==================== 门店与可订时段 ====================

    /** 本品牌营业中、已开启线上预订的门店 */
    public List<StoreView> stores() {
        return svcStoreMapper.selectList().stream().filter(OnlineReservationService::open)
                .filter(s -> StoreUtils.execute(s.getId(), () -> configService.getBool(SvcConfigKeys.ONLINE_ENABLED)))
                .sorted(Comparator.comparing(StoreDO::getName, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(OnlineReservationService::storeView).toList();
    }

    /** @param accountId 已登录顾客的账号（用来提示是否要付定金），未登录为空 */
    public AvailabilityView availability(Long storeId, LocalDate date, int guests, Long accountId) {
        StoreDO store = requireOnlineStore(storeId);
        return StoreUtils.execute(store.getId(), () -> {
            Rules rules = requireEnabled();
            LocalDateTime now = svcContext.nowUtc();
            LocalDate today = BusinessDayUtils.businessDate(store, SvcContext.toInstant(now));
            LocalDate day = date == null ? today : date;
            AvailabilityView v = new AvailabilityView();
            v.setStore(storeView(store));
            v.setDate(day);
            v.setFirstDate(today);
            v.setLastDate(today.plusDays(rules.maxAdvanceDays()));
            v.setHoldMinutes(rules.holdMinutes());
            v.setFreeCancelMinutes(rules.freeCancelMinutes());
            v.setUnpaidHoldMinutes(rules.unpaidHoldMinutes());
            v.setForfeitOnNoShow(rules.forfeitOnNoShow());
            boolean needDeposit = depositRequired(rules, noShows(accountId, rules, now));
            Map<String, List<RoomDO>> rooms = roomsByType();
            List<TypeView> types = new ArrayList<>();
            for (RoomTypeEnum type : RoomTypeEnum.values()) {
                List<RoomDO> list = rooms.getOrDefault(type.name(), List.of());
                int max = list.stream().mapToInt(ReservationService::seats).max().orElse(0);
                if (max >= guests) {
                    TypeView t = new TypeView();
                    t.setRoomType(type.name());
                    t.setMaxGuests(max == Integer.MAX_VALUE ? null : max);
                    t.setDepositAmount(needDeposit ? configService.getLong(SvcConfigKeys.ONLINE_DEPOSIT_PREFIX + type.name()) : 0);
                    types.add(t);
                }
            }
            v.setTypes(types);
            v.setSlots(slots(store, rules, day, now, guests, rooms, types));
            return v;
        });
    }

    private List<SlotView> slots(StoreDO store, Rules rules, LocalDate day, LocalDateTime now, int guests,
                                 Map<String, List<RoomDO>> rooms, List<TypeView> types) {
        List<LocalDateTime> starts = slotStarts(rules, day, BusinessDayUtils.businessDate(store, SvcContext.toInstant(now)),
                SvcContext.toLocal(store, now));
        if (starts.isEmpty() || types.isEmpty()) {
            return List.of();
        }
        reservationService.releaseOverdue();
        LocalDateTime from = SvcContext.toUtc(store, starts.get(0));
        LocalDateTime to = SvcContext.toUtc(store, starts.get(starts.size() - 1)).plusMinutes(rules.durationMinutes());
        List<ReservationDO> active = reservationMapper.selectActiveOverlapping(from, to);
        Map<Long, LocalDateTime> busy = busyUntil(rules, now);
        List<SlotView> out = new ArrayList<>();
        for (LocalDateTime start : starts) {
            LocalDateTime s = SvcContext.toUtc(store, start);
            LocalDateTime e = s.plusMinutes(rules.durationMinutes());
            Map<String, String> levels = new LinkedHashMap<>();
            for (TypeView t : types) {
                levels.put(t.getRoomType(), level(remaining(rooms.get(t.getRoomType()), t.getRoomType(), active, busy, s, e, guests)));
            }
            SlotView v = new SlotView();
            v.setStartLocal(start.toString());
            v.setEndLocal(SvcContext.toLocal(store, e).toString());
            v.setLevels(levels);
            out.add(v);
        }
        return out;
    }

    /** 某营业日可选的开始时间（门店当地）：整点起每 30 分钟一档，去掉不够提前的；营业日不在可订范围返回空 */
    static List<LocalDateTime> slotStarts(Rules rules, LocalDate day, LocalDate today, LocalDateTime nowLocal) {
        if (day.isBefore(today) || day.isAfter(today.plusDays(rules.maxAdvanceDays()))) {
            return List.of();
        }
        LocalDateTime earliest = nowLocal.plusMinutes(rules.minAdvanceMinutes());
        List<LocalDateTime> out = new ArrayList<>();
        LocalDateTime last = day.atStartOfDay().plusHours(rules.lastStartHour());
        for (LocalDateTime t = day.atStartOfDay().plusHours(rules.firstStartHour()); !t.isAfter(last); t = t.plusMinutes(SLOT_STEP_MINUTES)) {
            if (!t.isBefore(earliest)) {
                out.add(t);
            }
        }
        return out;
    }

    /** 开始时间是否是可选的一档（跨零点的档属于前一个营业日） */
    static boolean slotAllowed(Rules rules, LocalDateTime start, LocalDate today, LocalDateTime nowLocal) {
        return slotStarts(rules, start.toLocalDate(), today, nowLocal).contains(start)
                || slotStarts(rules, start.toLocalDate().minusDays(1), today, nowLocal).contains(start);
    }

    /** 正在使用的包房 → 预计用到什么时候：开台 + 单次时长，且至少从现在起 1 小时 */
    private Map<Long, LocalDateTime> busyUntil(Rules rules, LocalDateTime now) {
        Map<Long, LocalDateTime> m = new HashMap<>();
        for (RoomOccupancyDO o : svcRoomOccupancyMapper.selectList(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .isNotNull(RoomOccupancyDO::getActiveRoomId))) {
            LocalDateTime expected = o.getStartAtUtc().plusMinutes(rules.durationMinutes());
            LocalDateTime least = now.plusMinutes(OCCUPIED_MIN_MINUTES);
            m.put(o.getRoomId(), expected.isAfter(least) ? expected : least);
        }
        return m;
    }

    /** 该时段该房型还能再接几单同样人数的预订（最多数到 3） */
    private static int remaining(List<RoomDO> rooms, String roomType, List<ReservationDO> active, Map<Long, LocalDateTime> busy,
                                 LocalDateTime start, LocalDateTime end, int guests) {
        Set<Long> taken = new HashSet<>();
        List<Integer> demands = new ArrayList<>();
        for (ReservationDO r : active) {
            if (!r.getStartUtc().isBefore(end) || !r.getEndUtc().isAfter(start)) {
                continue;
            }
            if (r.getRoomId() != null) {
                taken.add(r.getRoomId());
            } else if (roomType.equals(r.getRoomType())) {
                demands.add(r.getGuestCount());
            }
        }
        List<Integer> seats = (rooms == null ? List.<RoomDO>of() : rooms).stream()
                .filter(x -> !taken.contains(x.getId()))
                .filter(x -> busy.get(x.getId()) == null || !busy.get(x.getId()).isAfter(start))
                .map(ReservationService::seats).toList();
        int n = 0;
        while (n < 3) {
            demands.add(guests);
            if (!fits(seats, demands, guests)) {
                break;
            }
            n++;
        }
        return n;
    }

    /**
     * 每单一间、按人数能否全部安排下。店员登记的人数可能超过房型上限（坐不下也接了），这种按最大的房算；
     * 本次人数必须真的有房坐得下。
     */
    static boolean fits(List<Integer> seats, List<Integer> demands, int guests) {
        int max = seats.stream().mapToInt(Integer::intValue).max().orElse(0);
        if (demands.size() > seats.size() || guests > max) {
            return false;
        }
        List<Integer> d = demands.stream().map(x -> Math.min(x == null ? 1 : x, max)).sorted(Comparator.reverseOrder()).toList();
        for (int i = 0; i < d.size(); i++) {
            int need = d.get(i);
            if (seats.stream().filter(x -> x >= need).count() < i + 1) {
                return false;
            }
        }
        return true;
    }

    static String level(int remaining) {
        return remaining <= 0 ? LEVEL_FULL : remaining < 3 ? LEVEL_FEW : LEVEL_AVAILABLE;
    }

    // ==================== 下单 ====================

    /**
     * 下单（自动确认）。同一顾客并发下单按账号串行（跨门店的有效数上限才准），同一门店由预订锁串行（最后一间只有一个人订到）；
     * 幂等键按账号隔离，重复点返回同一单。
     *
     * @param canPayOnline 本店能否线上收款（要付定金但不能收款时拒绝，不留付不了钱的预订）
     */
    public MyReservation create(Guest guest, CreateCmd cmd, String idempotencyKey, Supplier<Boolean> canPayOnline) {
        StoreDO store = requireOnlineStore(cmd.storeId());
        String key = "m" + guest.accountId() + ":" + idempotencyKey;
        return StoreUtils.execute(store.getId(), () -> {
            ReservationDO existing = reservationMapper.selectByIdempotencyKey(key);
            if (existing != null) {
                return view(existing, store);
            }
            Rules rules = requireEnabled();
            return moozuJobLock.callExclusive("reservation:guest:" + TenantContextHolder.getRequiredTenantId() + ":" + guest.accountId(),
                    Duration.ofSeconds(10), Duration.ofSeconds(30), () -> doCreate(guest, cmd, key, canPayOnline, store, rules));
        });
    }

    private MyReservation doCreate(Guest guest, CreateCmd cmd, String key, Supplier<Boolean> canPayOnline, StoreDO store, Rules rules) {
        ReservationDO existing = reservationMapper.selectByIdempotencyKey(key);
        if (existing != null) {
            return view(existing, store);
        }
        LocalDateTime now = svcContext.nowUtc();
        LocalDate today = BusinessDayUtils.businessDate(store, SvcContext.toInstant(now));
        if (!slotAllowed(rules, cmd.startLocal(), today, SvcContext.toLocal(store, now))) {
            throw exception(ONLINE_SLOT_INVALID);
        }
        if (Arrays.stream(RoomTypeEnum.values()).noneMatch(t -> t.name().equals(cmd.roomType()))) {
            throw exception(ROOM_NOT_EXISTS);
        }
        long noShows = noShows(guest.accountId(), rules, now);
        if (rules.noShowBlock() > 0 && noShows >= rules.noShowBlock()) {
            throw exception(ONLINE_BLOCKED);
        }
        Long booked = StoreUtils.executeIgnore((Supplier<Long>) () -> reservationMapper.selectCountBooked(guest.accountId(), now));
        if (booked != null && booked >= rules.maxActive()) {
            throw exception(ONLINE_LIMIT, booked);
        }
        long deposit = depositRequired(rules, noShows)
                ? configService.getLong(SvcConfigKeys.ONLINE_DEPOSIT_PREFIX + cmd.roomType()) : 0;
        if (deposit > 0 && !Boolean.TRUE.equals(canPayOnline.get())) {
            throw exception(ONLINE_PAY_UNAVAILABLE);
        }
        LocalDateTime start = SvcContext.toUtc(store, cmd.startLocal());
        LocalDateTime end = start.plusMinutes(rules.durationMinutes());
        ReservationDO r = new ReservationDO();
        r.setReservationNo(SvcContext.newNo("R", cmd.startLocal().toLocalDate()));
        r.setSource(ReservationDO.SOURCE_MINI_APP);
        r.setOpenId(guest.openId());
        r.setBookedAtUtc(now);
        r.setRoomType(cmd.roomType());
        r.setAccountId(guest.accountId());
        r.setMemberId(guest.memberId());
        r.setGuestName(StrUtil.blankToDefault(StrUtil.trim(cmd.guestName()), "小程序顾客"));
        r.setGuestCount(cmd.guestCount());
        r.setBusinessDate(BusinessDayUtils.businessDate(store, SvcContext.toInstant(start)));
        r.setStartUtc(start);
        r.setEndUtc(end);
        r.setHoldUntilUtc(start.plusMinutes(rules.holdMinutes()));
        r.setStatus(ReservationDO.BOOKED);
        r.setDepositAmount(deposit);
        r.setCurrency(store.getCurrency());
        r.setDepositStatus(deposit > 0 ? ReservationDO.DEPOSIT_PENDING : ReservationDO.DEPOSIT_NONE);
        if (deposit > 0) {
            LocalDateTime payBy = now.plusMinutes(rules.unpaidHoldMinutes());
            r.setPayExpiresAtUtc(payBy.isAfter(r.getHoldUntilUtc()) ? r.getHoldUntilUtc() : payBy);
        }
        r.setRemark(StrUtil.trimToNull(cmd.remark()));
        r.setIdempotencyKey(key);
        reservationService.releaseOverdue();
        return view(reservationService.insertLocked(r, () -> requireRoom(rules, r, now)), store);
    }

    /** 持门店预订锁时的最终容量检查（排除自己） */
    private void requireRoom(Rules rules, ReservationDO r, LocalDateTime now) {
        List<ReservationDO> active = reservationMapper.selectActiveOverlapping(r.getStartUtc(), r.getEndUtc()).stream()
                .filter(x -> !x.getId().equals(r.getId())).toList();
        if (remaining(roomsByType().get(r.getRoomType()), r.getRoomType(), active, busyUntil(rules, now), r.getStartUtc(),
                r.getEndUtc(), r.getGuestCount()) <= 0) {
            throw exception(ONLINE_FULL);
        }
    }

    // ==================== 我的预订 ====================

    public List<MyReservation> mine(Long accountId) {
        if (accountId == null) {
            return List.of(); // 没有账号绝不能当成"不限账号"去查
        }
        releaseMine(accountId);
        List<ReservationDO> list = StoreUtils.executeIgnore(
                (Supplier<List<ReservationDO>>) () -> reservationMapper.selectListByAccount(accountId));
        Map<Long, StoreDO> stores = new HashMap<>();
        return list.stream().map(r -> StoreUtils.execute(r.getStoreId(), () -> view(r, stores.computeIfAbsent(r.getStoreId(),
                svcStoreMapper::selectById)))).toList();
    }

    /** 我有待到店预订的门店先收敛一次（超时未付 / 未到店），看到的就是最新状态 */
    private void releaseMine(Long accountId) {
        LocalDateTime now = svcContext.nowUtc();
        List<ReservationDO> list = StoreUtils.executeIgnore(
                (Supplier<List<ReservationDO>>) () -> reservationMapper.selectListByAccount(accountId));
        list.stream().filter(r -> ReservationDO.BOOKED.equals(r.getStatus())
                        && (!r.getHoldUntilUtc().isAfter(now) || r.getPayExpiresAtUtc() != null && !r.getPayExpiresAtUtc().isAfter(now)))
                .map(ReservationDO::getStoreId).distinct()
                .forEach(id -> StoreUtils.execute(id, reservationService::releaseOverdue));
    }

    /** 本人的预订；不是本人的一律当不存在 */
    public ReservationDO requireMine(Long accountId, Long reservationId) {
        ReservationDO r = accountId == null || reservationId == null ? null : StoreUtils.executeIgnore(
                (Supplier<ReservationDO>) () -> reservationMapper.selectById(reservationId));
        if (r == null || !accountId.equals(r.getAccountId())) {
            throw exception(RESERVATION_NOT_EXISTS);
        }
        return r;
    }

    public MyReservation get(Long accountId, Long reservationId) {
        ReservationDO r = requireMine(accountId, reservationId);
        return StoreUtils.execute(r.getStoreId(), () -> {
            reservationService.releaseOverdue();
            return view(reservationMapper.selectById(r.getId()), svcContext.store());
        });
    }

    /** 顾客取消：开始时间之前可以；定金按门店规则退或没收（与店员取消同一规则）。重复取消幂等 */
    public MyReservation cancel(Long accountId, Long reservationId) {
        ReservationDO found = requireMine(accountId, reservationId);
        return StoreUtils.execute(found.getStoreId(), () -> {
            reservationService.releaseOverdue();
            ReservationDO r = reservationMapper.selectById(found.getId());
            if (ReservationDO.BOOKED.equals(r.getStatus()) && !svcContext.nowUtc().isBefore(r.getStartUtc())) {
                throw exception(ONLINE_CANCEL_TOO_LATE);
            }
            reservationService.cancel(r.getId(), "顾客小程序取消", null, ReservationDO.CANCEL_CUSTOMER);
            return view(reservationMapper.selectById(r.getId()), svcContext.store());
        });
    }

    // ==================== 定金 ====================

    /** 付定金前的校验（本人、待到店、待支付、没过付款时限），返回最新预订；金额以它为准 */
    public ReservationDO requirePayable(Long accountId, Long reservationId) {
        ReservationDO found = requireMine(accountId, reservationId);
        return StoreUtils.execute(found.getStoreId(), () -> {
            reservationService.releaseOverdue();
            ReservationDO r = reservationMapper.selectById(found.getId());
            if (!payable(r, svcContext.nowUtc())) {
                throw exception(ONLINE_DEPOSIT_NOT_PAYABLE);
            }
            return r;
        });
    }

    /** 是否还在等顾客付定金（门店上下文；定时任务据此决定关单还是继续等） */
    public boolean awaitingDeposit(Long reservationId) {
        ReservationDO r = reservationMapper.selectById(reservationId);
        return r != null && payable(r, svcContext.nowUtc());
    }

    private static boolean payable(ReservationDO r, LocalDateTime now) {
        return ReservationDO.BOOKED.equals(r.getStatus()) && ReservationDO.DEPOSIT_PENDING.equals(r.getDepositStatus())
                && r.getDepositAmount() > 0 && (r.getPayExpiresAtUtc() == null || r.getPayExpiresAtUtc().isAfter(now));
    }

    /**
     * 线上定金到账（收银支付通道已验签、金额已核对；门店上下文）。按支付单号幂等。
     * <ul>
     *     <li>待到店、待支付 → 记已收</li>
     *     <li>到期未付已释放、但钱到了 → 持门店预订锁重新检查，还有房就重新占上；没房则抛异常，由支付模块原路退款</li>
     *     <li>其他情况（顾客已取消、已在店里付了现金、已到店……）→ 抛异常，原路退款</li>
     * </ul>
     */
    public void onDepositPaid(Long reservationId, String orderNo, String channel, long amount) {
        reservationService.ensureLockRow();
        transactionTemplate.executeWithoutResult(tx -> {
            reservationService.lockStore();
            ReservationDO r = reservationMapper.selectById(reservationId);
            if (r == null || r.getDepositAmount() != amount) {
                throw exception(DEPOSIT_CALLBACK_INVALID);
            }
            boolean settled = !ReservationDO.DEPOSIT_NONE.equals(r.getDepositStatus())
                    && !ReservationDO.DEPOSIT_PENDING.equals(r.getDepositStatus());
            if (settled && orderNo.equals(r.getDepositPaymentRef()) && channel.equals(r.getDepositMethod())) {
                return; // 这笔已经记过（回调重放 / 补单）
            }
            LocalDateTime now = svcContext.nowUtc();
            if (reservationMapper.onlineDepositPaid(r.getId(), channel, orderNo, now) == 1) {
                return;
            }
            if (!ReservationDO.CANCELLED.equals(r.getStatus()) || !ReservationDO.CANCEL_UNPAID.equals(r.getCancelType())
                    || !r.getHoldUntilUtc().isAfter(now) || !open(svcContext.store())) {
                throw exception(ONLINE_DEPOSIT_REJECTED);
            }
            // 释放后本人又在同一时段重新订了一单：不再重复占房
            boolean rebooked = reservationMapper.selectActiveOverlapping(r.getStartUtc(), r.getEndUtc()).stream()
                    .anyMatch(x -> Objects.equals(x.getAccountId(), r.getAccountId()));
            if (rebooked) {
                throw exception(ONLINE_DEPOSIT_REJECTED);
            }
            try {
                requireRoom(rules(), r, now);
            } catch (cn.iocoder.yudao.framework.common.exception.ServiceException e) {
                throw exception(ONLINE_DEPOSIT_REJECTED);
            }
            if (reservationMapper.reviveUnpaid(r.getId(), channel, orderNo, now) != 1) {
                throw exception(ONLINE_DEPOSIT_REJECTED);
            }
        });
    }

    /** 每日对账：已入账的定金支付单与预订是否一致（门店上下文）；一致返回 null */
    public String reconcileDeposit(Long reservationId, String orderNo, long amount, String refundStatus) {
        ReservationDO r = reservationMapper.selectById(reservationId);
        if (r == null || !orderNo.equals(r.getDepositPaymentRef()) || r.getDepositAmount() != amount) {
            return "与预订定金记录不符";
        }
        boolean refunded = ReservationDO.DEPOSIT_REFUNDED.equals(r.getDepositStatus());
        if (refunded != (refundStatus != null)) {
            return "预订 " + r.getReservationNo() + " 定金状态 " + r.getDepositStatus() + " 与支付单退款状态 " + refundStatus + " 不符";
        }
        return "PROCESSING".equals(refundStatus) ? "预订 " + r.getReservationNo() + " 定金退款仍在处理中" : null;
    }

    // ==================== 定时任务用（门店上下文） ====================

    /**
     * 门店已停用：自动取消 24 小时内到店的线上预订并退定金（顾客来了也没人接待，不能算爽约没收）。
     * 只处理快到店的，误点停用又很快恢复时影响有限。
     */
    public int cancelWhenStoreClosed() {
        if (open(svcContext.store())) {
            return 0;
        }
        int n = 0;
        for (ReservationDO r : reservationMapper.selectOnlineBookedBefore(svcContext.nowUtc().plusHours(24))) {
            reservationService.cancel(r.getId(), "门店停用，系统自动取消", true, ReservationDO.CANCEL_STORE_CLOSED);
            n++;
        }
        return n;
    }

    // ==================== 内部 ====================

    public Rules rules() {
        return new Rules(configService.getBool(SvcConfigKeys.ONLINE_ENABLED), num(SvcConfigKeys.ONLINE_MIN_ADVANCE_MINUTES),
                num(SvcConfigKeys.ONLINE_MAX_ADVANCE_DAYS), num(SvcConfigKeys.ONLINE_FIRST_START_HOUR),
                num(SvcConfigKeys.ONLINE_LAST_START_HOUR), num(SvcConfigKeys.ONLINE_DURATION_MINUTES),
                num(SvcConfigKeys.ONLINE_MAX_ACTIVE), configService.getBool(SvcConfigKeys.ONLINE_DEPOSIT_REQUIRED),
                num(SvcConfigKeys.ONLINE_NO_SHOW_DEPOSIT), num(SvcConfigKeys.ONLINE_NO_SHOW_BLOCK),
                num(SvcConfigKeys.ONLINE_NO_SHOW_WINDOW_DAYS), num(SvcConfigKeys.ONLINE_UNPAID_HOLD_MINUTES),
                num(SvcConfigKeys.RESERVATION_HOLD_MINUTES), num(SvcConfigKeys.RESERVATION_FREE_CANCEL_MINUTES),
                configService.getBool(SvcConfigKeys.RESERVATION_FORFEIT_ON_NO_SHOW));
    }

    private int num(String key) {
        return configService.getInt(key);
    }

    private Rules requireEnabled() {
        Rules r = rules();
        if (!r.enabled()) {
            throw exception(ONLINE_DISABLED);
        }
        return r;
    }

    static boolean depositRequired(Rules rules, long noShows) {
        return rules.depositRequired() || rules.noShowDeposit() > 0 && noShows >= rules.noShowDeposit();
    }

    /** 近期爽约次数（本品牌所有门店，只取计数） */
    private long noShows(Long accountId, Rules rules, LocalDateTime now) {
        if (accountId == null) {
            return 0;
        }
        Long n = StoreUtils.executeIgnore((Supplier<Long>) () ->
                reservationMapper.selectCountNoShowSince(accountId, now.minusDays(rules.noShowWindowDays())));
        return n == null ? 0 : n;
    }

    private Map<String, List<RoomDO>> roomsByType() {
        Map<String, List<RoomDO>> m = new HashMap<>();
        for (RoomDO room : roomMapper.selectList()) {
            if (Integer.valueOf(0).equals(room.getStatus())) {
                m.computeIfAbsent(room.getRoomType(), k -> new ArrayList<>()).add(room);
            }
        }
        return m;
    }

    /** 本品牌、营业中的门店（租户拦截器 + RLS：别的品牌查不到） */
    private StoreDO requireOnlineStore(Long storeId) {
        StoreDO store = storeId == null ? null : svcStoreMapper.selectById(storeId);
        if (store == null || !open(store)) {
            throw exception(ONLINE_DISABLED);
        }
        return store;
    }

    private static boolean open(StoreDO store) {
        return store != null && Integer.valueOf(0).equals(store.getStatus());
    }

    private static StoreView storeView(StoreDO s) {
        StoreView v = new StoreView();
        v.setStoreId(s.getId());
        v.setName(s.getName());
        v.setAddress(s.getAddress());
        v.setPhone(s.getContactPhone());
        v.setTimezone(s.getTimezone());
        v.setCurrency(s.getCurrency());
        return v;
    }

    private MyReservation view(ReservationDO r, StoreDO store) {
        LocalDateTime now = svcContext.nowUtc();
        MyReservation v = new MyReservation();
        v.setId(r.getId());
        v.setReservationNo(r.getReservationNo());
        v.setStore(storeView(store));
        v.setRoomType(r.getRoomType());
        if (r.getRoomId() != null && (ReservationDO.ARRIVED.equals(r.getStatus()) || !Boolean.TRUE.equals(r.getRoomAutoAssigned()))) {
            RoomDO room = roomMapper.selectById(r.getRoomId());
            v.setRoomNo(room == null ? null : room.getRoomNo());
        }
        v.setStartLocal(SvcContext.toLocal(store, r.getStartUtc()).toString());
        v.setEndLocal(SvcContext.toLocal(store, r.getEndUtc()).toString());
        v.setHoldUntilLocal(SvcContext.toLocal(store, r.getHoldUntilUtc()).toString());
        v.setGuestCount(r.getGuestCount());
        v.setGuestName(r.getGuestName());
        // 店员登记的备注是内部备注，不给顾客看
        v.setRemark(ReservationDO.SOURCE_MINI_APP.equals(r.getSource()) ? r.getRemark() : null);
        v.setStatus(r.getStatus());
        v.setCancelType(r.getCancelType());
        v.setDepositAmount(r.getDepositAmount());
        v.setCurrency(r.getCurrency());
        v.setDepositStatus(r.getDepositStatus());
        if (payable(r, now) && r.getPayExpiresAtUtc() != null) {
            v.setPayRemainingSeconds(Math.max(0, r.getPayExpiresAtUtc().toEpochSecond(ZoneOffset.UTC) - now.toEpochSecond(ZoneOffset.UTC)));
        }
        int free = configService.getInt(SvcConfigKeys.RESERVATION_FREE_CANCEL_MINUTES);
        v.setCancellable(ReservationDO.BOOKED.equals(r.getStatus()) && now.isBefore(r.getStartUtc()));
        v.setRefundIfCancel(ReservationService.refundOnCancel(r.getStartUtc(), now, free));
        v.setFreeCancelUntilLocal(free > 0 ? SvcContext.toLocal(store, r.getStartUtc().minusMinutes(free)).toString() : null);
        v.setForfeitOnNoShow(configService.getBool(SvcConfigKeys.RESERVATION_FORFEIT_ON_NO_SHOW));
        return v;
    }

}
