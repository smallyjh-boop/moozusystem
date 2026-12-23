package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationAuditDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationLockDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationAuditMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationLockMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.roomsvc.service.deposit.DepositPaymentGateway;
import cn.iocoder.yudao.module.roomsvc.service.deposit.OnlineDepositRefunder;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.bill.BillSettleHook;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 预订（门店级）：按日期时段预订指定包房或房型 → 定金（现金 / 线上通道扩展点）→ 到店转开台（与开台同一事务）→ 结账时定金抵扣；
 * 开始后超过保留时间（service.reservation.holdMinutes）未到店自动释放并记爽约（NO_SHOW，按配置没收定金）。
 *
 * <h3>并发</h3>
 * 建预订先锁门店预订锁行（每店一行，同一门店建预订串行），在锁内做房型容量检查；同一包房时段重叠由排他约束
 * （btree_gist：tenant、store、room 相等 且 tsrange 重叠，仅 BOOKED / ARRIVED）兜底。
 * 超时释放为惰性：建预订、查列表、房态、到店时先执行一次条件更新（BOOKED 且保留时间已过 → NO_SHOW）。
 */
@Slf4j
@Service
public class ReservationService implements BillSettleHook {

    public static final String PAY_METHOD_DEPOSIT = "RSV_DEPOSIT";
    public static final String DEPOSIT_CASH = "CASH";
    private static final String SQLSTATE_EXCLUSION_VIOLATION = "23P01";

    @Resource
    private ReservationMapper reservationMapper;
    @Resource
    private ReservationLockMapper reservationLockMapper;
    @Resource
    private ReservationAuditMapper reservationAuditMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private SvcContext svcContext;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private BrandMemberService brandMemberService;
    @Resource
    private RoomSessionService roomSessionService;
    @Resource
    private BillService billService;
    @Resource
    private SvcSessionResolver svcSessionResolver;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private ObjectProvider<DepositPaymentGateway> depositGateways;
    @Resource
    private ObjectProvider<OnlineDepositRefunder> onlineDepositRefunders;
    @Resource
    private RoomOccupancyMapper svcRoomOccupancyMapper;

    @Data
    public static class ReservationView {
        private ReservationDO reservation;
        private String roomNo;
        private String mobileMasked;
        /** 门店当地时间（展示用，ISO 字符串，避免被序列化成按 UTC 解释的毫秒数） */
        private String startLocal;
        private String endLocal;
    }

    public record CreateCmd(Long roomId, String roomType, LocalDateTime startLocal, LocalDateTime endLocal, String guestName,
                            int guestCount, String countryCode, String mobile, Long memberId, long depositAmount,
                            String remark) {}

    // ==================== 建预订 ====================

