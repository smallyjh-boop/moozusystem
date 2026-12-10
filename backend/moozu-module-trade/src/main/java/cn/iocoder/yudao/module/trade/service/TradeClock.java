package cn.iocoder.yudao.module.trade.service;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 交易用的当前时间。生产环境恒为系统时间；本地开发可通过调试接口（DebugClockController，仅在
 * moozu.debug.clock-enabled=true 时加载）设置偏移，用于演练"开台 2 小时后结账"等场景。
 */
@Component
public class TradeClock {

    private final AtomicLong offsetMillis = new AtomicLong();

    public Instant now() {
        return Instant.now().plusMillis(offsetMillis.get());
    }

    public void advance(Duration duration) {
        offsetMillis.addAndGet(duration.toMillis());
    }

    public void reset() {
        offsetMillis.set(0);
    }

    public long offsetMillis() {
        return offsetMillis.get();
    }

}
