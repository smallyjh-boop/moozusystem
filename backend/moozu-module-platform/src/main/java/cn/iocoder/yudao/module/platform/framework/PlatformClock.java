package cn.iocoder.yudao.module.platform.framework;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 平台时钟：订阅到期、宽限、只读、代登录限时都按它判断。
 * 生产偏移恒为 0；本地调试（moozu.debug.clock-enabled=true）可由平台超管前拨，用于端到端演练"到期 → 宽限 → 只读"。
 * 与交易模块的 TradeClock 相互独立。
 */
public class PlatformClock {

    private final AtomicLong offsetMillis = new AtomicLong();

    public Instant now() {
        return Instant.now().plusMillis(offsetMillis.get());
    }

    /** UTC 的 LocalDateTime（*_utc 列） */
    public LocalDateTime nowUtc() {
        return LocalDateTime.ofInstant(now(), ZoneOffset.UTC);
    }

    public void advance(Duration duration) {
        offsetMillis.addAndGet(duration.toMillis());
    }

    /** 设为某个绝对时间（只用于调试） */
    public void set(Instant instant) {
        offsetMillis.set(instant.toEpochMilli() - System.currentTimeMillis());
    }

    public void reset() {
        offsetMillis.set(0);
    }

    public long offsetMillis() {
        return offsetMillis.get();
    }

}
