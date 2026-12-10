package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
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
        return ShadowLogic.inWindow(localTime(store), deviceProperties.getUpgradeBlackoutStart(),
                deviceProperties.getUpgradeBlackoutEnd());
    }

    public LocalDate businessDate(StoreDO store, Instant at) {
        return BusinessDayUtils.businessDate(store, at);
    }

}
