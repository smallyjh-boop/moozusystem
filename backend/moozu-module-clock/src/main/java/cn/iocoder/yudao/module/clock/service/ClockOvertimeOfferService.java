package cn.iocoder.yudao.module.clock.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockAuditDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockExtensionMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.EXTENSION_NOT_EXISTS;

/**
 * 超时转加钟（E4，PRODUCT-DECISIONS 第 4 条以后项，配置 clock.overtime.offerExtension 默认关）：
 * <ol>
 *     <li>扫描：上钟中、已超过计划下钟时间 + 容差（clock.finish.overtimeGraceMinutes）仍未下钟、没有待确认加钟的钟，
 *     由系统发起一次"加 1 个钟"的待确认加钟（幂等键 overtime:钟单:已确认加钟数，同一超时区间只邀请一次；
 *     不论 clock.extension.requireCustomerConfirm 如何设置都必须顾客确认）</li>
 *     <li>发起后（事务提交后）发布 {@link ClockOvertimeOfferedEvent}（带一次性令牌），顾客侧模块据此生成加钟确认码并发订阅消息</li>
 *     <li>顾客确认：扫确认码（与普通加钟相同，令牌）或在小程序包房页凭顾客会话令牌确认（{@link #confirmByRoom}，仅限本会话的超时邀请）；
 *     确认后与普通加钟完全相同（钟数 + 1、计划下钟时间顺延，下钟时按加钟计费）</li>
 *     <li>不确认：有效期（clock.extension.confirmTtlMinutes）到了作废，下钟时超时部分仍不收费并写 OVERTIME_UNCONFIRMED 审计（原规则不变）</li>
 * </ol>
 * 定时扫描每 moozu.clock.overtime-offer-scan-ms（默认 60 秒）遍历各租户门店；多实例同时扫描由幂等键 + "同一钟只一个待确认"唯一索引兜底。
 */
@Slf4j
@Service
public class ClockOvertimeOfferService {

    @Resource
    private cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock moozuJobLock;
    @Resource
    private ClockOrderMapper orderMapper;
    @Resource
    private ClockExtensionMapper extensionMapper;
    @Resource
    private ClockOrderService clockOrderService;
    @Resource
    private TechnicianService technicianService;
    @Resource
    private ClockAuditWriter auditWriter;
    @Resource
    private ClockContext ctx;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private TenantFrameworkService tenantFrameworkService;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private ApplicationEventPublisher applicationEventPublisher;

    @Value("${moozu.clock.overtime-offer-scan-enabled:true}")
    private boolean scanEnabled;

    /** 本次扫描发起的邀请 */
    public record Offer(Long extensionId, Long orderId, Long sessionId, Long roomId, int units, long amount,
                        LocalDateTime expiresAtUtc) {
    }

    /** 顾客看到的待确认超时加钟邀请（不含令牌） */
    public record OfferView(Long extensionId, Long orderId, String itemName, String techNo, int units, int minutes,
                            long amount, String currency, LocalDateTime expiresAtUtc, LocalDateTime plannedEndAtUtc,
                            String timezone) {
    }

    // ==================== 扫描 ====================

    @Scheduled(fixedDelayString = "${moozu.clock.overtime-offer-scan-ms:60000}",
            initialDelayString = "${moozu.clock.overtime-offer-scan-ms:60000}")
    public void scheduledScan() {
        if (!scanEnabled) {
            return;
        }
        // 多实例：同一时刻只有一个实例扫描（幂等键 + 唯一索引兜底仍保留）
        moozuJobLock.tryRun("clock:overtime-offer", java.time.Duration.ofMinutes(5), java.time.Duration.ZERO, this::scanAllStores);
    }

