package cn.iocoder.yudao.module.trade.service.cancel;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.SessionCancelAuditDO;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import cn.iocoder.yudao.module.trade.framework.TradeConfigKeys;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import cn.iocoder.yudao.module.trade.event.RoomSessionEventPublisher;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 误开台取消（替代"不足 1 分钟不收低消"的约定）。门店级。
 *
 * - 开台后 N 分钟内（配置 trade.session.cancelGraceMinutes，默认 5，品牌 / 门店可配）且账单没有明细
 *   （明细全部被冲销也算没有）→ 店员直接取消。
 * - 超过 N 分钟或已有明细 → 需要店长授权（权限 trade:session:cancel-override）并填写原因，标记"授权取消"。
 * - 取消：会话 CANCELLED、释放包房、账单 CANCELLED（不计费），写防飞单审计表。只有消费中（OPEN）的会话能取消。
 *
 * 并发：先对账单头做条件更新（OPEN → CANCELLED），与加单（nextItemSeqIfOpen）和结账（lockForSettle）争同一行锁；
 * 之后读到的明细就是最终明细，校验不通过则整个事务回滚。
 */
@Service
public class SessionCancelService {

    public static final String PERMISSION_OVERRIDE = "trade:session:cancel-override";

    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private BillMapper billMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private SessionCancelAuditMapper auditMapper;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private RoomSessionEventPublisher eventPublisher;
    @Resource
    private TradeClock clock;
    @Resource
    private org.springframework.beans.factory.ObjectProvider<cn.iocoder.yudao.module.trade.service.bill.SessionCloseGuard> closeGuards;
    /** 扩展点：经理授权（授权码 / 远程审批），由防飞单模块实现；没有实现时只认 canOverride */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<SensitiveOperationGuard> tradeSensitiveOperationGuards;

    /** 是否需要授权：超过宽限期，或账单有未冲销的明细 */
    public static boolean needsOverride(Duration openFor, int graceMinutes, boolean hasItems) {
        return hasItems || openFor.compareTo(Duration.ofMinutes(graceMinutes)) > 0;
    }

