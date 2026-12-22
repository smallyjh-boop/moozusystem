package cn.iocoder.yudao.module.trade.service.session;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.member.api.BrandMemberTradeApi;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import cn.iocoder.yudao.module.trade.event.RoomSessionEventPublisher;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 开台会话：开台、转房（关一段开一段）、并房（会话合并）。门店级，必须在门店上下文中调用。
 *
 * 并发约束：包房占用靠 moozu_room_occupancy 的唯一索引（tenant_id, store_id, active_room_id）兜底；
 * 需要"账单仍在消费中"的操作先对账单头做条件更新（status = 'OPEN'），与结账互斥。
 */
@Service
public class RoomSessionService {

    public static final String OPEN = "OPEN";
    public static final String SETTLING = "SETTLING";
    public static final String CLOSED = "CLOSED";
    public static final String MERGED = "MERGED";
    /** 误开台取消（见 SessionCancelService） */
    public static final String CANCELLED = "CANCELLED";

    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private BillMapper billMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private TradeClock clock;
    @Resource
    private BrandMemberTradeApi memberApi;
    @Resource
    private RoomSessionEventPublisher eventPublisher;

    /** 开台（幂等）：同一幂等键重复调用返回同一会话；包房已占用则失败 */
    public Long open(Long roomId, int guestCount, String idempotencyKey) {
        return open(roomId, guestCount, null, idempotencyKey);
    }

