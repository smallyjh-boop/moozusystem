package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.device.channel.DeviceChannel;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceShadowDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceShadowMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * 设备影子：期望状态（带版本）/ 上报状态、收敛判断、下发。门店级，必须在门店上下文中调用。
 *
 * 期望与上报的读-改-写都在影子行锁内（SELECT ... FOR UPDATE）；事务用 REQUIRES_NEW：
 * 交易事件监听器在交易事务提交后（AFTER_COMMIT）调用这里，此时外层事务资源仍绑定在线程上，必须开新事务。
 */
@Slf4j
@Service
public class DeviceShadowService {

    @Resource
    private DeviceShadowMapper shadowMapper;
    @Resource
    private DevicePowerService powerService;
    @Resource
    private DeviceChannel deviceChannel;
    @Resource
    private DeviceStoreClock clock;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private DeviceReconcileQueue reconcileQueue;

    private final TransactionTemplate tx;

    public DeviceShadowService(PlatformTransactionManager transactionManager) {
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 设置期望状态的结果 */
    public record DesiredResult(long version, boolean changed, Map<String, Object> desired) {
    }

    /** 上报处理结果 */
    public record ReportResult(boolean accepted, boolean inSync, long desiredVersion, long reportedVersion,
                               Map<String, Object> reported) {
    }

    /** 一条待下发的期望状态 */
    public record Delivery(DeviceDO device, long version, Map<String, Object> desired) {
    }

    public void createShadow(Long deviceId) {
        DeviceShadowDO s = new DeviceShadowDO();
        s.setDeviceId(deviceId);
        s.setDesiredJson("{}");
        s.setDesiredVersion(0L);
        s.setReportedJson("{}");
        s.setReportedVersion(0L);
        s.setInSync(true);
        s.setLastSentVersion(0L);
        s.setSendCount(0);
        shadowMapper.insert(s);
    }

    public DeviceShadowDO get(Long deviceId) {
        return shadowMapper.selectByDeviceId(deviceId);
    }

    /**
     * 合并期望状态（patch 中 null 表示删除该键）。内容不变时不升版本、不下发（重复事件幂等）。
     * 变化时版本 +1，事务提交后经下发通道推送。
     */
    public DesiredResult setDesired(DeviceDO device, Map<String, Object> patch) {
        LocalDateTime now = clock.nowUtc();
        DesiredResult result = tx.execute(status -> {
            DeviceShadowDO s = shadowMapper.selectByDeviceIdForUpdate(device.getId());
            if (s == null) {
                throw new IllegalStateException("设备没有影子：" + device.getId());
            }
            Map<String, Object> old = parse(s.getDesiredJson());
            Map<String, Object> merged = ShadowLogic.merge(old, patch);
            if (merged.equals(old)) {
                return new DesiredResult(s.getDesiredVersion(), false, old);
            }
            long version = s.getDesiredVersion() + 1;
            s.setDesiredJson(JsonUtils.toJsonString(merged));
            s.setDesiredVersion(version);
            s.setDesiredUpdatedAtUtc(now);
            s.setInSync(ShadowLogic.inSync(merged, version, parse(s.getReportedJson()), s.getReportedVersion()));
            shadowMapper.updateById(s);
            return new DesiredResult(version, true, merged);
        });
        if (result.changed()) {
            deliver(device, result.version(), result.desired(), null);
            reconcileQueue.markDirty(device.getTenantId(), device.getStoreId());
        }
        return result;
    }

    /**
     * 处理设备上报（设备本身或其上级网关代报）。
     *
     * @param appliedVersion 设备已应用到的期望版本（可空）
     * @param changedAt      状态变化时间（设备时间，可空；超出合理范围用云端时间）
     */
    public ReportResult applyReport(DeviceDO device, Map<String, Object> reported, Long appliedVersion,
                                    Instant changedAt) {
        LocalDateTime at = BusinessTime.clampReportTime(changedAt, clock.now(), deviceProperties.getReportBackdateMaxMs());
        return tx.execute(status -> {
            DeviceShadowDO s = shadowMapper.selectByDeviceIdForUpdate(device.getId());
            if (s == null) {
                throw new IllegalStateException("设备没有影子：" + device.getId());
            }
            Map<String, Object> desired = parse(s.getDesiredJson());
            // 乱序的旧上报丢弃（以设备的变化时间排序）
            if (s.getReportedAtUtc() != null && at.isBefore(s.getReportedAtUtc())) {
                return new ReportResult(false, Boolean.TRUE.equals(s.getInSync()), s.getDesiredVersion(),
                        s.getReportedVersion(), parse(s.getReportedJson()));
            }
            Map<String, Object> merged = ShadowLogic.merge(parse(s.getReportedJson()), reported);
            long reportedVersion = Math.max(s.getReportedVersion(),
                    appliedVersion == null ? s.getReportedVersion() : Math.min(appliedVersion, s.getDesiredVersion()));
            s.setReportedJson(JsonUtils.toJsonString(merged));
            s.setReportedVersion(reportedVersion);
            s.setReportedAtUtc(at);
            boolean inSync = ShadowLogic.inSync(desired, s.getDesiredVersion(), merged, reportedVersion);
            s.setInSync(inSync);
            shadowMapper.updateById(s);
            // 继电器：通电 / 断电写通电区间（同一事务，与影子同一把锁）
            if (DeviceType.RELAY.name().equals(device.getDeviceType()) && reported != null
                    && reported.get(ShadowLogic.KEY_POWER) instanceof Boolean on) {
                try {
                    powerService.onPowerReported(device, on, at, Boolean.TRUE.equals(desired.get(ShadowLogic.KEY_POWER)));
                } catch (DuplicateKeyException e) {
                    log.info("[device] 继电器 {} 并发上报通电，区间已存在", device.getDeviceCode());
                }
            }
            return new ReportResult(true, inSync, s.getDesiredVersion(), reportedVersion, merged);
        });
    }

    /**
     * 轮询取待下发的期望状态：版本比设备已知的新，或不一致且距上次下发超过重发间隔（对账重发）。
     *
     * @param known 设备编号 → 设备已知（已应用）的期望版本；没给的按 0
     */
    public List<Delivery> pendingForPoll(List<DeviceDO> devices, Map<String, Long> known, StoreDO store) {
        if (devices.isEmpty()) {
            return List.of();
        }
        Map<Long, DeviceShadowDO> shadows = new HashMap<>();
        shadowMapper.selectListByDeviceIds(devices.stream().map(DeviceDO::getId).toList())
                .forEach(s -> shadows.put(s.getDeviceId(), s));
        boolean blackout = clock.inUpgradeBlackout(store);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        List<Delivery> out = new ArrayList<>();
        for (DeviceDO d : devices) {
            DeviceShadowDO s = shadows.get(d.getId());
            if (s == null || s.getDesiredVersion() == 0) {
                continue;
            }
            long knownVersion = known == null ? 0 : known.getOrDefault(d.getDeviceCode(), 0L);
            boolean newer = s.getDesiredVersion() > knownVersion;
            boolean resend = !Boolean.TRUE.equals(s.getInSync())
                    && ShadowLogic.needsDelivery(parse(s.getDesiredJson()), s.getDesiredVersion(),
                    parse(s.getReportedJson()), s.getReportedVersion(), blackout)
                    && (s.getLastSentAtUtc() == null
                    || s.getLastSentAtUtc().plusNanos(deviceProperties.getResendAfterMs() * 1_000_000).isBefore(now));
            if (newer || resend) {
                shadowMapper.markSent(s.getId(), s.getDesiredVersion(), now);
                out.add(new Delivery(d, s.getDesiredVersion(), ShadowLogic.deliverable(parse(s.getDesiredJson()), blackout)));
            }
        }
        return out;
    }

    /** 经下发通道推送（对账重发也走这里）；store 为空时按设备门店查 */
    public void deliver(DeviceDO device, long version, Map<String, Object> desired, StoreDO store) {
        try {
            StoreDO st = store != null ? store : clock.store(device.getStoreId());
            deviceChannel.publishDesired(target(device), version, ShadowLogic.deliverable(desired, clock.inUpgradeBlackout(st)));
            DeviceShadowDO s = shadowMapper.selectByDeviceId(device.getId());
            if (s != null) {
                shadowMapper.markSent(s.getId(), version, LocalDateTime.now(ZoneOffset.UTC));
            }
        } catch (RuntimeException e) {
            log.warn("[device] 下发期望状态失败 {}：{}（由对账重发）", device.getDeviceCode(), e.getMessage());
        }
    }

    public List<DeviceShadowDO> listByDevices(Collection<Long> deviceIds) {
        return shadowMapper.selectListByDeviceIds(deviceIds);
    }

    public List<DeviceShadowDO> listOutOfSync() {
        return shadowMapper.selectListOutOfSync();
    }

    public static DeviceChannel.DeviceTarget target(DeviceDO d) {
        return new DeviceChannel.DeviceTarget(d.getTenantId(), d.getStoreId(), d.getId(), d.getDeviceCode(),
                d.getParentDeviceId());
    }

    public static Map<String, Object> parse(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> m = JsonUtils.parseMap(json);
        return m == null ? new LinkedHashMap<>() : new LinkedHashMap<>(m);
    }

}