    /** 账单是否有"有效明细"：任何非冲销行且未被冲销（加了又全部冲销 = 没有） */
    public static boolean hasEffectiveItems(Collection<BillItemDO> items) {
        Set<Long> reversed = items.stream().map(BillItemDO::getReversesItemId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return items.stream().anyMatch(i -> !BillService.TYPE_VOID.equals(i.getItemType()) && !reversed.contains(i.getId()));
    }

    /**
     * 取消开台会话（幂等：同一幂等键重复调用返回同一审计记录）。
     *
     * @param operatorUserId 操作人
     * @param canOverride    操作人是否持有 {@link #PERMISSION_OVERRIDE}（由调用方用芋道权限判断）
     */
    public SessionCancelAuditDO cancel(Long sessionId, String reason, String idempotencyKey, Long operatorUserId,
                                       boolean canOverride) {
        SessionCancelAuditDO existing = auditMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        RoomSessionDO session = sessionMapper.selectById(sessionId);
        if (session == null) {
            throw exception(SESSION_NOT_EXISTS);
        }
        BillDO bill = billMapper.selectBySessionId(sessionId);
        if (!RoomSessionService.OPEN.equals(session.getStatus()) || bill == null) {
            throw exception(SESSION_NOT_OPEN);
        }
        int graceMinutes = moozuConfigService.getInt(TradeConfigKeys.CANCEL_GRACE_MINUTES);
        Instant now = clock.now();
        LocalDateTime nowUtc = BusinessDayUtils.utc(now);
        try {
            return transactionTemplate.execute(status -> {
                // 1. 锁账单头：只有 OPEN（未结账、未并入、无收款）才成功
                if (billMapper.markCancelled(bill.getId()) != 1) {
                    throw exception(SESSION_NOT_OPEN);
                }
                if (!sessionMapper.selectListByMergedInto(sessionId).isEmpty()) {
                    throw exception(SESSION_CANCEL_HAS_MERGED);
                }
                // 扩展点：如钟房模块"有未下钟的技师不能取消"
                if (closeGuards != null) {
                    closeGuards.orderedStream().forEach(g -> g.beforeClose(List.of(sessionId),
                            cn.iocoder.yudao.module.trade.service.bill.SessionCloseGuard.Action.CANCEL));
                }
                // 2. 判断是否需要授权
                List<BillItemDO> items = itemMapper.selectListByBillIds(List.of(bill.getId()));
                boolean hasItems = hasEffectiveItems(items);
                Duration openFor = Duration.between(session.getOpenedAtUtc().toInstant(ZoneOffset.UTC), now);
                if (openFor.isNegative()) {
                    openFor = Duration.ZERO;
                }
                boolean override = needsOverride(openFor, graceMinutes, hasItems);
                Long authorizer = null;
                if (override) {
                    // 操作人有越权权限 → 本人授权；否则用请求携带的经理授权码 / 远程审批（扩展点，写授权审计）
                    long amount = items.stream().mapToLong(i -> i.getAmount() == null ? 0 : i.getAmount()).sum();
                    authorizer = authorizeOverride(new SensitiveOperationGuard.OverrideRequest(
                            SensitiveOperationGuard.OpType.SESSION_CANCEL, sessionId, bill.getId(), "SESSION", sessionId,
                            Math.max(0, amount), operatorUserId, canOverride, reason));
                    if (authorizer == null) {
                        throw exception(SESSION_CANCEL_NEED_AUTH, graceMinutes);
                    }
                }
                if (override && StrUtil.isBlank(reason)) {
                    throw exception(SESSION_CANCEL_REASON_REQUIRED);
                }
                // 3. 会话取消、释放包房
                RoomOccupancyDO active = occupancyMapper.selectActiveBySession(sessionId);
                if (sessionMapper.markCancelled(sessionId, nowUtc) != 1) {
                    throw exception(SESSION_NOT_OPEN);
                }
                occupancyMapper.closeAllActive(List.of(sessionId), nowUtc);
                eventPublisher.publish(RoomSessionEvent.Type.CANCELLED, sessionId, List.of(),
                        active != null ? List.of(active.getRoomId()) : List.of(), nowUtc);
                // 4. 防飞单审计
                SessionCancelAuditDO audit = new SessionCancelAuditDO();
                audit.setSessionId(sessionId);
                audit.setBillId(bill.getId());
                audit.setRoomId(active != null ? active.getRoomId() : null);
                audit.setBusinessDate(session.getBusinessDate());
                audit.setOpenedAtUtc(session.getOpenedAtUtc());
                audit.setCancelledAtUtc(nowUtc);
                audit.setOpenSeconds(openFor.getSeconds());
                audit.setGraceMinutes(graceMinutes);
                audit.setHadItems(hasItems);
                audit.setOverridden(override);
                audit.setOperatorUserId(operatorUserId);
                audit.setAuthorizerUserId(override ? authorizer : null);
                audit.setReason(StrUtil.isBlank(reason) ? null : reason.trim());
                audit.setIdempotencyKey(idempotencyKey);
                audit.setOrigin(TradeOrigin.get());
                auditMapper.insert(audit);
                return audit;
            });
        } catch (DuplicateKeyException e) {
            SessionCancelAuditDO winner = auditMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return winner;
            }
            throw exception(SESSION_NOT_OPEN);
        }
    }

    private Long authorizeOverride(SensitiveOperationGuard.OverrideRequest request) {
        SensitiveOperationGuard guard = tradeSensitiveOperationGuards != null ? tradeSensitiveOperationGuards.getIfAvailable() : null;
        if (guard == null) {
            return request.operatorHasPermission() ? request.operatorUserId() : null;
        }
        return guard.authorizeOverride(request);
    }

    /** 按营业日查询取消记录（给日报 / 防飞单分析用） */
    public List<SessionCancelAuditDO> listByBusinessDate(LocalDate businessDate) {
        return auditMapper.selectListByBusinessDate(businessDate);
    }

}
