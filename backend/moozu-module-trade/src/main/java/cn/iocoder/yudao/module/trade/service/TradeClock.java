package cn.iocoder.yudao.module.trade.service;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 交易用的当前时间。
 *
 * - 生产环境恒为系统时间。
 * - 门店网关离线单据重放时，用 {@link #callAt} 把"当前时间"固定为网关记录的业务发生时间
 *   （网关按"云端锚点时间 + 单调时钟偏移"估算，不信网关系统时间），使营业日、房费与网关本地计算一致。
 * - 本地开发可通过调试接口（DebugClockController，仅在 moozu.debug.clock-enabled=true 时加载）设置偏移，
 *   用于演练"开台 2 小时后结账"等场景。
 */
@Component
public class TradeClock {

    private static final ThreadLocal<Instant> OVERRIDE = new ThreadLocal<>();

    private final AtomicLong offsetMillis = new AtomicLong();

    public Instant now() {
        Instant at = OVERRIDE.get();
        return at != null ? at : Instant.now().plusMillis(offsetMillis.get());
    }

    /** 在固定的业务时间下执行（仅用于离线单据重放；不可嵌套） */
    public <T> T callAt(Instant at, Supplier<T> fn) {
        OVERRIDE.set(at);
        try {
            return fn.get();
        } finally {
            OVERRIDE.remove();
        }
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
