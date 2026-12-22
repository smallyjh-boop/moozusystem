package cn.iocoder.yudao.module.clock.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.clock.dal.dataobject.*;
import cn.iocoder.yudao.module.clock.dal.mysql.*;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomSeatDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomSeatMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard;
import cn.iocoder.yudao.module.trade.service.guard.StoreLeaseWriteGuard;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.*;

/**
 * 钟单（门店级）：派钟（轮钟 / 点钟）→ 上钟 → 加钟（顾客确认）→ 下钟写账单 + 提成；或退钟。
 *
 * <h3>并发与锁顺序（防死锁：同一会话的操作都先锁账单头）</h3>
 * <ul>
 *     <li>派钟：账单头（OPEN 才成功，与结账互斥）→ 门店队列锁行（同一门店派钟串行）→ 技师工作状态（IDLE → BUSY 条件更新）→ 插入钟单</li>
 *     <li>下钟：账单头（OPEN 才成功）→ 钟单（IN_SERVICE → FINISHED）→ 加钟请求 → 技师工作状态 → 账单明细（BillService.addItem）→ 提成</li>
 *     <li>加钟确认：钟单（进行中才加钟数）→ 加钟请求（PENDING → CONFIRMED）</li>
 *     <li>结账（交易模块）：账单头 → SessionCloseGuard 检查未下钟的钟</li>
 * </ul>
 * 同一技师同一时段只能有一个钟：应用层由技师工作状态条件更新保证，数据库由钟单排他约束（btree_gist）兜底。
 */
@Service
public class ClockOrderService {

    private static final SecureRandom RANDOM = new SecureRandom();
    /** PostgreSQL 排他约束冲突 */
    private static final String SQLSTATE_EXCLUSION_VIOLATION = "23P01";

    @Resource
    private ClockOrderMapper orderMapper;
    @Resource
    private ClockExtensionMapper extensionMapper;
    @Resource
    private ClockCommissionMapper commissionMapper;
    @Resource
    private RotationMapper rotationMapper;
    @Resource
    private ClockQueueMapper queueMapper;
    @Resource
    private RotationService rotationService;
    @Resource
    private TechnicianService technicianService;
    @Resource
    private ServiceItemService itemService;
    @Resource
    private CommissionCalculator commissionCalculator;
    @Resource
    private ClockAuditWriter auditWriter;
    @Resource
    private ClockContext ctx;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomSeatMapper seatMapper;
    @Resource
    private BillMapper billMapper;
    @Resource
    private BillService billService;
    @Resource
    private TransactionTemplate transactionTemplate;
    /** 扩展点：经理授权（防飞单模块实现） */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<SensitiveOperationGuard> clockSensitiveOperationGuards;
    /** 扩展点：门店租约守卫（门店网关模块实现；顾客扫码确认加钟是不带 store-id 的直连写入） */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<StoreLeaseWriteGuard> clockLeaseWriteGuards;

    // ==================== 派钟 ====================

    /**
     * 派钟（幂等）。
     *
     * @param technicianId 为空 = 轮钟（系统按队列派）；非空 = 点钟（顾客指定技师）
     */
    public ClockOrderDO dispatch(Long sessionId, Long seatId, Long itemId, Long technicianId, String idempotencyKey,
                                 Long operator) {
        return doDispatch(sessionId, seatId, itemId, technicianId, technicianId == null, idempotencyKey, operator);
    }

    /**
     * 店内网关离线期间的派钟，恢复后重放（门店网关模块调用，业务时间由调用方固定为网关记录的发生时间）。
     * 技师已由网关在店内选定（轮钟按网关本地队列、点钟按顾客指定），这里按该技师派，派钟类型照网关记录（影响提成与回队位置）。
     */
    public ClockOrderDO dispatchReplayed(Long sessionId, Long seatId, Long itemId, Long technicianId, boolean rotation,
                                         String idempotencyKey) {
        return dispatchReplayed(sessionId, seatId, itemId, technicianId, rotation, idempotencyKey, null);
    }

    /** 同上，带操作人（员工断网页派的钟，H2） */
    public ClockOrderDO dispatchReplayed(Long sessionId, Long seatId, Long itemId, Long technicianId, boolean rotation,
                                         String idempotencyKey, Long operator) {
        if (technicianId == null) {
            throw new IllegalArgumentException("重放派钟必须带技师");
        }
        return doDispatch(sessionId, seatId, itemId, technicianId, rotation, idempotencyKey, operator);
    }

