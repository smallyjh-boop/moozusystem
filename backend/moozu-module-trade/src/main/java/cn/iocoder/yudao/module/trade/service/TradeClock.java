package cn.iocoder.yudao.module.trade.service;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.function.Supplier;

/**
 * 当前时间（可在测试中替换）。
 *
 * 门店网关离线单据重放时，用 {@link #callAt} 把"当前时间"固定为网关记录的业务发生时间
 * （网关按"云端锚点时间 + 单调时钟偏移"估算，不信网关系统时间），使营业日、房费与网关本地计算一致。
 */
@Component
public class TradeClock {

    private static final ThreadLocal<Instant> OVERRIDE = new ThreadLocal<>();

    public Instant now() {
        Instant at = OVERRIDE.get();
        return at != null ? at : Instant.now();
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

}
