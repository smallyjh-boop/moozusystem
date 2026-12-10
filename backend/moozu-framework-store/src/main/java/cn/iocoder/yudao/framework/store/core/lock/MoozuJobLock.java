package cn.iocoder.yudao.framework.store.core.lock;

import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 定时任务 / 后台循环的多实例互斥锁（Redis SET NX PX + 续期 + 持有者校验释放；语义同 ShedLock）。
 *
 * <ul>
 *     <li>{@link #tryCall}：拿不到锁就跳过（定时任务用）。{@code lockAtLeast} &gt; 0 时，任务提前结束也把锁保留到
 *     "开始 + lockAtLeast"，这样多个实例的同一周期定时任务只会有一个真正执行（不只是不并发）</li>
 *     <li>{@link #callExclusive}：等锁（最多 wait），超时抛 423（手动触发 / 接口用，和定时任务串行）</li>
 *     <li>{@code lockAtMost}：锁的租期；任务运行期间后台每 1/3 租期续期一次，进程崩溃后最多 lockAtMost 自动释放</li>
 *     <li>释放只删自己的 token（Lua 比对），过期后被别人拿走的锁不会被误删</li>
 * </ul>
 * 没有 Redis（单元测试、单机）时退化为进程内锁，语义相同。键：{@code moozu:job-lock:<name>}。
 * 锁粒度由调用方决定：按任务（全局扫描）或按租户 / 门店（"marketing:daily:{租户}"）。
 */
@Slf4j
public class MoozuJobLock {

    public static final String KEY_PREFIX = "moozu:job-lock:";

    private static final DefaultRedisScript<Long> RENEW = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final String nodeId;
    private final AtomicLong seq = new AtomicLong();
    /** 无 Redis 时的进程内锁：名字 → (token, 过期时间毫秒) */
    private final Map<String, Held> local = new ConcurrentHashMap<>();
    private final ScheduledExecutorService renewer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "moozu-job-lock-renew");
        t.setDaemon(true);
        return t;
    });

    private record Held(String token, long expireAtMs) {
    }

    /** @param redis 为 null 时用进程内锁 */
    public MoozuJobLock(StringRedisTemplate redis) {
        this(redis, defaultNodeId());
    }

    public MoozuJobLock(StringRedisTemplate redis, String nodeId) {
        this.redis = redis;
        this.nodeId = nodeId;
    }

    public String nodeId() {
        return nodeId;
    }

    /** 拿到锁才执行；返回是否执行了 */
    public boolean tryRun(String name, Duration lockAtMost, Duration lockAtLeast, Runnable task) {
        return tryCall(name, lockAtMost, lockAtLeast, () -> {
            task.run();
            return Boolean.TRUE;
        }).isPresent();
    }

    /** 拿到锁才执行（不等待）；没拿到返回 empty。task 返回 null 也视为执行过（返回 empty 前请用 tryRun） */
    public <T> Optional<T> tryCall(String name, Duration lockAtMost, Duration lockAtLeast, Supplier<T> task) {
        String token = acquire(name, lockAtMost);
        if (token == null) {
            log.debug("[job-lock] {} 被其他实例持有，跳过", name);
            return Optional.empty();
        }
        return Optional.ofNullable(runHolding(name, token, lockAtMost, lockAtLeast, task));
    }

    /** 等锁执行（最多等 wait），超时抛 423 "请求失败，请稍后重试" */
    public <T> T callExclusive(String name, Duration wait, Duration lockAtMost, Supplier<T> task) {
        long deadline = System.currentTimeMillis() + wait.toMillis();
        long sleep = 20;
        while (true) {
            String token = acquire(name, lockAtMost);
            if (token != null) {
                return runHolding(name, token, lockAtMost, Duration.ZERO, task);
            }
            if (System.currentTimeMillis() >= deadline) {
                throw ServiceExceptionUtil.exception(GlobalErrorCodeConstants.LOCKED);
            }
            try {
                Thread.sleep(Math.min(sleep, Math.max(1, deadline - System.currentTimeMillis())));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw ServiceExceptionUtil.exception(GlobalErrorCodeConstants.LOCKED);
            }
            sleep = Math.min(sleep * 2, 200);
        }
    }

    /** 当前是否有人持有（测试 / 排障用） */
    public boolean isLocked(String name) {
        if (redis != null) {
            return Boolean.TRUE.equals(redis.hasKey(KEY_PREFIX + name));
        }
        Held h = local.get(name);
        return h != null && h.expireAtMs() > System.currentTimeMillis();
    }

    private <T> T runHolding(String name, String token, Duration lockAtMost, Duration lockAtLeast, Supplier<T> task) {
        long start = System.currentTimeMillis();
        long period = Math.max(10, lockAtMost.toMillis() / 3);
        ScheduledFuture<?> renewal = renewer.scheduleAtFixedRate(() -> extend(name, token, lockAtMost.toMillis()),
                period, period, TimeUnit.MILLISECONDS);
        try {
            return task.get();
        } finally {
            renewal.cancel(false);
            long keep = lockAtLeast.toMillis() - (System.currentTimeMillis() - start);
            if (keep > 0) {
                extend(name, token, keep); // 保留到"开始 + lockAtLeast"，同周期的其他实例跳过
            } else {
                release(name, token);
            }
        }
    }

    private String acquire(String name, Duration lockAtMost) {
        String token = nodeId + ":" + seq.incrementAndGet();
        if (redis != null) {
            Boolean ok = redis.opsForValue().setIfAbsent(KEY_PREFIX + name, token, lockAtMost);
            return Boolean.TRUE.equals(ok) ? token : null;
        }
        long now = System.currentTimeMillis();
        Held mine = new Held(token, now + lockAtMost.toMillis());
        Held after = local.compute(name, (k, h) -> h == null || h.expireAtMs() <= now ? mine : h);
        return after == mine ? token : null;
    }

    private void extend(String name, String token, long ms) {
        try {
            if (redis != null) {
                redis.execute(RENEW, List.of(KEY_PREFIX + name), token, String.valueOf(ms));
                return;
            }
            local.computeIfPresent(name, (k, h) -> h.token().equals(token) ? new Held(token, System.currentTimeMillis() + ms) : h);
        } catch (RuntimeException e) {
            log.warn("[job-lock] {} 续期失败：{}", name, e.getMessage());
        }
    }

    private void release(String name, String token) {
        try {
            if (redis != null) {
                redis.execute(RELEASE, List.of(KEY_PREFIX + name), token);
                return;
            }
            local.computeIfPresent(name, (k, h) -> h.token().equals(token) ? null : h);
        } catch (RuntimeException e) {
            log.warn("[job-lock] {} 释放失败（租期到后自动释放）：{}", name, e.getMessage());
        }
    }

    public void shutdown() {
        renewer.shutdownNow();
    }

    static String defaultNodeId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "unknown";
        }
        return host + ":" + ManagementFactory.getRuntimeMXBean().getPid() + ":" + UUID.randomUUID().toString().substring(0, 8);
    }

}