    private ClockOrderDO doDispatch(Long sessionId, Long seatId, Long itemId, Long technicianId, boolean rotationType,
                                    String idempotencyKey, Long operator) {
        ClockOrderDO existing = orderMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        RoomSessionDO session = sessionMapper.selectById(sessionId);
        if (session == null || !RoomSessionService.OPEN.equals(session.getStatus())) {
            throw exception(SESSION_NOT_OPEN);
        }
        BillDO bill = billMapper.selectBySessionId(sessionId);
        if (bill == null) {
            throw exception(SESSION_NOT_OPEN);
        }
        RoomOccupancyDO occupancy = occupancyMapper.selectActiveBySession(sessionId);
        RoomSeatDO seat = seatMapper.selectById(seatId);
        if (occupancy == null || seat == null || !seat.getRoomId().equals(occupancy.getRoomId())) {
            throw exception(SEAT_NOT_IN_SESSION);
        }
        ServiceItemDO item = itemService.validateEnabled(itemId);
        StoreDO store = ctx.store();
        if (!item.getCurrency().equals(store.getCurrency())) {
            throw exception(ITEM_CURRENCY_MISMATCH, item.getCurrency(), store.getCurrency());
        }
        boolean requested = technicianId != null;
        if (requested) {
            technicianService.validateActive(technicianId);
            if (!technicianService.hasSkill(technicianId, itemId)) {
                throw exception(TECHNICIAN_NO_SKILL, technicianService.get(technicianId).getTechnician().getTechNo());
            }
        }
        rotationService.ensureQueue();
        boolean seatAllowConcurrent = configService.getBool(ClockConfigKeys.SEAT_ALLOW_CONCURRENT);
        try {
            return transactionTemplate.execute(status -> {
                // 1. 账单头行锁：只有消费中的账单能派钟（与结账互斥）
                if (billMapper.lockIfOpen(bill.getId()) != 1) {
                    throw exception(SESSION_NOT_OPEN);
                }
                // 2. 门店队列锁：同一门店的派钟串行，读到的队列就是最终队列
                if (queueMapper.lock() != 1) {
                    throw new IllegalStateException("门店派钟锁行不存在");
                }
                // 客位行锁：与删除客位（门店模块 RoomServiceImpl.removeSeat）互斥；客位已被删除则拒绝
                if (seatMapper.selectByIdForUpdate(seatId) == null) {
                    throw exception(SEAT_NOT_IN_SESSION);
                }
                // 客位并发：配置不允许一个客位同时多个钟时，同一客位要等上一个钟下钟 / 退钟（在门店派钟锁内判断，无竞态）
                if (!seatAllowConcurrent && ClockRules.seatBlocked(false, orderMapper.selectActiveCountBySeat(seatId))) {
                    throw exception(SEAT_HAS_ACTIVE_ORDER);
                }
                LocalDateTime now = ctx.nowUtc();
                Long orderId = IdWorker.getId();
                // 3. 选技师并标记上钟中（条件更新 IDLE → BUSY）
                RotationDO chosen = requested ? takeRequested(technicianId, orderId) : takeFromQueue(itemId, orderId);
                // 4. 钟单（排他约束兜底：同一技师同一时段只能有一个钟）
                ClockOrderDO order = new ClockOrderDO();
                order.setId(orderId);
                order.setSessionId(sessionId);
                order.setRoomId(occupancy.getRoomId());
                order.setSeatId(seatId);
                order.setTechnicianId(chosen.getTechnicianId());
                order.setItemId(itemId);
                order.setItemName(item.getName());
                order.setItemPrice(item.getPrice());
                order.setCurrency(item.getCurrency());
                order.setDurationMinutes(item.getDurationMinutes());
                order.setDispatchType(rotationType ? ClockOrderDO.ROTATION : ClockOrderDO.REQUESTED);
                order.setStatus(ClockOrderDO.DISPATCHED);
                order.setExtensionUnits(0);
                order.setBusinessDate(ctx.businessDate());
                order.setDispatchedAtUtc(now);
                order.setSlotStartUtc(now);
                order.setPrevQueueAtUtc(chosen.getQueueAtUtc());
                order.setOperatorUserId(operator);
                order.setIdempotencyKey(idempotencyKey);
                orderMapper.insert(order);
                return orderMapper.selectById(orderId);
            });
        } catch (DuplicateKeyException e) {
            ClockOrderDO winner = orderMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return winner;
            }
            throw exception(IDEMPOTENCY_CONFLICT);
        } catch (DataAccessException e) {
            throw translateExclusion(e);
        }
    }

    private RotationDO takeRequested(Long technicianId, Long orderId) {
        RotationDO rotation = rotationMapper.selectByTechnicianId(technicianId);
        String techNo = technicianService.get(technicianId).getTechnician().getTechNo();
        if (rotation == null || RotationDO.OFF.equals(rotation.getWorkStatus())) {
            throw exception(TECHNICIAN_NOT_IDLE, techNo, "未上班");
        }
        if (rotationMapper.markBusy(rotation.getId(), orderId) != 1) {
            throw exception(TECHNICIAN_NOT_IDLE, techNo, RotationDO.RESTING.equals(rotation.getWorkStatus()) ? "休息中" : "上钟中");
        }
        return rotation;
    }

    private RotationDO takeFromQueue(Long itemId, Long orderId) {
        List<RotationStrategy.Candidate> queue = rotationService.idleQueue();
        Map<Long, List<Long>> skills = technicianService.skillsByTechnician(
                queue.stream().map(RotationStrategy.Candidate::technicianId).toList());
        for (RotationStrategy.Candidate c : queue) {
            if (!skills.getOrDefault(c.technicianId(), List.of()).contains(itemId)) {
                continue;
            }
            RotationDO rotation = rotationMapper.selectByTechnicianId(c.technicianId());
            if (rotation != null && rotationMapper.markBusy(rotation.getId(), orderId) == 1) {
                return rotation;
            }
        }
        throw exception(NO_IDLE_TECHNICIAN);
    }

    // ==================== 上钟 ====================

    /** 上钟（报钟开始）。operatorTechnicianId 非空时校验是本人的钟（技师端） */
    public ClockOrderDO start(Long orderId, Long operatorTechnicianId) {
        ClockOrderDO order = validateOrder(orderId, operatorTechnicianId);
        if (ClockOrderDO.IN_SERVICE.equals(order.getStatus())) {
            return order;
        }
        if (!ClockOrderDO.DISPATCHED.equals(order.getStatus())) {
            throw exception(ORDER_STATUS_INVALID, order.getStatus(), "上钟");
        }
        LocalDateTime now = ctx.nowUtc();
        LocalDateTime plannedEnd = ClockRules.plannedEnd(now, order.getDurationMinutes(), order.getExtensionUnits());
        if (orderMapper.start(orderId, now, plannedEnd) != 1) {
            ClockOrderDO latest = orderMapper.selectById(orderId);
            if (ClockOrderDO.IN_SERVICE.equals(latest.getStatus())) {
                return latest;
            }
            throw exception(ORDER_STATUS_INVALID, latest.getStatus(), "上钟");
        }
        return orderMapper.selectById(orderId);
    }

    // ==================== 加钟 ====================

    /** 加钟发起结果：明文令牌只在这里返回一次（生成包房二维码 / 推送小程序），库里只存摘要 */
    @Data
    public static class ExtensionRequest {
        private ClockExtensionDO extension;
        /** 一次性确认令牌（幂等重放时为空） */
        private String token;
        /** 是否已生效（品牌关闭了顾客确认时发起即生效） */
        private boolean applied;
    }

    /** 发起加钟（技师 / 服务员）。未确认前不计费；有效期见 clock.extension.confirmTtlMinutes */
    public ExtensionRequest requestExtension(Long orderId, int units, String idempotencyKey, Long operator,
                                             Long operatorTechnicianId) {
        ClockExtensionDO existing = extensionMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            ExtensionRequest r = new ExtensionRequest();
            r.setExtension(existing);
            r.setApplied(ClockExtensionDO.CONFIRMED.equals(existing.getStatus()));
            return r;
        }
        ClockOrderDO order = validateOrder(orderId, operatorTechnicianId);
        if (!ClockOrderDO.ACTIVE.contains(order.getStatus())) {
            throw exception(EXTENSION_ORDER_CLOSED);
        }
        // 过期的待确认请求先作废，免得挡住新的请求
        for (ClockExtensionDO pending : extensionMapper.selectPendingListByOrderId(orderId)) {
            if (!ctx.nowUtc().isBefore(pending.getExpiresAtUtc())) {
                expire(pending);
            } else {
                throw exception(EXTENSION_PENDING_EXISTS);
            }
        }
        boolean requireConfirm = configService.getBool(ClockConfigKeys.EXTENSION_REQUIRE_CONFIRM);
        int ttl = configService.getInt(ClockConfigKeys.EXTENSION_CONFIRM_TTL_MINUTES);
        String token = newToken();
        LocalDateTime now = ctx.nowUtc();
        ClockExtensionDO ext = new ClockExtensionDO();
        ext.setOrderId(orderId);
        ext.setUnits(units);
        ext.setMinutes(order.getDurationMinutes() * units);
        ext.setAmount(Math.multiplyExact(order.getItemPrice(), (long) units));
        ext.setStatus(ClockExtensionDO.PENDING);
        ext.setTokenHash(sha256(token));
        ext.setRequestedAtUtc(now);
        ext.setExpiresAtUtc(now.plusMinutes(ttl));
        ext.setRequestedByUserId(operator);
        ext.setIdempotencyKey(idempotencyKey);
        try {
            transactionTemplate.executeWithoutResult(status -> {
                extensionMapper.insert(ext);
                auditWriter.write(order, ext.getId(), ClockAuditDO.EXTENSION_REQUESTED, now, operator,
                        "发起加钟 " + units + " 个（" + ext.getMinutes() + " 分钟，金额 " + ext.getAmount() + "），"
                                + (requireConfirm ? "待顾客确认，" + ttl + " 分钟内有效" : "品牌关闭了顾客确认，直接生效"));
            });
        } catch (DuplicateKeyException e) {
            ClockExtensionDO winner = extensionMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                ExtensionRequest r = new ExtensionRequest();
                r.setExtension(winner);
                r.setApplied(ClockExtensionDO.CONFIRMED.equals(winner.getStatus()));
                return r;
            }
            throw exception(EXTENSION_PENDING_EXISTS);
        }
        ExtensionRequest r = new ExtensionRequest();
        r.setToken(token);
        if (!requireConfirm) {
            confirmInStore(ext.getId(), ClockExtensionDO.CHANNEL_AUTO, operator);
            r.setApplied(true);
        }
        r.setExtension(extensionMapper.selectById(ext.getId()));
        return r;
    }

    /** 顾客确认结果（给顾客端，不含内部字段） */
    public record ConfirmResult(Long extensionId, Long orderId, String itemName, int units, int minutes, long amount,
                                String status, LocalDateTime plannedEndAtUtc) {}

    /** 加钟确认前给顾客看的预览（moozu-module-app 追加）；timezone 为门店时区，顾客端按门店时区显示时间 */
    public record ExtensionPreview(Long extensionId, Long orderId, Long storeId, Long sessionId, Long roomId,
                                   String itemName, String techNo, int units, int minutes, long amount, String currency,
                                   String status, LocalDateTime expiresAtUtc, LocalDateTime plannedEndAtUtc,
                                   String timezone) {}

    /**
     * 凭一次性令牌预览加钟（不改状态、不消耗令牌）：项目、加几个钟、金额、技师工号、有效期。定位方式与 {@link #confirmByToken} 相同。
     */
    public ExtensionPreview previewByToken(String token) {
        if (StrUtil.isBlank(token)) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        String hash = sha256(token.trim());
        ClockExtensionDO ext = StoreUtils.executeIgnore(() -> extensionMapper.selectByTokenHashAcrossStores(hash));
        if (ext == null) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        return StoreUtils.execute(ext.getStoreId(), () -> {
            ClockOrderDO order = orderMapper.selectById(ext.getOrderId());
            TechnicianDO tech = technicianService.mapByIds(List.of(order.getTechnicianId())).get(order.getTechnicianId());
            String status = ext.getStatus();
            if (ClockExtensionDO.PENDING.equals(status) && !ctx.nowUtc().isBefore(ext.getExpiresAtUtc())) {
                status = ClockExtensionDO.EXPIRED; // 只读：不在预览里写库，确认时再作废
            }
            return new ExtensionPreview(ext.getId(), order.getId(), ext.getStoreId(), order.getSessionId(),
                    order.getRoomId(), order.getItemName(), tech == null ? null : tech.getTechNo(), ext.getUnits(),
                    ext.getMinutes(), ext.getAmount(), order.getCurrency(), status, ext.getExpiresAtUtc(),
                    order.getPlannedEndAtUtc(), storeTimezone());
        });
    }

    /**
     * 顾客扫码确认加钟（不需要登录，凭一次性令牌）。令牌只存摘要；按摘要跨门店定位（仍受租户隔离），再进入该门店上下文处理。
     */
    public ConfirmResult confirmByToken(String token) {
        if (StrUtil.isBlank(token)) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        String hash = sha256(token.trim());
        ClockExtensionDO ext = StoreUtils.executeIgnore(() -> extensionMapper.selectByTokenHashAcrossStores(hash));
        if (ext == null) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        return StoreUtils.execute(ext.getStoreId(), () -> {
            StoreLeaseWriteGuard guard = clockLeaseWriteGuards != null ? clockLeaseWriteGuards.getIfAvailable() : null;
            if (guard != null) {
                guard.checkCustomerWrite(); // 店内网关离线营业中：加钟要在店内（网关）确认
            }
            return confirmInStore(ext.getId(), ClockExtensionDO.CHANNEL_QR, null);
        });
    }

    /**
     * 店内网关离线期间顾客已确认的加钟，恢复后重放（门店网关模块调用，业务时间固定为网关记录的确认时间）。
     * 顾客凭网关本地生成的一次性确认码在店内确认，云端只按加钟请求的幂等键找到这次加钟并确认（渠道 GATEWAY）。
     */
    public ConfirmResult confirmReplayed(String extensionIdempotencyKey) {
        ClockExtensionDO ext = extensionMapper.selectByIdempotencyKey(extensionIdempotencyKey);
        if (ext == null) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        return confirmInStore(ext.getId(), ClockExtensionDO.CHANNEL_GATEWAY, null);
    }

    ConfirmResult confirmInStore(Long extensionId, String channel, Long operator) {
        ClockExtensionDO ext = extensionMapper.selectById(extensionId);
        if (ext == null) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        if (ClockExtensionDO.CONFIRMED.equals(ext.getStatus())) {
            return confirmResult(ext); // 重复扫码：幂等
        }
        if (!ClockExtensionDO.PENDING.equals(ext.getStatus())) {
            throw exception(ClockExtensionDO.EXPIRED.equals(ext.getStatus()) ? EXTENSION_EXPIRED : EXTENSION_NOT_PENDING,
                    ext.getStatus());
        }
        if (!ctx.nowUtc().isBefore(ext.getExpiresAtUtc())) {
            expire(ext);
            throw exception(EXTENSION_EXPIRED);
        }
        boolean applied = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
            LocalDateTime now = ctx.nowUtc();
            // 先锁钟单（与下钟、退钟同一行锁）：只有进行中的钟能加钟
            if (orderMapper.addExtensionUnits(ext.getOrderId(), ext.getUnits()) != 1) {
                return false;
            }
            if (extensionMapper.resolve(ext.getId(), ClockExtensionDO.CONFIRMED, now, channel) != 1) {
                throw exception(EXTENSION_NOT_PENDING, extensionMapper.selectById(ext.getId()).getStatus());
            }
            ClockOrderDO order = orderMapper.selectById(ext.getOrderId());
            if (order.getStartedAtUtc() != null) {
                orderMapper.setPlannedEnd(order.getId(),
                        ClockRules.plannedEnd(order.getStartedAtUtc(), order.getDurationMinutes(), order.getExtensionUnits()));
            }
            auditWriter.write(order, ext.getId(), ClockAuditDO.EXTENSION_CONFIRMED, now, operator,
                    (ClockExtensionDO.CHANNEL_AUTO.equals(channel) ? "免确认直接生效"
                            : ClockExtensionDO.CHANNEL_GATEWAY.equals(channel) ? "顾客凭店内网关确认码确认（离线重放）"
                            : "顾客扫码确认") + "：加钟 "
                            + ext.getUnits() + " 个，累计已确认 " + order.getExtensionUnits() + " 个");
            return true;
        }));
        if (!applied) {
            // 钟已结束（下钟 / 退钟），作废这次加钟
            cancelPending(ext, "钟已结束，加钟作废");
            throw exception(EXTENSION_ORDER_CLOSED);
        }
        return confirmResult(extensionMapper.selectById(extensionId));
    }

    /** 撤回待确认的加钟（技师 / 服务员） */
    public void cancelExtension(Long extensionId, Long operator) {
        ClockExtensionDO ext = extensionMapper.selectById(extensionId);
        if (ext == null) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        if (!ClockExtensionDO.PENDING.equals(ext.getStatus())) {
            throw exception(EXTENSION_NOT_PENDING, ext.getStatus());
        }
        transactionTemplate.executeWithoutResult(status -> {
            LocalDateTime now = ctx.nowUtc();
            if (extensionMapper.resolve(ext.getId(), ClockExtensionDO.CANCELLED, now, null) == 1) {
                auditWriter.write(orderMapper.selectById(ext.getOrderId()), ext.getId(), ClockAuditDO.EXTENSION_CANCELLED,
                        now, operator, "撤回加钟 " + ext.getUnits() + " 个");
            }
        });
    }

    private ConfirmResult confirmResult(ClockExtensionDO ext) {
        ClockOrderDO order = orderMapper.selectById(ext.getOrderId());
        return new ConfirmResult(ext.getId(), ext.getOrderId(), order.getItemName(), ext.getUnits(), ext.getMinutes(),
                ext.getAmount(), ext.getStatus(), order.getPlannedEndAtUtc());
    }

    /** 超时作废（单独事务，写审计） */
    void expire(ClockExtensionDO ext) {
        transactionTemplate.executeWithoutResult(status -> resolveUnconfirmed(ext, ctx.nowUtc(), null));
    }

    private void cancelPending(ClockExtensionDO ext, String reason) {
        transactionTemplate.executeWithoutResult(status -> {
            LocalDateTime now = ctx.nowUtc();
            if (extensionMapper.resolve(ext.getId(), ClockExtensionDO.CANCELLED, now, null) == 1) {
                auditWriter.write(orderMapper.selectById(ext.getOrderId()), ext.getId(), ClockAuditDO.EXTENSION_CANCELLED,
                        now, null, reason);
            }
        });
    }

    /** 未确认的加钟收尾：过了有效期 → EXPIRED，否则（钟已结束）→ CANCELLED；都不计费，写审计。调用方负责事务 */
    private void resolveUnconfirmed(ClockExtensionDO ext, LocalDateTime now, String closedReason) {
        boolean expired = !now.isBefore(ext.getExpiresAtUtc());
        String to = expired ? ClockExtensionDO.EXPIRED : ClockExtensionDO.CANCELLED;
        if (extensionMapper.resolve(ext.getId(), to, now, null) == 1) {
            auditWriter.write(orderMapper.selectById(ext.getOrderId()), ext.getId(),
                    expired ? ClockAuditDO.EXTENSION_EXPIRED : ClockAuditDO.EXTENSION_CANCELLED, now, null,
                    (expired ? "顾客未在有效期内确认，加钟作废不计费" : StrUtil.blankToDefault(closedReason, "加钟作废"))
                            + "（" + ext.getUnits() + " 个，金额 " + ext.getAmount() + "）");
        }
    }

    // ==================== 下钟 ====================

    /**
     * 下钟（幂等：已下钟直接返回）：按项目价 × 计费钟数（1 + 已确认加钟）写账单明细（SERVICE，幂等键 clock:钟单号），
     * 按规则引擎计算提成并存档，技师回到队列。账单已进入结账时拒绝（请先取消结账）。
     */
    public ClockOrderDO finish(Long orderId, Long operator, Long operatorTechnicianId) {
        ClockOrderDO order = validateOrder(orderId, operatorTechnicianId);
        if (ClockOrderDO.FINISHED.equals(order.getStatus())) {
            return order;
        }
        if (!ClockOrderDO.IN_SERVICE.equals(order.getStatus())) {
            throw exception(ORDER_STATUS_INVALID, order.getStatus(), "下钟（请先上钟）");
        }
        RoomSessionDO billSession = billingSession(order.getSessionId());
        BillDO bill = billMapper.selectBySessionId(billSession.getId());
        StoreDO store = ctx.store();
        TechnicianDO technician = technicianService.get(order.getTechnicianId()).getTechnician();
        ServiceItemDO item = itemService.get(order.getItemId());
        boolean keepsPosition = configService.getBool(ClockConfigKeys.REQUESTED_KEEPS_POSITION);
        int overtimeGrace = configService.getInt(ClockConfigKeys.OVERTIME_GRACE_MINUTES);
        int earlyTolerance = configService.getInt(ClockConfigKeys.EARLY_TOLERANCE_MINUTES);
        ClockConfigKeys.EarlyChargeMode earlyMode = configService.getEnum(ClockConfigKeys.EARLY_CHARGE_MODE,
                ClockConfigKeys.EarlyChargeMode.class);
        transactionTemplate.executeWithoutResult(status -> {
            // 1. 账单头行锁：结账中 / 已结清不能再写账
            if (bill == null || billMapper.lockIfOpen(bill.getId()) != 1) {
                throw exception(BILL_SETTLING_CANNOT_FINISH);
            }
            LocalDateTime now = ctx.nowUtc();
            // 2. 钟单 IN_SERVICE → FINISHED（行锁，与加钟确认 / 退钟互斥）
            if (orderMapper.finish(orderId, now) != 1) {
                throw exception(ORDER_STATUS_INVALID, orderMapper.selectById(orderId).getStatus(), "下钟");
            }
            ClockOrderDO o = orderMapper.selectById(orderId);
            // 3. 未确认的加钟：不计费，作废并审计
            for (ClockExtensionDO pending : extensionMapper.selectPendingListByOrderId(orderId)) {
                resolveUnconfirmed(pending, now, "钟已下钟，顾客未确认的加钟作废不计费");
            }
            int fullUnits = ClockRules.billedUnits(o.getExtensionUnits());
            int actual = ClockRules.actualMinutes(o.getStartedAtUtc(), now);
            LocalDateTime plannedEnd = ClockRules.plannedEnd(o.getStartedAtUtc(), o.getDurationMinutes(), o.getExtensionUnits());
            boolean overtime = ClockRules.overtimeUnconfirmed(plannedEnd, now, overtimeGrace);
            boolean early = !overtime && ClockRules.earlyFinish(plannedEnd, now, earlyTolerance);
            // 提前下钟按配置 clock.finish.earlyChargeMode 计费（默认仍收整钟）
            ClockRules.Billing billing = ClockRules.billing(o.getItemPrice(), fullUnits, o.getDurationMinutes(), actual,
                    early, earlyMode);
            int units = billing.units();
            long amount = billing.amount();
            if (overtime) {
                auditWriter.write(o, null, ClockAuditDO.OVERTIME_UNCONFIRMED, now, operator,
                        "实际 " + actual + " 分钟，已确认 " + (o.getDurationMinutes() * fullUnits) + " 分钟，超出部分没有顾客确认，不计费");
            } else if (early) {
                auditWriter.write(o, null, ClockAuditDO.EARLY_FINISH, now, operator,
                        "实际 " + actual + " 分钟，应做 " + (o.getDurationMinutes() * fullUnits) + " 分钟，提前下钟（"
                                + (billing.reduced() ? "按实际时长计 " + billing.halfSlots() + " 个半钟，金额 " + amount
                                : "仍按 " + fullUnits + " 个钟计费") + "）");
            }
            // 4. 账单明细（只追加，幂等键 clock:钟单号）；并房后写入并入目标的账单
            String name = o.getItemName() + "（" + technician.getTechNo() + " 号"
                    + (ClockOrderDO.REQUESTED.equals(o.getDispatchType()) ? "，点钟" : "，轮钟")
                    + (o.getExtensionUnits() > 0 ? "，加钟 " + o.getExtensionUnits() : "")
                    + (billing.reduced() ? "，提前下钟按 " + actual + " 分钟计" : "") + "）";
            // 关联服务项目编号（CLOCK_ITEM），次卡按它匹配适用项；金额不受影响
            BillItemDO billItem = billing.reduced()
                    ? billService.addItem(billSession.getId(), BillService.TYPE_SERVICE, name, 1, amount,
                    BillService.REF_CLOCK_ITEM, o.getItemId(), "clock:" + o.getId())
                    : billService.addItem(billSession.getId(), BillService.TYPE_SERVICE, name, units,
                    o.getItemPrice(), BillService.REF_CLOCK_ITEM, o.getItemId(), "clock:" + o.getId());
            // 5. 提成（规则引擎 COMMISSION），存规则版本与计价过程
            boolean requested = ClockOrderDO.REQUESTED.equals(o.getDispatchType());
            CommissionCalculator.Result c = commissionCalculator.calculate(item.getCommissionRuleId(), store.getCurrency(),
                    technician.getLevel(), amount, requested, item.getCode(), ClockContext.toInstant(now));
            ClockCommissionDO commission = new ClockCommissionDO();
            commission.setOrderId(o.getId());
            commission.setTechnicianId(o.getTechnicianId());
            commission.setItemId(o.getItemId());
            commission.setBusinessDate(o.getBusinessDate());
            commission.setRequested(requested);
            commission.setTechnicianLevel(technician.getLevel());
            commission.setItemAmount(amount);
            commission.setCommissionAmount(c.commission());
            commission.setCurrency(store.getCurrency());
            commission.setRuleId(c.ruleId());
            commission.setRuleVersion(c.ruleVersion());
            commission.setDetail(c.detailJson());
            commissionMapper.insert(commission);
            orderMapper.setBilling(orderId, actual, units, amount, billItem.getId(), operator);
            // 6. 技师回到队列
            RotationDO rotation = rotationMapper.selectByTechnicianId(o.getTechnicianId());
            if (rotation != null) {
                rotationMapper.release(rotation.getId(), orderId, ClockRules.queueAtAfter(o, true, keepsPosition, now), now);
            }
        });
        return orderMapper.selectById(orderId);
    }

    /** 下钟写账的会话：会话被并房后写入并入目标（沿 merged_into 链） */
    private RoomSessionDO billingSession(Long sessionId) {
        RoomSessionDO s = sessionMapper.selectById(sessionId);
        for (int i = 0; i < 10 && s != null && s.getMergedIntoSessionId() != null; i++) {
            s = sessionMapper.selectById(s.getMergedIntoSessionId());
        }
        if (s == null) {
            throw exception(BILL_SETTLING_CANNOT_FINISH);
        }
        return s;
    }

    // ==================== 退钟 ====================

    /**
     * 退钟：未上钟随时可退；上钟后宽限期（clock.refund.graceMinutes）内可退，超过需店长授权并填原因。不计费，写审计。
     */
    public ClockOrderDO cancel(Long orderId, String reason, Long operator, boolean canOverride) {
        ClockOrderDO order = validateOrder(orderId, null);
        if (ClockOrderDO.CANCELLED.equals(order.getStatus())) {
            return order;
        }
        if (!ClockOrderDO.ACTIVE.contains(order.getStatus())) {
            throw exception(ORDER_STATUS_INVALID, order.getStatus(), "退钟");
        }
        int grace = configService.getInt(ClockConfigKeys.REFUND_GRACE_MINUTES);
        boolean keepsPosition = configService.getBool(ClockConfigKeys.REQUESTED_KEEPS_POSITION);
        ClockConfigKeys.RefundQueuePosition queueMode = configService.getEnum(ClockConfigKeys.REFUND_QUEUE_POSITION,
                ClockConfigKeys.RefundQueuePosition.class);
        LocalDateTime now = ctx.nowUtc();
        boolean override = ClockRules.refundNeedsOverride(order, now, grace);
        SensitiveOperationGuard guard = clockSensitiveOperationGuards != null ? clockSensitiveOperationGuards.getIfAvailable() : null;
        if (override && !canOverride && (guard == null || !guard.hasCredential())) {
            throw exception(REFUND_NEED_AUTH, grace);
        }
        if (override && StrUtil.isBlank(reason)) {
            throw exception(REFUND_REASON_REQUIRED);
        }
        boolean served = ClockOrderDO.IN_SERVICE.equals(order.getStatus());
        transactionTemplate.executeWithoutResult(status -> {
            if (override && guard != null) {
                // 经理授权（操作人有权限 / 授权码 / 远程审批），与退钟同一事务：退钟失败则授权码不消耗
                long amount = order.getItemPrice() * (1L + (order.getExtensionUnits() == null ? 0 : order.getExtensionUnits()));
                Long authorizer = guard.authorizeOverride(new SensitiveOperationGuard.OverrideRequest(
                        SensitiveOperationGuard.OpType.CLOCK_REFUND, order.getSessionId(), null, "CLOCK_ORDER", orderId,
                        amount, operator, canOverride, reason));
                if (authorizer == null) {
                    throw exception(REFUND_NEED_AUTH, grace);
                }
            }
            if (orderMapper.cancel(orderId, order.getStatus(), now, StrUtil.trimToNull(reason), operator) != 1) {
                throw exception(ORDER_STATUS_INVALID, orderMapper.selectById(orderId).getStatus(), "退钟");
            }
            for (ClockExtensionDO pending : extensionMapper.selectPendingListByOrderId(orderId)) {
                resolveUnconfirmed(pending, now, "已退钟，加钟作废");
            }
            RotationDO rotation = rotationMapper.selectByTechnicianId(order.getTechnicianId());
            if (rotation != null) {
                rotationMapper.release(rotation.getId(), orderId,
                        ClockRules.queueAtAfterRefund(order, served, keepsPosition, queueMode, now), served ? now : null);
            }
            String detail = (served ? "上钟 " + ClockRules.actualMinutes(order.getStartedAtUtc(), now) + " 分钟后退钟" : "未上钟退钟")
                    + "，不计费" + (StrUtil.isBlank(reason) ? "" : "；原因：" + reason.trim());
            auditWriter.write(order, null, override ? ClockAuditDO.ORDER_CANCELLED_OVERRIDE : ClockAuditDO.ORDER_CANCELLED,
                    now, operator, detail);
        });
        return orderMapper.selectById(orderId);
    }

    // ==================== 查询 ====================

    public ClockOrderDO get(Long orderId) {
        return orderMapper.selectById(orderId);
    }

    public List<ClockOrderDO> listBySession(Long sessionId) {
        return orderMapper.selectListBySessionIds(billService.getSessionGroup(sessionId));
    }

    public List<ClockExtensionDO> listExtensions(Long orderId) {
        return extensionMapper.selectListByOrderId(orderId);
    }

    public ClockCommissionDO getCommission(Long orderId) {
        return commissionMapper.selectByOrderId(orderId);
    }

    /** 当前门店时区（IANA 名，如 Asia/Bangkok）；门店没填为空 */
    private String storeTimezone() {
        StoreDO store = ctx.store();
        return store == null ? null : StrUtil.trimToNull(store.getTimezone());
    }

    // ==================== 内部 ====================

    private ClockOrderDO validateOrder(Long orderId, Long operatorTechnicianId) {
        ClockOrderDO order = orderMapper.selectById(orderId);
        if (order == null) {
            throw exception(ORDER_NOT_EXISTS);
        }
        if (operatorTechnicianId != null && !operatorTechnicianId.equals(order.getTechnicianId())) {
            throw exception(NOT_MY_ORDER);
        }
        return order;
    }

    /** 排他约束冲突（同一技师时段重叠）翻译为业务错误；其他异常原样抛出 */
    static RuntimeException translateExclusion(DataAccessException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException sql && SQLSTATE_EXCLUSION_VIOLATION.equals(sql.getSQLState())) {
                return new ServiceException(TECHNICIAN_TIME_CONFLICT);
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return e;
    }

    static String newToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

}
