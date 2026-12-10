package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.framework.DeviceConfigKeys;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.*;

/**
 * 设备模块的时间：业务时间（通电区间、升级派发、晚高峰判断）用交易时钟（与开台时间同源，调试时钟可前拨）；
 * 在线判断、签名时间窗用系统时间（不受调试时钟影响）。
 */
@Component
public class DeviceStoreClock {

    @Resource
    private TradeClock tradeClock;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private MoozuConfigService deviceMoozuConfigService;

    public Instant now() {
        return tradeClock.now();
    }

    public LocalDateTime nowUtc() {
        return BusinessDayUtils.utc(tradeClock.now());
    }

    public StoreDO store(Long storeId) {
        return storeMapper.selectById(storeId);
    }

    public ZoneId zone(StoreDO store) {
        return store == null || StrUtil.isBlank(store.getTimezone()) ? ZoneOffset.UTC : ZoneId.of(store.getTimezone());
    }

    /** 门店当地时间 */
    public LocalTime localTime(StoreDO store) {
        return LocalTime.ofInstant(tradeClock.now(), zone(store));
    }

    /** 门店当地时间是否在晚高峰禁止升级时段 */
    public boolean inUpgradeBlackout(StoreDO store) {
        if (store == null || store.getId() == null || TenantContextHolder.getTenantId() == null) {
            // 没有门店 / 租户上下文（不应出现）：退回平台设置 moozu.device.upgrade-blackout-*
            return ShadowLogic.inWindow(localTime(store), deviceProperties.getUpgradeBlackoutStart(),
                    deviceProperties.getUpgradeBlackoutEnd());
        }
        int[] hours = StoreUtils.execute(store.getId(), () -> new int[]{
                deviceMoozuConfigService.getInt(DeviceConfigKeys.UPGRADE_BLACKOUT_START_HOUR),
                deviceMoozuConfigService.getInt(DeviceConfigKeys.UPGRADE_BLACKOUT_END_HOUR)});
        return inBlackout(localTime(store), hours[0], hours[1]);
    }

    /** 门店当地时间是否在 [开始整点, 结束整点) 内（可跨零点；开始 = 结束表示不设禁止时段） */
    static boolean inBlackout(LocalTime local, int startHour, int endHour) {
        return ShadowLogic.inWindow(local, LocalTime.of(startHour, 0), LocalTime.of(endHour, 0));
    }

    /** 本店手动通电的默认保持分钟数（配置 device.power.manualHoldMinutes），须在门店上下文中调用 */
    public int manualHoldMinutes() {
        return deviceMoozuConfigService.getInt(DeviceConfigKeys.MANUAL_HOLD_MINUTES);
    }

    /** 手动保持分钟数：请求里填了用请求的（1 分钟到 24 小时），否则用门店配置 */
    public static int holdMinutes(Integer requested, int configured) {
        return requested == null ? configured : Math.max(1, Math.min(requested, 24 * 60));
    }

    public LocalDate businessDate(StoreDO store, Instant at) {
        return BusinessDayUtils.businessDate(store, at);
    }

}
