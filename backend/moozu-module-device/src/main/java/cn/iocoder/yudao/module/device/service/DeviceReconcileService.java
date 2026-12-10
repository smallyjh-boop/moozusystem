package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceShadowDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 设备影子对账（状态类下发的送达保证）：
 * <ol>
 *     <li>全量修正：继电器期望通电 = 包房当前被占用（兜底丢失的交易事件）</li>
 *     <li>不一致的影子：设备在线且距上次下发超过 resend-after-ms → 经通道重发（同一版本，send_count + 1）；
 *     设备离线的记为积压，上线后由长轮询 / 重连后的对账收敛</li>
 * </ol>
 * 只处理"待对账门店"集合里的门店（{@link DeviceReconcileQueue}），全部收敛才移出；另按 power-sweep-interval-ms 把所有门店加入一次。
 * 多实例：每个门店对账加门店锁 {@code device:reconcile:租户:门店}（拿不到即由其他实例处理，跳过）；
 * 全量修正加全局锁 {@code device:power-sweep}，保留一个 power-sweep 周期，所有实例合计每周期只标记一次。
 */
@Slf4j
@Service
public class DeviceReconcileService {

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceShadowService shadowService;
    @Resource
    private RoomPowerService roomPowerService;
    @Resource
    private DeviceRegistryService registryService;
    @Resource
    private DeviceReconcileQueue reconcileQueue;
    @Resource
    private DeviceStoreClock clock;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private TenantFrameworkService tenantFrameworkService;
    @Resource
    private MoozuJobLock moozuJobLock;

    private static final Duration STORE_LOCK_AT_MOST = Duration.ofMinutes(2);

    private volatile long lastSweepMs = System.currentTimeMillis();

    /** 一次对账的结果 */
    public record ReconcileResult(Long storeId, int driftRepaired, int outOfSync, int resent, int offlineBacklog) {
    }

    /** 对当前门店对账（手动触发；与定时对账共用门店锁，串行） */
    public ReconcileResult reconcileStore() {
        String lock = storeLock(cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.getRequiredTenantId(),
                StoreContextHolder.getRequiredStoreId());
        return moozuJobLock.callExclusive(lock, Duration.ofSeconds(30), STORE_LOCK_AT_MOST, this::doReconcileStore);
    }

    static String storeLock(Long tenantId, Long storeId) {
        return "device:reconcile:" + tenantId + ":" + storeId;
    }

    private ReconcileResult doReconcileStore() {
        Long storeId = StoreContextHolder.getRequiredStoreId();
        int repaired = roomPowerService.repairDrift();
        List<DeviceShadowDO> outOfSync = shadowService.listOutOfSync();
        int resent = 0;
        int offline = 0;
        StoreDO store = outOfSync.isEmpty() ? null : clock.store(storeId);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        for (DeviceShadowDO s : outOfSync) {
            DeviceDO d = deviceMapper.selectById(s.getDeviceId());
            if (d == null || d.isRevoked()) {
                continue;
            }
            DeviceDO reachable = d;
            if (d.getParentDeviceId() != null) {
                // 挂在网关下的设备：网关在线即可下发（由网关代取）
                reachable = deviceMapper.selectById(d.getParentDeviceId());
            }
            if (reachable == null || !registryService.isOnline(reachable)) {
                offline++;
                continue;
            }
            boolean blackout = clock.inUpgradeBlackout(store);
            if (!ShadowLogic.needsDelivery(DeviceShadowService.parse(s.getDesiredJson()), s.getDesiredVersion(),
                    DeviceShadowService.parse(s.getReportedJson()), s.getReportedVersion(), blackout)) {
                continue; // 只差晚高峰暂缓的升级：不重发
            }
            if (s.getLastSentAtUtc() == null
                    || s.getLastSentAtUtc().plusNanos(deviceProperties.getResendAfterMs() * 1_000_000).isBefore(now)) {
                shadowService.deliver(d, s.getDesiredVersion(), DeviceShadowService.parse(s.getDesiredJson()), store);
                resent++;
            }
        }
        if (resent > 0 || repaired > 0) {
            log.info("[device] 门店 {} 对账：修正 {}、不一致 {}、重发 {}、离线积压 {}", storeId, repaired, outOfSync.size(),
                    resent, offline);
        }
        return new ReconcileResult(storeId, repaired, outOfSync.size(), resent, offline);
    }

    /** 定时对账：只处理待对账门店；按间隔把所有门店加入一次（全量修正） */
    @Scheduled(fixedDelayString = "${moozu.device.reconcile-interval-ms:5000}",
            initialDelayString = "${moozu.device.reconcile-interval-ms:5000}")
    public void scheduledReconcile() {
        if (deviceProperties.getReconcileIntervalMs() <= 0) {
            return;
        }
        try {
            if (System.currentTimeMillis() - lastSweepMs >= deviceProperties.getPowerSweepIntervalMs()) {
                lastSweepMs = System.currentTimeMillis();
                moozuJobLock.tryRun("device:power-sweep", Duration.ofMinutes(10),
                        Duration.ofMillis(deviceProperties.getPowerSweepIntervalMs() * 9 / 10), this::markAllStores);
            }
            for (String member : reconcileQueue.members()) {
                DeviceReconcileQueue.StoreRef ref = DeviceReconcileQueue.parse(member);
                try {
                    moozuJobLock.tryRun(storeLock(ref.tenantId(), ref.storeId()), STORE_LOCK_AT_MOST, Duration.ZERO, () -> {
                        ReconcileResult r = TenantUtils.execute(ref.tenantId(),
                                () -> StoreUtils.execute(ref.storeId(), this::doReconcileStore));
                        if (r.outOfSync() == 0) {
                            reconcileQueue.remove(member);
                        }
                    });
                } catch (RuntimeException e) {
                    log.warn("[device] 门店 {} 对账失败：{}", member, e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("[device] 定时对账失败：{}", e.getMessage());
        }
    }

    private void markAllStores() {
        for (Long tenantId : tenantFrameworkService.getTenantIdList()) {
            List<StoreDO> stores = TenantUtils.execute(tenantId, () -> storeMapper.selectList());
            stores.forEach(s -> reconcileQueue.markDirty(tenantId, s.getId()));
        }
    }

}
