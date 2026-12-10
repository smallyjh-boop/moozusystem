package cn.iocoder.yudao.module.edge.service;

import cn.iocoder.yudao.module.edge.dal.dataobject.StoreLeaseDO;
import cn.iocoder.yudao.module.edge.dal.mysql.StoreLeaseMapper;
import cn.iocoder.yudao.module.edge.framework.EdgeProperties;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes.*;

/**
 * 门店租约（门店级，必须在门店上下文中调用）。
 *
 * <pre>
 *            acquire(gw)                         renew(gw, token)（未过期）
 *   CLOUD ───────────────▶ GATEWAY(gw, epoch) ◀──────────────┐
 *     ▲                      │   │                            │
 *     │  release(gw, token)  │   └────────────────────────────┘
 *     ├──────────────────────┘
 *     │  心跳超时（expires_at < 数据库时间）→ 下次读取时收回
 *     └──────────────────────
 * 每次易主（获取 / 释放 / 收回）epoch + 1；网关写命令必须带当前 epoch，旧 epoch 一律拒绝（防旧网关脑裂）。
 * </pre>
 */
@Service
public class StoreLeaseService {

    @Resource
    private StoreLeaseMapper leaseMapper;
    @Resource
    private EdgeProperties properties;

    @Data
    public static class LeaseView {
        private String holder;
        private String gatewayId;
        /** fencing token */
        private long token;
        private boolean gatewayActive;
        private LocalDateTime expiresAtUtc;
        private Long remainingMs;
        private LocalDateTime lastHeartbeatUtc;
        private LocalDateTime reclaimedAtUtc;
        private long ttlMs;
        /** 云端（数据库）当前时间，网关用作时间锚点 */
        private long serverTimeMs;
    }

    /** 当前租约（网关已过期则先收回到云端） */
    public LeaseView get() {
        return toView(current());
    }

    /** 网关持有租约且未过期 */
    public boolean isGatewayActive() {
        return current().isGatewayActive();
    }

    /**
     * 网关持有租约（未过期）且最近一次心跳距今超过 freshMs（用数据库时间判断）：视为网关已断网、门店离线营业中。
     * freshMs <= 0：网关持有租约即算。
     */
    public boolean isGatewayOffline(long freshMs) {
        StoreLeaseDO lease = current();
        if (!lease.isGatewayActive()) {
            return false;
        }
        if (freshMs <= 0 || lease.getLastHeartbeatUtc() == null) {
            return true;
        }
        return java.time.Duration.between(lease.getLastHeartbeatUtc(), lease.getDbNowUtc()).toMillis() > freshMs;
    }

    public LeaseView acquire(String gatewayId) {
        StoreLeaseDO lease = current();
        if (leaseMapper.acquire(lease.getId(), lease.getEpoch(), gatewayId, ttlMicros()) != 1) {
            StoreLeaseDO now = current();
            throw exception(LEASE_HELD_BY_OTHER, now.getGatewayId());
        }
        return get();
    }

    public LeaseView renew(String gatewayId, long token) {
        StoreLeaseDO lease = current();
        if (leaseMapper.renew(lease.getId(), gatewayId, token, ttlMicros()) != 1) {
            throw exception(LEASE_TOKEN_STALE);
        }
        return get();
    }

    public LeaseView release(String gatewayId, long token) {
        StoreLeaseDO lease = current();
        if (leaseMapper.release(lease.getId(), gatewayId, token) != 1) {
            throw exception(LEASE_TOKEN_STALE);
        }
        return get();
    }

    /** 网关写命令的 fencing 校验：必须是持有租约的网关、令牌等于当前 epoch、且未过期 */
    public void checkGatewayToken(String gatewayId, Long token) {
        StoreLeaseDO lease = current();
        if (token == null || !lease.isGatewayActive() || !Objects.equals(lease.getGatewayId(), gatewayId)
                || lease.getEpoch() != token.longValue()) {
            throw exception(LEASE_TOKEN_STALE);
        }
    }

    private StoreLeaseDO current() {
        StoreLeaseDO lease = leaseMapper.selectCurrent();
        if (lease == null) {
            StoreLeaseDO init = new StoreLeaseDO();
            init.setHolder(StoreLeaseDO.HOLDER_CLOUD);
            init.setEpoch(0L);
            try {
                leaseMapper.insert(init);
            } catch (DuplicateKeyException ignored) {
                // 并发初始化，读对方写入的那行
            }
            lease = leaseMapper.selectCurrent();
        }
        if (StoreLeaseDO.HOLDER_GATEWAY.equals(lease.getHolder()) && !lease.isGatewayActive()) {
            leaseMapper.reclaimIfExpired(lease.getId());
            lease = leaseMapper.selectCurrent();
        }
        return lease;
    }

    private long ttlMicros() {
        return properties.getLeaseTtlMs() * 1000;
    }

    private LeaseView toView(StoreLeaseDO lease) {
        LeaseView view = new LeaseView();
        view.setHolder(lease.getHolder());
        view.setGatewayId(lease.getGatewayId());
        view.setToken(lease.getEpoch());
        view.setGatewayActive(lease.isGatewayActive());
        view.setExpiresAtUtc(lease.getExpiresAtUtc());
        view.setRemainingMs(lease.isGatewayActive() ? lease.getRemainingMs() : null);
        view.setLastHeartbeatUtc(lease.getLastHeartbeatUtc());
        view.setReclaimedAtUtc(lease.getReclaimedAtUtc());
        view.setTtlMs(properties.getLeaseTtlMs());
        view.setServerTimeMs(lease.getDbNowUtc().toInstant(ZoneOffset.UTC).toEpochMilli());
        return view;
    }

}