    /** 开台并绑定会员（memberId 可空；会员必须属于当前品牌且未停用） */
    public Long open(Long roomId, int guestCount, Long memberId, String idempotencyKey) {
        RoomSessionDO existing = sessionMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing.getId();
        }
        RoomDO room = roomMapper.selectById(roomId);
        if (room == null || room.getStatus() != 0) {
            throw exception(ROOM_NOT_AVAILABLE);
        }
        if (memberId != null) {
            memberApi.validateBindable(memberId);
        }
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        Instant now = clock.now();
        LocalDateTime nowUtc = BusinessDayUtils.utc(now);
        try {
            return transactionTemplate.execute(status -> {
                RoomSessionDO session = new RoomSessionDO();
                session.setBusinessDate(BusinessDayUtils.businessDate(store, now));
                session.setStatus(OPEN);
                session.setGuestCount(guestCount);
                session.setOpenedAtUtc(nowUtc);
                session.setIdempotencyKey(idempotencyKey);
                session.setOrigin(TradeOrigin.get());
                session.setMemberId(memberId);
                sessionMapper.insert(session);
                insertSegment(session.getId(), room, nowUtc);
                BillDO bill = new BillDO();
                bill.setSessionId(session.getId());
                bill.setBusinessDate(session.getBusinessDate());
                bill.setCurrency(store.getCurrency());
                bill.setStatus(OPEN);
                bill.setAmountDue(0L);
                bill.setPaidAmount(0L);
                bill.setItemSeq(0);
                billMapper.insert(bill);
                eventPublisher.publish(RoomSessionEvent.Type.OPENED, session.getId(), List.of(room.getId()), List.of(),
                        nowUtc);
                return session.getId();
            });
        } catch (DuplicateKeyException e) {
            RoomSessionDO winner = sessionMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return winner.getId();
            }
            throw exception(ROOM_OCCUPIED);
        }
    }

    /**
     * 绑定会员到会话（开台后、结账前；memberId 为空即解绑）。与结账互斥：先锁账单头（必须仍在消费中）。
     * 结账计价时按绑定的会员取等级（RoomPricingService）。
     */
    public void bindMember(Long sessionId, Long memberId) {
        validateOpen(sessionId);
        if (memberId != null) {
            memberApi.validateBindable(memberId);
        }
        transactionTemplate.executeWithoutResult(status -> {
            lockOpenBill(sessionId);
            if (sessionMapper.updateMember(sessionId, memberId) != 1) {
                throw exception(SESSION_NOT_OPEN);
            }
        });
    }

    /** 转房（幂等：已在目标包房则直接返回） */
    public void transfer(Long sessionId, Long toRoomId) {
        RoomSessionDO session = validateOpen(sessionId);
        RoomOccupancyDO current = occupancyMapper.selectActiveBySession(sessionId);
        if (current != null && Objects.equals(current.getRoomId(), toRoomId)) {
            return;
        }
        RoomDO toRoom = roomMapper.selectById(toRoomId);
        if (toRoom == null || toRoom.getStatus() != 0) {
            throw exception(ROOM_NOT_AVAILABLE);
        }
        LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
        try {
            transactionTemplate.executeWithoutResult(status -> {
                lockOpenBill(session.getId());
                if (current != null && occupancyMapper.closeSegment(current.getId(), nowUtc) != 1) {
                    throw exception(SESSION_NOT_OPEN);
                }
                insertSegment(session.getId(), toRoom, nowUtc);
                eventPublisher.publish(RoomSessionEvent.Type.TRANSFERRED, session.getId(), List.of(toRoom.getId()),
                        current != null ? List.of(current.getRoomId()) : List.of(), nowUtc);
            });
        } catch (DuplicateKeyException e) {
            throw exception(ROOM_OCCUPIED);
        }
    }

    /** 并房：source 会话并入 target，source 的包房继续占用，结账时由 target 统一结 */
    public void merge(Long targetSessionId, Long sourceSessionId) {
        if (Objects.equals(targetSessionId, sourceSessionId)) {
            throw exception(SESSION_MERGE_SELF);
        }
        RoomSessionDO target = validateOpen(targetSessionId);
        RoomSessionDO source = validateOpen(sourceSessionId);
        transactionTemplate.executeWithoutResult(status -> {
            // 按会话编号顺序加锁，避免两个并房请求交叉加锁死锁
            Long first = Math.min(targetSessionId, sourceSessionId);
            Long second = Math.max(targetSessionId, sourceSessionId);
            lockOpenBill(first);
            lockOpenBill(second);
            BillDO sourceBill = billMapper.selectBySessionId(sourceSessionId);
            if (billMapper.markMerged(sourceBill.getId()) != 1
                    || sessionMapper.markMerged(sourceSessionId, targetSessionId) != 1) {
                throw exception(SESSION_NOT_OPEN);
            }
            sessionMapper.moveMergedChildren(sourceSessionId, targetSessionId);
            // 并入方绑了会员而主会话没有：会员随并房带到主会话（结账按主会话的会员计价）
            if (target.getMemberId() == null && source.getMemberId() != null) {
                sessionMapper.updateMember(targetSessionId, source.getMemberId());
            }
        });
    }

    public RoomSessionDO validateOpen(Long sessionId) {
        RoomSessionDO session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw exception(SESSION_NOT_EXISTS);
        }
        if (!OPEN.equals(session.getStatus())) {
            throw exception(SESSION_NOT_OPEN);
        }
        return session;
    }

    /** 对账单头做条件更新：只有 OPEN 才成功，并在事务内持有该行锁 */
    private void lockOpenBill(Long sessionId) {
        BillDO bill = billMapper.selectBySessionId(sessionId);
        if (bill == null || billMapper.nextItemSeqIfOpen(bill.getId()) != 1) {
            throw exception(BILL_NOT_OPEN);
        }
    }

    private void insertSegment(Long sessionId, RoomDO room, LocalDateTime startUtc) {
        // 锁包房行：与删除包房（锁包房行 + 占用检查）串行，已删除的包房不能再开台 / 转入
        // （同一包房的并发开台本来就由占用段唯一索引互斥，这里多一把短锁不影响吞吐）
        if (roomMapper.selectByIdForUpdate(room.getId()) == null) {
            throw exception(ROOM_NOT_AVAILABLE);
        }
        RoomOccupancyDO segment = new RoomOccupancyDO();
        segment.setSessionId(sessionId);
        segment.setRoomId(room.getId());
        segment.setRoomType(room.getRoomType());
        segment.setStartAtUtc(startUtc);
        segment.setActiveRoomId(room.getId());
        occupancyMapper.insert(segment);
    }

}
