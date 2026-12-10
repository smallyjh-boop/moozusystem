package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;

import java.time.Instant;
import java.time.LocalDateTime;

/** 设备上报时间的取用规则 */
public final class BusinessTime {

    /** 设备时间最多可以比云端快这么多（毫秒）；网关用"云端锚点 + 单调时钟"估算，误差很小 */
    static final long MAX_AHEAD_MS = 5_000;

    private BusinessTime() {
    }

    /**
     * 设备上报的变化时间：在 [云端 - backdateMax, 云端 + 5 秒] 内用设备时间（网关离线期间的变化补报时保留真实发生时间），
     * 否则（为空、太早、太晚）用云端时间。
     */
    public static LocalDateTime clampReportTime(Instant deviceTime, Instant cloudNow, long backdateMaxMs) {
        if (deviceTime == null || deviceTime.isAfter(cloudNow.plusMillis(MAX_AHEAD_MS))
                || deviceTime.isBefore(cloudNow.minusMillis(backdateMaxMs))) {
            return BusinessDayUtils.utc(cloudNow);
        }
        return BusinessDayUtils.utc(deviceTime);
    }

}