    private void scanAllStores() {
        try {
            for (Long tenantId : tenantFrameworkService.getTenantIdList()) {
                List<StoreDO> stores = TenantUtils.execute(tenantId, () -> storeMapper.selectList());
                for (StoreDO s : stores) {
                    try {
                        TenantUtils.execute(tenantId, () -> StoreUtils.execute(s.getId(), this::scanCurrentStore));
                    } catch (RuntimeException e) {
                        log.warn("[clock] 门店 {}/{} 超时转加钟扫描失败：{}", tenantId, s.getId(), e.getMessage());
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("[clock] 超时转加钟扫描失败：{}", e.getMessage());
        }
    }

    /** 扫描当前门店（门店上下文）；配置未开启返回空 */
    public List<Offer> scanCurrentStore() {
        if (!configService.getBool(ClockConfigKeys.OVERTIME_OFFER_EXTENSION)) {
            return List.of();
        }
        int grace = configService.getInt(ClockConfigKeys.OVERTIME_GRACE_MINUTES);
        int ttl = configService.getInt(ClockConfigKeys.EXTENSION_CONFIRM_TTL_MINUTES);
        LocalDateTime now = ctx.nowUtc();
        List<Offer> offers = new ArrayList<>();
        for (ClockOrderDO o : orderMapper.selectInServiceEndedBefore(now.minusMinutes(grace))) {
            if (!ClockRules.overtimeUnconfirmed(o.getPlannedEndAtUtc(), now, grace)) {
                continue;
            }
            Offer offer = offer(o, now, ttl);
            if (offer != null) {
                offers.add(offer);
            }
        }
        return offers;
    }

    private Offer offer(ClockOrderDO o, LocalDateTime now, int ttl) {
        String key = ClockExtensionDO.OVERTIME_KEY_PREFIX + o.getId() + ":" + o.getExtensionUnits();
        if (extensionMapper.selectByIdempotencyKey(key) != null) {
            return null; // 这个超时区间已经邀请过（顾客没确认就不再打扰）
        }
        for (ClockExtensionDO pending : extensionMapper.selectPendingListByOrderId(o.getId())) {
            if (!now.isBefore(pending.getExpiresAtUtc())) {
                clockOrderService.expire(pending); // 过期的先作废，免得挡住邀请
            } else {
                return null; // 已有待确认的加钟（技师发起的或上一次邀请）
            }
        }
        String token = ClockOrderService.newToken();
        ClockExtensionDO ext = new ClockExtensionDO();
        ext.setOrderId(o.getId());
        ext.setUnits(1);
        ext.setMinutes(o.getDurationMinutes());
        ext.setAmount(o.getItemPrice());
        ext.setStatus(ClockExtensionDO.PENDING);
        ext.setTokenHash(ClockOrderService.sha256(token));
        ext.setRequestedAtUtc(now);
        ext.setExpiresAtUtc(now.plusMinutes(ttl));
        ext.setIdempotencyKey(key);
        try {
            transactionTemplate.executeWithoutResult(status -> {
                extensionMapper.insert(ext);
                auditWriter.write(o, ext.getId(), ClockAuditDO.OVERTIME_OFFERED, now, null,
                        "已超过计划下钟时间仍未下钟，系统向顾客发起加钟 1 个（" + ext.getMinutes() + " 分钟，金额 " + ext.getAmount()
                                + "），待顾客确认，" + ttl + " 分钟内有效；不确认超时部分不收费");
            });
        } catch (DuplicateKeyException e) {
            return null; // 并发扫描 / 同时有人发起了加钟
        }
        try {
            applicationEventPublisher.publishEvent(new ClockOvertimeOfferedEvent(TenantContextHolder.getRequiredTenantId(),
                    StoreContextHolder.getRequiredStoreId(), ext.getId(), o.getId(), o.getSessionId(), token));
        } catch (RuntimeException e) {
            // 推送失败不影响邀请本身：顾客仍可在小程序包房页看到并确认
            log.warn("[clock] 超时转加钟邀请 {} 推送失败：{}", ext.getId(), e.getMessage());
        }
        return new Offer(ext.getId(), o.getId(), o.getSessionId(), o.getRoomId(), ext.getUnits(), ext.getAmount(),
                ext.getExpiresAtUtc());
    }

    // ==================== 顾客（门店上下文由调用方按顾客会话令牌设置） ====================

    /** 这些会话（本会话及并入它的会话）里待确认、未过期的超时加钟邀请 */
    public List<OfferView> pendingOffers(Collection<Long> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) {
            return List.of();
        }
        LocalDateTime now = ctx.nowUtc();
        StoreDO store = ctx.store();
        List<OfferView> views = new ArrayList<>();
        for (ClockOrderDO o : orderMapper.selectActiveListBySessionIds(sessionIds)) {
            for (ClockExtensionDO x : extensionMapper.selectPendingListByOrderId(o.getId())) {
                if (!isOvertimeOffer(x) || !now.isBefore(x.getExpiresAtUtc())) {
                    continue;
                }
                TechnicianDO tech = technicianService.mapByIds(List.of(o.getTechnicianId())).get(o.getTechnicianId());
                views.add(new OfferView(x.getId(), o.getId(), o.getItemName(), tech == null ? null : tech.getTechNo(),
                        x.getUnits(), x.getMinutes(), x.getAmount(), o.getCurrency(), x.getExpiresAtUtc(),
                        o.getPlannedEndAtUtc(), store == null ? null : StrUtil.trimToNull(store.getTimezone())));
            }
        }
        return views;
    }

    /**
     * 顾客在小程序包房页确认超时加钟邀请（凭顾客会话令牌，不需要确认码）：只能确认本会话的、系统发起的超时邀请；
     * 技师 / 服务员发起的普通加钟仍须扫确认码。重复确认幂等。
     */
    public ClockOrderService.ConfirmResult confirmByRoom(Long extensionId, Collection<Long> sessionIds) {
        ClockExtensionDO ext = extensionId == null ? null : extensionMapper.selectById(extensionId);
        if (ext == null || !isOvertimeOffer(ext)) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        ClockOrderDO order = orderMapper.selectById(ext.getOrderId());
        if (order == null || sessionIds == null || !sessionIds.contains(order.getSessionId())) {
            throw exception(EXTENSION_NOT_EXISTS);
        }
        return clockOrderService.confirmInStore(ext.getId(), ClockExtensionDO.CHANNEL_ROOM, null);
    }

    public static boolean isOvertimeOffer(ClockExtensionDO ext) {
        return ext.getIdempotencyKey() != null && ext.getIdempotencyKey().startsWith(ClockExtensionDO.OVERTIME_KEY_PREFIX);
    }

}