    public ReservationView create(CreateCmd cmd, Long operator, String idempotencyKey) {
        ReservationDO existing = reservationMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return view(existing);
        }
        releaseOverdue();
        StoreDO store = svcContext.store();
        RoomDO room = null;
        String roomType = cmd.roomType();
        if (cmd.roomId() != null) {
            room = roomMapper.selectById(cmd.roomId());
            if (room == null || room.getStatus() != 0) {
                throw exception(ROOM_NOT_EXISTS);
            }
            roomType = room.getRoomType();
        }
        if (StrUtil.isBlank(roomType)) {
            throw exception(ROOM_NOT_EXISTS);
        }
        Long accountId = null;
        Long memberId = cmd.memberId();
        if (memberId != null) {
            BrandMemberDO member = brandMemberService.validateMember(memberId);
            accountId = member.getAccountId();
        } else if (StrUtil.isNotBlank(cmd.mobile())) {
            accountId = svcContext.accountIdOf(cmd.countryCode(), cmd.mobile());
            BrandMemberDO member = brandMemberService.findByMobile(StrUtil.blankToDefault(cmd.countryCode(), "86"), cmd.mobile());
            memberId = member != null ? member.getId() : null;
        } else {
            throw exception(RESERVATION_OWNER_REQUIRED);
        }
        LocalDateTime startUtc = SvcContext.toUtc(store, cmd.startLocal());
        LocalDateTime endUtc = SvcContext.toUtc(store, cmd.endLocal());
        int maxHours = configService.getInt(SvcConfigKeys.RESERVATION_MAX_HOURS);
        LocalDateTime now = svcContext.nowUtc();
        if (!endUtc.isAfter(startUtc) || startUtc.isBefore(now.minusMinutes(1))
                || Duration.between(startUtc, endUtc).toMinutes() > maxHours * 60L) {
            throw exception(RESERVATION_TIME_INVALID, maxHours);
        }
        ReservationDO r = new ReservationDO();
        r.setSource(ReservationDO.SOURCE_STAFF);
        r.setBookedAtUtc(now);
        r.setReservationNo(SvcContext.newNo("R", SvcContext.toLocal(store, startUtc).toLocalDate()));
        r.setRoomId(cmd.roomId());
        r.setRoomType(roomType);
        r.setAccountId(accountId);
        r.setMemberId(memberId);
        r.setGuestName(cmd.guestName());
        r.setGuestCount(Math.max(1, cmd.guestCount()));
        r.setBusinessDate(BusinessDayUtils.businessDate(store, SvcContext.toInstant(startUtc)));
        r.setStartUtc(startUtc);
        r.setEndUtc(endUtc);
        r.setHoldUntilUtc(startUtc.plusMinutes(configService.getInt(SvcConfigKeys.RESERVATION_HOLD_MINUTES)));
        r.setStatus(ReservationDO.BOOKED);
        r.setDepositAmount(Math.max(0, cmd.depositAmount()));
        r.setCurrency(store.getCurrency());
        r.setDepositStatus(cmd.depositAmount() > 0 ? ReservationDO.DEPOSIT_PENDING : ReservationDO.DEPOSIT_NONE);
        r.setRemark(StrUtil.trimToNull(cmd.remark()));
        r.setOperatorUserId(operator);
        r.setIdempotencyKey(idempotencyKey);
        String type = roomType;
        ReservationDO saved = insertLocked(r, () -> {
            if (cmd.roomId() != null) {
                yieldAutoAssigned(cmd.roomId(), startUtc, endUtc, null);
            }
            checkAvailability(type, cmd.roomId(), startUtc, endUtc, null);
        });
        return view(saved);
    }

    /**
     * 落库（店员登记、线上预订共用）：持门店预订锁，同一门店建预订串行，check 里的容量检查读到的就是最终状态；
     * 幂等键撞上时返回先到的那一单。
     */
    ReservationDO insertLocked(ReservationDO r, Runnable check) {
        ensureLockRow();
        try {
            transactionTemplate.executeWithoutResult(tx -> {
                lockStore();
                if (reservationMapper.selectByIdempotencyKey(r.getIdempotencyKey()) != null) {
                    throw new DuplicateKeyException("预订幂等键已存在");
                }
                check.run();
                reservationMapper.insert(r);
            });
        } catch (DuplicateKeyException e) {
            ReservationDO winner = reservationMapper.selectByIdempotencyKey(r.getIdempotencyKey());
            if (winner != null) {
                return winner;
            }
            throw exception(ORDER_IDEMPOTENCY_CONFLICT);
        } catch (DataAccessException e) {
            throw translateExclusion(e);
        }
        return reservationMapper.selectById(r.getId());
    }

    /** 取得本门店预订锁（事务内，持有到事务结束）；锁行须已存在（{@link #ensureLockRow}） */
    void lockStore() {
        if (reservationLockMapper.lock() != 1) {
            throw new IllegalStateException("门店预订锁行不存在");
        }
    }

    /** 店员指定要用某间房：把这段时间里系统自动分到这间房的预订让出来（随后会自动另分一间） */
    private void yieldAutoAssigned(Long roomId, LocalDateTime startUtc, LocalDateTime endUtc, Long excludeId) {
        for (ReservationDO x : reservationMapper.selectActiveOverlapping(startUtc, endUtc)) {
            if (roomId.equals(x.getRoomId()) && Boolean.TRUE.equals(x.getRoomAutoAssigned()) && !x.getId().equals(excludeId)
                    && ReservationDO.BOOKED.equals(x.getStatus())) {
                reservationMapper.yieldAutoAssigned(x.getId());
            }
        }
    }

    /**
     * 可订检查（调用方持有门店预订锁）：指定包房 → 该包房时段内没有有效预订；
     * 房型容量 → 与时段重叠的该房型有效预订数 + 1 不超过该房型可用包房数（保守：重叠即占一间）。
     */
    private void checkAvailability(String roomType, Long roomId, LocalDateTime startUtc, LocalDateTime endUtc, Long excludeId) {
        List<ReservationDO> overlapping = reservationMapper.selectActiveOverlapping(startUtc, endUtc).stream()
                .filter(x -> !x.getId().equals(excludeId)).toList();
        if (roomId != null && overlapping.stream().anyMatch(x -> roomId.equals(x.getRoomId()))) {
            throw exception(RESERVATION_ROOM_CONFLICT);
        }
        long capacity = roomMapper.selectList().stream()
                .filter(x -> roomType.equals(x.getRoomType()) && x.getStatus() != null && x.getStatus() == 0).count();
        long used = overlapping.stream().filter(x -> roomType.equals(x.getRoomType())).count();
        if (used + 1 > capacity) {
            throw exception(RESERVATION_TYPE_FULL, roomType);
        }
    }

    void ensureLockRow() {
        if (reservationLockMapper.selectForStore() != null) {
            return;
        }
        ReservationLockDO lock = new ReservationLockDO();
        lock.setLockSeq(0L);
        try {
            reservationLockMapper.insert(lock);
        } catch (DuplicateKeyException ignored) {
            // 并发创建：已有锁行
        }
    }

    // ==================== 超时释放（惰性） ====================

    /** BOOKED 且保留时间已过 → NO_SHOW（爽约）；返回释放条数 */
    public int releaseOverdue() {
        // 先释放到期未付定金的（不算爽约），再处理超过保留时间的
        reservationMapper.releaseUnpaid(svcContext.nowUtc());
        return reservationMapper.releaseOverdue(svcContext.nowUtc(),
                configService.getBool(SvcConfigKeys.RESERVATION_FORFEIT_ON_NO_SHOW));
    }

    // ==================== 到店转开台 ====================

    /**
     * 到店：先开台（幂等键 rsv:预订编号），再条件更新预订 BOOKED → ARRIVED；重试安全（同一会话）。
     * 没指定包房时：预订已有包房就用它；只订房型的（或系统自动分的房正被占用）自动挑一间同房型空闲包房，挑不到才要求指定。
     * 包房正被散客占用时开台失败（交易模块 ROOM_OCCUPIED），预订不变。
     */
    public ReservationView arrive(Long reservationId, Long roomId, Integer guestCount) {
        releaseOverdue();
        ReservationDO r = validate(reservationId);
        if (ReservationDO.ARRIVED.equals(r.getStatus())) {
            return view(r);
        }
        if (ReservationDO.NO_SHOW.equals(r.getStatus())) {
            throw exception(RESERVATION_EXPIRED);
        }
        if (!ReservationDO.BOOKED.equals(r.getStatus())) {
            throw exception(RESERVATION_STATUS_INVALID, r.getStatus(), "到店");
        }
        Long targetRoomId = roomId != null ? roomId : r.getRoomId();
        if (roomId == null && (targetRoomId == null || Boolean.TRUE.equals(r.getRoomAutoAssigned()))) {
            Set<Long> occupied = occupiedRoomIds();
            if (targetRoomId == null || occupied.contains(targetRoomId)) {
                Long picked = pickRoom(r, occupied);
                targetRoomId = picked != null ? picked : targetRoomId;
            }
        }
        if (targetRoomId == null) {
            throw exception(RESERVATION_ROOM_REQUIRED);
        }
        RoomDO room = roomMapper.selectById(targetRoomId);
        if (room == null) {
            throw exception(ROOM_NOT_EXISTS);
        }
        if (!room.getRoomType().equals(r.getRoomType())) {
            throw exception(RESERVATION_ROOM_TYPE_MISMATCH, room.getRoomType(), r.getRoomType());
        }
        int guests = guestCount != null && guestCount > 0 ? guestCount : r.getGuestCount();
        // 改派到别的包房：系统自动分的先让出，再查该包房这个时段有没有别人的预订（排他约束兜底）
        Long target = targetRoomId;
        if (!target.equals(r.getRoomId())) {
            yieldAutoAssigned(target, r.getStartUtc(), r.getEndUtc(), r.getId());
        }
        if (!target.equals(r.getRoomId()) && reservationMapper.selectActiveOverlapping(r.getStartUtc(), r.getEndUtc()).stream()
                .anyMatch(x -> !x.getId().equals(r.getId()) && target.equals(x.getRoomId()))) {
            throw exception(RESERVATION_ROOM_CONFLICT);
        }
        // 开台（幂等键 rsv:预订编号，重试得到同一会话）；开台自带事务，失败（如包房被散客占用）时预订不变
        Long sessionId = roomSessionService.open(targetRoomId, guests, r.getMemberId(), "rsv:" + r.getId());
        // 重试时会话可能早已开在另一间（上次开台成功、更新预订前中断）：以会话实际占用的包房为准
        Long openedRoomId = svcSessionResolver.currentRoomId(sessionId);
        try {
            if (reservationMapper.arrive(r.getId(), openedRoomId != null ? openedRoomId : target, sessionId, svcContext.nowUtc()) != 1) {
                ReservationDO latest = reservationMapper.selectById(r.getId());
                if (ReservationDO.ARRIVED.equals(latest.getStatus()) && sessionId.equals(latest.getSessionId())) {
                    return view(latest);
                }
                // 极少数并发（同时被取消 / 刚好超时）：会话已开，由前台按误开台取消（宽限期内无明细可直接取消）
                throw ReservationDO.BOOKED.equals(latest.getStatus()) ? exception(RESERVATION_EXPIRED)
                        : exception(RESERVATION_STATUS_INVALID, latest.getStatus(), "到店");
            }
        } catch (DataAccessException e) {
            throw translateExclusion(e);
        }
        return view(reservationMapper.selectById(r.getId()));
    }

    // ==================== 取消 ====================

    /**
     * 取消（只能取消待到店的）。已收定金：refundDeposit=true 退还（线上走通道退款，现金当面退），否则没收（FORFEITED）；
     * 未付的定金作废（NONE）。
     */
    public ReservationView cancel(Long reservationId, String reason, Boolean refundDeposit) {
        return cancel(reservationId, reason, refundDeposit, ReservationDO.CANCEL_STAFF);
    }

    /** @param cancelType 谁取消的（{@link ReservationDO#CANCEL_CUSTOMER} 等，写在预订上，顾客看到的是它而不是原因原文） */
    ReservationView cancel(Long reservationId, String reason, Boolean refundDeposit, String cancelType) {
        ReservationDO r = validate(reservationId);
        if (refundDeposit == null) {
            // 前台没指定：按配置 service.reservation.freeCancelMinutes（默认 0 = 一律退）
            refundDeposit = refundOnCancel(r.getStartUtc(), svcContext.nowUtc(),
                    configService.getInt(SvcConfigKeys.RESERVATION_FREE_CANCEL_MINUTES));
        }
        if (ReservationDO.CANCELLED.equals(r.getStatus())) {
            return view(r);
        }
        if (!ReservationDO.BOOKED.equals(r.getStatus())) {
            throw exception(RESERVATION_STATUS_INVALID, r.getStatus(), "取消");
        }
        String depositStatus = r.getDepositStatus();
        if (ReservationDO.DEPOSIT_PAID.equals(depositStatus)) {
            depositStatus = Boolean.TRUE.equals(refundDeposit) ? ReservationDO.DEPOSIT_REFUNDED : ReservationDO.DEPOSIT_FORFEITED;
        } else if (ReservationDO.DEPOSIT_PENDING.equals(depositStatus)) {
            depositStatus = ReservationDO.DEPOSIT_NONE;
        }
        String finalStatus = depositStatus;
        boolean done = Boolean.TRUE.equals(transactionTemplate.execute(tx -> {
            if (reservationMapper.cancel(r.getId(), svcContext.nowUtc(), StrUtil.blankToDefault(reason, "顾客取消"), finalStatus) != 1) {
                return false;
            }
            reservationMapper.setCancelType(r.getId(), cancelType);
            if (ReservationDO.DEPOSIT_REFUNDED.equals(finalStatus)) {
                refundInTransaction(r, "取消预订退定金");
            }
            return true;
        }));
        if (!done) {
            ReservationDO latest = reservationMapper.selectById(r.getId());
            if (ReservationDO.BOOKED.equals(latest.getStatus()) && !latest.getDepositStatus().equals(r.getDepositStatus())) {
                return cancel(reservationId, reason, true, cancelType); // 取消的同时定金刚到账：退回
            }
            throw exception(RESERVATION_STATUS_INVALID, latest.getStatus(), "取消");
        }
        if (ReservationDO.DEPOSIT_REFUNDED.equals(finalStatus)) {
            refundAfterCommit(r);
        }
        return view(reservationMapper.selectById(r.getId()));
    }

    // ==================== 手动标记爽约 ====================

    /**
     * 手动标记爽约（B2）：只能标记待到店（BOOKED）的预订；须已过保留时间，否则要经理强制（force 且有强制权限）。
     * 定金按配置 service.reservation.forfeitDepositOnNoShow 处理：已收的没收（FORFEITED）或退回（REFUNDED，线上走通道退款，
     * 现金当面退）；未付的作废（NONE）。状态条件更新与审计记录同一事务（并发标记 / 到店 / 取消只有一个成功）。
     *
     * @param canForce 操作人是否有 service:reservation:no-show-force
     */
    public ReservationView markNoShow(Long reservationId, String reason, boolean force, Long operator, boolean canForce) {
        if (StrUtil.isBlank(reason)) {
            throw exception(RESERVATION_NO_SHOW_REASON_REQUIRED);
        }
        ReservationDO r = validate(reservationId);
        if (!ReservationDO.BOOKED.equals(r.getStatus())) {
            throw exception(RESERVATION_STATUS_INVALID, r.getStatus(), "标记爽约");
        }
        LocalDateTime now = svcContext.nowUtc();
        boolean due = !r.getHoldUntilUtc().isAfter(now);
        if (!due && !force) {
            throw exception(RESERVATION_NO_SHOW_NOT_DUE, SvcContext.toLocal(svcContext.store(), r.getHoldUntilUtc()).toString());
        }
        if (!due && !canForce) {
            throw exception(RESERVATION_NO_SHOW_FORCE_DENIED);
        }
        boolean forfeit = configService.getBool(SvcConfigKeys.RESERVATION_FORFEIT_ON_NO_SHOW);
        String depositBefore = r.getDepositStatus();
        String depositAfter = noShowDepositStatus(depositBefore, forfeit);
        boolean forced = !due;
        transactionTemplate.executeWithoutResult(tx -> {
            String text = (forced ? "经理强制标记爽约：" : "手动标记爽约：") + reason.trim();
            if (reservationMapper.markNoShow(r.getId(), now, StrUtil.maxLength(text, 250), depositAfter, forced) != 1) {
                throw exception(RESERVATION_STATUS_INVALID, reservationMapper.selectById(r.getId()).getStatus(), "标记爽约");
            }
            ReservationAuditDO a = new ReservationAuditDO();
            a.setReservationId(r.getId());
            a.setReservationNo(r.getReservationNo());
            a.setAction(ReservationAuditDO.ACTION_NO_SHOW);
            a.setForced(forced);
            a.setReason(StrUtil.maxLength(reason.trim(), 250));
            a.setStatusBefore(r.getStatus());
            a.setDepositStatusBefore(depositBefore);
            a.setDepositStatusAfter(depositAfter);
            a.setDepositAmount(r.getDepositAmount());
            a.setHoldUntilUtc(r.getHoldUntilUtc());
            a.setBusinessDate(r.getBusinessDate());
            a.setOccurredAtUtc(now);
            a.setOperatorUserId(operator);
            reservationAuditMapper.insert(a);
            if (ReservationDO.DEPOSIT_REFUNDED.equals(depositAfter)) {
                refundInTransaction(r, "预订未到店，按门店规则退定金");
            }
        });
        if (ReservationDO.DEPOSIT_REFUNDED.equals(depositAfter)) {
            refundAfterCommit(r);
        }
        return view(reservationMapper.selectById(r.getId()));
    }

    /** 退定金（预订状态变更的事务内）：现金当面退；小程序付的登记原路退款（提交后再调通道）；其余走定金通道扩展点 */
    private void refundInTransaction(ReservationDO r, String why) {
        if (DEPOSIT_CASH.equals(r.getDepositMethod())) {
            return;
        }
        OnlineDepositRefunder refunder = onlineRefunder(r);
        if (refunder != null) {
            refunder.begin(r.getDepositPaymentRef(), why);
            return;
        }
        DepositPaymentGateway gateway = depositGateways.getIfAvailable();
        if (gateway != null) {
            gateway.refund(r.getDepositPaymentRef(), r.getDepositAmount(), r.getCurrency());
        }
    }

    private void refundAfterCommit(ReservationDO r) {
        OnlineDepositRefunder refunder = onlineRefunder(r);
        if (refunder != null) {
            refunder.run(r.getDepositPaymentRef());
        }
    }

    private OnlineDepositRefunder onlineRefunder(ReservationDO r) {
        return onlineDepositRefunders == null || r.getDepositMethod() == null ? null : onlineDepositRefunders.orderedStream()
                .filter(x -> x.supports(r.getDepositMethod())).findFirst().orElse(null);
    }

    /**
     * 自动退回已结束预订里没用掉的线上定金（定时任务）：爽约且门店设为不没收的；到店消费低于定金、没能抵扣的；误开台取消的。
     * 现金定金仍由门店当面退。
     */
    public int refundLeftDeposits(String depositMethod) {
        int n = 0;
        for (ReservationDO r : reservationMapper.selectLeftOnlineDeposits(depositMethod)) {
            boolean won = Boolean.TRUE.equals(transactionTemplate.execute(tx -> {
                if (reservationMapper.refundLeftDeposit(r.getId()) != 1) {
                    return false;
                }
                refundInTransaction(r, "预订已结束，未抵扣的定金原路退回");
                return true;
            }));
            if (won) {
                refundAfterCommit(r);
                n++;
            }
        }
        return n;
    }

    /** 爽约时的定金状态：已收 → 没收 / 退回（按配置）；待支付 → 作废；其余不变 */
    static String noShowDepositStatus(String depositStatus, boolean forfeit) {
        if (ReservationDO.DEPOSIT_PAID.equals(depositStatus)) {
            return forfeit ? ReservationDO.DEPOSIT_FORFEITED : ReservationDO.DEPOSIT_REFUNDED;
        }
        if (ReservationDO.DEPOSIT_PENDING.equals(depositStatus)) {
            return ReservationDO.DEPOSIT_NONE;
        }
        return depositStatus;
    }

    public List<ReservationAuditDO> audits(Long reservationId, LocalDate businessDate) {
        return reservationAuditMapper.selectListByFilter(reservationId, businessDate);
    }

    /** 取消时是否退定金：freeCancelMinutes = 0 一律退；否则距开始不少于该分钟数才退 */
    static boolean refundOnCancel(LocalDateTime startUtc, LocalDateTime nowUtc, int freeCancelMinutes) {
        if (freeCancelMinutes <= 0 || startUtc == null) {
            return true;
        }
        return !nowUtc.plusMinutes(freeCancelMinutes).isAfter(startUtc);
    }

    // ==================== 定金 ====================

    public record DepositResult(ReservationView reservation, String paymentRef, String payUrl) {}

    /**
     * 收定金：CASH 门店现金直接记已收；ONLINE 经支付通道扩展点下单（返回支付链接），通道回调后记已收。
     */
    public DepositResult collectDeposit(Long reservationId, String method) {
        ReservationDO r = validate(reservationId);
        if (r.getDepositAmount() <= 0 || !(ReservationDO.DEPOSIT_PENDING.equals(r.getDepositStatus())
                || ReservationDO.DEPOSIT_NONE.equals(r.getDepositStatus()))) {
            throw exception(DEPOSIT_STATUS_INVALID, r.getDepositStatus(), "收定金");
        }
        if (!ReservationDO.BOOKED.equals(r.getStatus())) {
            throw exception(RESERVATION_STATUS_INVALID, r.getStatus(), "收定金");
        }
        if (DEPOSIT_CASH.equalsIgnoreCase(method)) {
            if (reservationMapper.depositPaid(r.getId(), DEPOSIT_CASH, null, svcContext.nowUtc()) != 1) {
                throw exception(DEPOSIT_STATUS_INVALID, reservationMapper.selectById(r.getId()).getDepositStatus(), "收定金");
            }
            return new DepositResult(view(reservationMapper.selectById(r.getId())), null, null);
        }
        DepositPaymentGateway gateway = depositGateways.getIfAvailable();
        if (gateway == null) {
            throw exception(DEPOSIT_STATUS_INVALID, r.getDepositStatus(), "线上收定金（未配置支付通道）");
        }
        DepositPaymentGateway.Intent intent = gateway.create(TenantContextHolder.getRequiredTenantId(), svcContext.storeId(),
                r.getId(), r.getReservationNo(), r.getDepositAmount(), r.getCurrency());
        if (reservationMapper.depositPending(r.getId(), gateway.channel(), intent.paymentRef()) != 1) {
            throw exception(DEPOSIT_STATUS_INVALID, reservationMapper.selectById(r.getId()).getDepositStatus(), "收定金");
        }
        return new DepositResult(view(reservationMapper.selectById(r.getId())), intent.paymentRef(), intent.payUrl());
    }

    /**
     * 支付通道回调（已验签）：按支付单号跨门店定位预订（仍受租户隔离），金额必须等于定金；幂等（已收直接返回）。返回定金状态。
     */
    public String onDepositPaid(String paymentRef, long amount) {
        ReservationDO found = StoreUtils.executeIgnore((Supplier<ReservationDO>) () -> reservationMapper.selectByDepositRefAcrossStores(paymentRef));
        if (found == null || found.getDepositAmount() != amount) {
            throw exception(DEPOSIT_CALLBACK_INVALID);
        }
        return StoreUtils.execute(found.getStoreId(), () -> {
            ReservationDO r = reservationMapper.selectById(found.getId());
            if (ReservationDO.DEPOSIT_PAID.equals(r.getDepositStatus()) || ReservationDO.DEPOSIT_APPLIED.equals(r.getDepositStatus())) {
                return r.getDepositStatus();
            }
            if (reservationMapper.depositPaid(r.getId(), r.getDepositMethod(), paymentRef, svcContext.nowUtc()) != 1) {
                throw exception(DEPOSIT_STATUS_INVALID, r.getDepositStatus(), "确认到账");
            }
            return reservationMapper.selectById(r.getId()).getDepositStatus();
        });
    }

    /**
     * 定金抵扣账单：以 RSV_DEPOSIT 方式收款（交易模块扩展收款方式，防超付 + 幂等与现金一致），金额 = 定金。
     */
    public BillPaymentDO applyDeposit(Long reservationId, Long billId, String idempotencyKey) {
        ReservationDO r = validate(reservationId);
        if (ReservationDO.DEPOSIT_APPLIED.equals(r.getDepositStatus())) {
            // 开始结账时已自动抵扣到这张账单：返回那笔收款，不报错（前台 / 网关照旧再点一次抵扣也没关系）
            BillPaymentDO auto = autoAppliedPayment(billId, r.getId());
            if (auto != null) {
                return auto;
            }
        }
        return billService.payWithExtension(billId, PAY_METHOD_DEPOSIT, r.getDepositAmount(), r.getId(), idempotencyKey);
    }

    // ==================== 定金自动抵扣（开始 / 取消结账扩展点） ====================

    private static String autoApplyPrefix(Long reservationId) {
        return "rsv-dep:" + reservationId + ":";
    }

    /** 本账单上仍有效（未撤销）的自动抵扣收款 */
    private BillPaymentDO autoAppliedPayment(Long billId, Long reservationId) {
        List<BillPaymentDO> payments = billService.getPayments(billId);
        return payments.stream().filter(p -> PAY_METHOD_DEPOSIT.equals(p.getMethod()) && p.getAmount() > 0
                        && StrUtil.startWith(p.getIdempotencyKey(), autoApplyPrefix(reservationId)))
                .filter(p -> payments.stream().noneMatch(x -> reversalKey(p).equals(x.getIdempotencyKey())))
                .findFirst().orElse(null);
    }

    private static String reversalKey(BillPaymentDO p) {
        return "rsv-undo:" + p.getId();
    }

    /**
     * 开始结账后自动抵扣已收定金（云端直连的结账；网关转发 / 离线重放由网关自己抵扣）。
     * 定金必须整额抵：待付不足定金时不抵（线上定金随后自动原路退回）。
     */
    @Override
    public void afterSettleStarted(BillDO bill, List<Long> sessionIds) {
        if (TradeOrigin.get() != null && !TradeOrigin.CLOUD.equals(TradeOrigin.get())) {
            return;
        }
        for (ReservationDO r : reservationMapper.selectListBySessions(sessionIds)) {
            if (!ReservationDO.ARRIVED.equals(r.getStatus()) || !ReservationDO.DEPOSIT_PAID.equals(r.getDepositStatus())) {
                continue;
            }
            BillDO now = billService.getBill(bill.getId());
            if (!"SETTLING".equals(now.getStatus()) || now.getAmountDue() - now.getPaidAmount() < r.getDepositAmount()) {
                continue;
            }
            int seq = billService.getPayments(bill.getId()).size();
            billService.payWithExtension(bill.getId(), PAY_METHOD_DEPOSIT, r.getDepositAmount(), r.getId(),
                    autoApplyPrefix(r.getId()) + seq);
        }
    }

    /** 取消结账、用券 / 次卡 / 积分或撤销：账单上只有自动抵扣的定金时先撤回（定金恢复为已收，随后再抵），否则不动（照旧提示已有收款） */
    @Override
    public void beforeUnpaidChange(BillDO bill) {
        List<BillPaymentDO> payments = billService.getPayments(bill.getId());
        if (payments.stream().filter(p -> !PAY_METHOD_DEPOSIT.equals(p.getMethod())).mapToLong(BillPaymentDO::getAmount).sum() != 0) {
            return;
        }
        for (ReservationDO r : reservationMapper.selectListBySessions(billService.getSessionGroup(bill.getSessionId()))) {
            BillPaymentDO p = autoAppliedPayment(bill.getId(), r.getId());
            if (p != null && ReservationDO.DEPOSIT_APPLIED.equals(r.getDepositStatus())
                    && billService.reversePayment(p.getId(), p.getAmount(), null, reversalKey(p)) != null) {
                reservationMapper.unapplyDeposit(r.getId());
            }
        }
    }

    // ==================== 自动分房 ====================

    /** 正被占用的包房（含并房、转房后的实际占用） */
    Set<Long> occupiedRoomIds() {
        return svcRoomOccupancyMapper.selectList(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .isNotNull(RoomOccupancyDO::getActiveRoomId)).stream().map(RoomOccupancyDO::getRoomId).collect(Collectors.toSet());
    }

    /**
     * 到店前自动分房（定时任务）："预订将至"时间内（service.reservation.soonMinutes）还没有包房的预订分一间同房型空房，
     * 房态随即显示"预订将至"；系统分的房被别人占用或停用时换一间；没有空房就等下一次。
     */
    public int autoAssign() {
        LocalDateTime now = svcContext.nowUtc();
        int soon = configService.getInt(SvcConfigKeys.RESERVATION_SOON_MINUTES);
        List<ReservationDO> due = reservationMapper.selectBookedStartingBefore(now.plusMinutes(soon)).stream()
                .filter(r -> r.getHoldUntilUtc().isAfter(now)
                        && (r.getRoomId() == null || Boolean.TRUE.equals(r.getRoomAutoAssigned())))
                .sorted(Comparator.comparing(ReservationDO::getStartUtc).thenComparing(ReservationDO::getId)).toList();
        if (due.isEmpty()) {
            return 0;
        }
        Set<Long> occupied = occupiedRoomIds();
        int n = 0;
        for (ReservationDO r : due) {
            if (r.getRoomId() != null && !occupied.contains(r.getRoomId())) {
                RoomDO room = roomMapper.selectById(r.getRoomId());
                if (room != null && Integer.valueOf(0).equals(room.getStatus())) {
                    continue;
                }
            }
            Long picked = pickRoom(r, occupied);
            if (picked == null) {
                continue;
            }
            try {
                n += reservationMapper.autoAssignRoom(r.getId(), picked);
            } catch (DataAccessException e) {
                // 排他约束：同一时刻别人把这间房订了，下一次再分
                log.debug("[service] 预订 {} 自动分房撞上别的预订", r.getId());
            }
        }
        return n;
    }

    /** 挑一间：同房型、正常、没人用、这段时间没有别的预订；坐得下的优先，再按客位少、排序靠前 */
    private Long pickRoom(ReservationDO r, Set<Long> occupied) {
        Set<Long> reserved = reservationMapper.selectActiveOverlapping(r.getStartUtc(), r.getEndUtc()).stream()
                .filter(x -> !x.getId().equals(r.getId()) && x.getRoomId() != null).map(ReservationDO::getRoomId)
                .collect(Collectors.toSet());
        return roomMapper.selectList().stream()
                .filter(x -> r.getRoomType().equals(x.getRoomType()) && Integer.valueOf(0).equals(x.getStatus())
                        && !occupied.contains(x.getId()) && !reserved.contains(x.getId()))
                .min(Comparator.comparing((RoomDO x) -> seats(x) < r.getGuestCount()).thenComparing(ReservationService::seats)
                        .thenComparing(x -> x.getSort() == null ? 0 : x.getSort()).thenComparing(RoomDO::getId))
                .map(RoomDO::getId).orElse(null);
    }

    /**
     * 最多能接几位：客位数是做足疗的位子，不是包房能坐的人数，所以只有纯足疗房（一人一位）按它限制；
     * K歌房、K歌+足疗房坐得下多少人系统没有登记，视为不限。
     */
    static int seats(RoomDO room) {
        return !RoomTypeEnum.SPA.name().equals(room.getRoomType()) || room.getSeatCount() == null || room.getSeatCount() <= 0
                ? Integer.MAX_VALUE : room.getSeatCount();
    }

    /** 收款扩展点回调（收款事务内）：预订必须已到店、定金已收、账单是预订开台的会话（或其并入目标）的账单 */
    void onApplyDeposit(BillDO bill, BillPaymentDO payment, Long reservationId) {
        ReservationDO r = validate(reservationId);
        if (payment.getAmount() != r.getDepositAmount().longValue()) {
            throw exception(DEPOSIT_AMOUNT_MISMATCH, payment.getAmount(), r.getDepositAmount());
        }
        RoomSessionDO billing = r.getSessionId() == null ? null : svcSessionResolver.billingSession(r.getSessionId());
        if (billing == null || !Objects.equals(billing.getId(), bill.getSessionId())) {
            throw exception(RESERVATION_NOT_FOR_BILL);
        }
        if (reservationMapper.applyDeposit(r.getId()) != 1) {
            throw exception(DEPOSIT_STATUS_INVALID, reservationMapper.selectById(r.getId()).getDepositStatus(), "抵扣账单");
        }
    }

    // ==================== 查询 ====================

    public List<ReservationView> list(LocalDate businessDate, String status, String countryCode, String mobile) {
        releaseOverdue();
        Long accountId = null;
        if (StrUtil.isNotBlank(mobile)) {
            accountId = svcContext.findAccountId(countryCode, mobile);
            if (accountId == null) {
                return List.of();
            }
        }
        return reservationMapper.selectListByFilter(businessDate, StrUtil.blankToDefault(status, null), accountId).stream()
                .map(this::view).toList();
    }

    /** 某手机号在本店的爽约次数（前台预订时参考） */
    public long noShowCount(String countryCode, String mobile) {
        Long accountId = svcContext.findAccountId(countryCode, mobile);
        if (accountId == null) {
            return 0;
        }
        return reservationMapper.selectListByFilter(null, ReservationDO.NO_SHOW, accountId).size();
    }

    /** 爽约次数：本店 + 本品牌所有门店（按全局账号 = 手机号盲索引统计） */
    public record NoShowStats(long storeCount, long brandCount) {
    }

    /**
     * 某手机号的爽约次数：本店与本品牌所有门店。品牌级统计跨门店（StoreUtils.executeIgnore），只返回计数、不返回别店明细，
     * 仍受租户隔离与行级安全约束（只统计本品牌）。
     */
    public NoShowStats noShowStats(String countryCode, String mobile) {
        Long accountId = svcContext.findAccountId(countryCode, mobile);
        if (accountId == null) {
            return new NoShowStats(0, 0);
        }
        long store = reservationMapper.selectCountByAccountAndStatus(accountId, ReservationDO.NO_SHOW);
        Long brand = StoreUtils.executeIgnore(
                (Supplier<Long>) () -> reservationMapper.selectCountByAccountAndStatus(accountId, ReservationDO.NO_SHOW));
        return new NoShowStats(store, brand == null ? 0 : brand);
    }

    public ReservationView get(Long id) {
        releaseOverdue();
        return view(validate(id));
    }

    /** 房态"预订将至"：待到店、指定了包房、开始时间在 soonMinutes 内（含已开始但在保留时间内的） */
    public List<ReservationDO> upcoming(LocalDateTime nowUtc) {
        int soon = configService.getInt(SvcConfigKeys.RESERVATION_SOON_MINUTES);
        return reservationMapper.selectBookedStartingBefore(nowUtc.plusMinutes(soon)).stream()
                .filter(r -> r.getRoomId() != null && r.getHoldUntilUtc().isAfter(nowUtc)).toList();
    }

    private ReservationView view(ReservationDO r) {
        ReservationView v = new ReservationView();
        v.setReservation(r);
        StoreDO store = svcContext.store();
        v.setStartLocal(SvcContext.toLocal(store, r.getStartUtc()).toString());
        v.setEndLocal(SvcContext.toLocal(store, r.getEndUtc()).toString());
        if (r.getRoomId() != null) {
            RoomDO room = roomMapper.selectById(r.getRoomId());
            v.setRoomNo(room != null ? room.getRoomNo() : null);
        }
        v.setMobileMasked(svcContext.maskedMobile(r.getAccountId()));
        return v;
    }

    ReservationDO validate(Long id) {
        ReservationDO r = id == null ? null : reservationMapper.selectById(id);
        if (r == null) {
            throw exception(RESERVATION_NOT_EXISTS);
        }
        return r;
    }

    /** 排他约束冲突（同一包房时段重叠）翻译为业务错误 */
    static RuntimeException translateExclusion(DataAccessException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && SQLSTATE_EXCLUSION_VIOLATION.equals(sql.getSQLState())) {
                return new ServiceException(RESERVATION_ROOM_CONFLICT);
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return e;
    }

}
