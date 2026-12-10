package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceShadowDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.*;

/**
 * 继电器通电控制（防飞单核心）：开台 → 期望"通电"，结清关台 / 误开台取消 → "断电"，转房 → 旧房断电、新房通电。
 *
 * 接入方式：监听交易模块的 {@link RoomSessionEvent}（Spring 应用事件，交易事务提交后触发）。
 * 选择理由：交易模块与设备模块在同一进程（模块化单体），只需要"提交后通知"，不需要跨进程投递；
 * 事件不落库会在"提交后、处理前崩溃"时丢失，由对账任务的"包房占用 vs 期望通电"全量修正兜底（{@link #repairDrift}）。
 * 以后拆服务或需要不丢的订阅方，改为交易模块写发件箱表。
 */
@Slf4j
@Service
public class RoomPowerService {

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceShadowService shadowService;
    @Resource
    private DevicePowerService powerService;
    @Resource
    private DeviceReconcileQueue reconcileQueue;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRoomSession(RoomSessionEvent e) {
        try {
            TenantUtils.execute(e.tenantId(), () -> StoreUtils.execute(e.storeId(), () -> {
                e.releasedRoomIds().forEach(room -> setRoomPower(room, false));
                e.occupiedRoomIds().forEach(room -> setRoomPower(room, true));
            }));
        } catch (RuntimeException ex) {
            log.warn("[device] 处理开台事件 {} 失败（由对账兜底）：{}", e, ex.getMessage());
        } finally {
            reconcileQueue.markDirty(e.tenantId(), e.storeId());
        }
    }

    /** 设置包房所有继电器的期望通电状态（清除手动保持标记） */
    public int setRoomPower(Long roomId, boolean on) {
        int changed = 0;
        for (DeviceDO relay : deviceMapper.selectActiveByRoom(roomId, DeviceType.RELAY.name())) {
            Map<String, Object> patch = new HashMap<>();
            patch.put(ShadowLogic.KEY_POWER, on);
            patch.put(ShadowLogic.KEY_MANUAL_UNTIL, null);
            if (shadowService.setDesired(relay, patch).changed()) {
                changed++;
            }
        }
        return changed;
    }

    /**
     * 全量修正：本店每个绑定包房的继电器，期望通电 = 包房当前被占用。手动保持期内（_manualUntilMs）的不改。
     *
     * @return 修正的继电器数
     */
    public int repairDrift() {
        Set<Long> occupied = powerService.occupiedRooms();
        List<DeviceDO> relays = deviceMapper.selectActiveByType(DeviceType.RELAY.name()).stream()
                .filter(d -> d.getRoomId() != null).toList();
        if (relays.isEmpty()) {
            return 0;
        }
        Map<Long, DeviceShadowDO> shadows = new HashMap<>();
        shadowService.listByDevices(relays.stream().map(DeviceDO::getId).toList())
                .forEach(s -> shadows.put(s.getDeviceId(), s));
        long nowMs = System.currentTimeMillis();
        int repaired = 0;
        for (DeviceDO relay : relays) {
            Map<String, Object> desired = DeviceShadowService.parse(
                    shadows.containsKey(relay.getId()) ? shadows.get(relay.getId()).getDesiredJson() : null);
            if (desired.get(ShadowLogic.KEY_MANUAL_UNTIL) instanceof Number until && until.longValue() > nowMs) {
                continue;
            }
            boolean want = occupied.contains(relay.getRoomId());
            if (!Objects.equals(desired.get(ShadowLogic.KEY_POWER), want)) {
                log.warn("[device] 继电器 {}（包房 {}）期望通电 {} 与包房占用 {} 不一致，修正", relay.getDeviceCode(),
                        relay.getRoomId(), desired.get(ShadowLogic.KEY_POWER), want);
                Map<String, Object> patch = new HashMap<>();
                patch.put(ShadowLogic.KEY_POWER, want);
                patch.put(ShadowLogic.KEY_MANUAL_UNTIL, null);
                shadowService.setDesired(relay, patch);
                repaired++;
            }
        }
        return repaired;
    }

}
