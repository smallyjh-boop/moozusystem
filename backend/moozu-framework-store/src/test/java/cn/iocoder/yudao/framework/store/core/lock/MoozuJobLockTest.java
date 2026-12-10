package cn.iocoder.yudao.framework.store.core.lock;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.spring.data.connection.RedissonConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 定时任务互斥锁并发测试：两个线程各持一个 {@link MoozuJobLock}（不同节点 ID）模拟两个后端实例。
 * redis：连本机 Redis（MOOZU_REDIS_HOST/PORT/DB，默认 127.0.0.1:6379 库 13；连不上则跳过）；
 * local：同一个进程内锁实例（无 Redis 时的退化实现）。
 */
class MoozuJobLockTest {

    private static RedissonClient redisson;
    private static StringRedisTemplate template;

    @BeforeAll
    static void connect() {
        try {
            Config cfg = new Config();
            cfg.useSingleServer()
                    .setAddress("redis://" + System.getenv().getOrDefault("MOOZU_REDIS_HOST", "127.0.0.1") + ":"
                            + System.getenv().getOrDefault("MOOZU_REDIS_PORT", "6379"))
                    .setDatabase(Integer.parseInt(System.getenv().getOrDefault("MOOZU_REDIS_DB", "13")))
                    .setConnectionMinimumIdleSize(2).setConnectionPoolSize(8)
                    .setRetryAttempts(0).setConnectTimeout(2_000);
            redisson = Redisson.create(cfg);
            template = new StringRedisTemplate(new RedissonConnectionFactory(redisson));
            template.afterPropertiesSet();
            template.opsForValue().get("moozu:job-lock:ping");
        } catch (RuntimeException e) {
            template = null;
            if (redisson != null) {
                redisson.shutdown();
                redisson = null;
            }
        }
    }

    @AfterAll
    static void close() {
        if (redisson != null) {
            redisson.shutdown();
        }
    }

    /** 两个"实例" */
    private MoozuJobLock[] instances(String mode) {
        if ("redis".equals(mode)) {
            Assumptions.assumeTrue(template != null, "本机没有 Redis，跳过");
            return new MoozuJobLock[]{new MoozuJobLock(template, "node-a"), new MoozuJobLock(template, "node-b")};
        }
        MoozuJobLock shared = new MoozuJobLock(null, "local");
        return new MoozuJobLock[]{shared, shared};
    }

    private static String name() {
        return "test:" + UUID.randomUUID();
    }

    @ParameterizedTest
    @ValueSource(strings = {"redis", "local"})
    void sameTickOnlyOneInstanceRuns(String mode) throws Exception {
        MoozuJobLock[] nodes = instances(mode);
        String job = name();
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger skipped = new AtomicInteger();
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<?>> fs = new ArrayList<>();
        for (MoozuJobLock node : nodes) {
            fs.add(pool.submit(() -> {
                barrier.await();
                boolean did = node.tryRun(job, Duration.ofSeconds(10), Duration.ZERO, () -> {
                    ran.incrementAndGet();
                    sleep(300);
                });
                if (!did) {
                    skipped.incrementAndGet();
                }
                return null;
            }));
        }
        for (Future<?> f : fs) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(1, ran.get(), "同一时刻两个实例只有一个执行");
        assertEquals(1, skipped.get());
        assertFalse(nodes[0].isLocked(job), "lockAtLeast=0：执行完立即释放");
    }

    @ParameterizedTest
    @ValueSource(strings = {"redis", "local"})
    void periodicJobOnTwoInstancesRunsOncePerPeriod(String mode) throws Exception {
        // 模拟两个实例各自每 30ms 触发一次同一定时任务，持续 1.2 秒；周期（lockAtLeast）300ms
        MoozuJobLock[] nodes = instances(mode);
        String job = name();
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        long end = System.currentTimeMillis() + 1_200;
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<?>> fs = new ArrayList<>();
        for (MoozuJobLock node : nodes) {
            fs.add(pool.submit(() -> {
                while (System.currentTimeMillis() < end) {
                    node.tryRun(job, Duration.ofSeconds(10), Duration.ofMillis(300), () -> {
                        maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
                        ran.incrementAndGet();
                        sleep(20);
                        concurrent.decrementAndGet();
                    });
                    sleep(30);
                }
                return null;
            }));
        }
        for (Future<?> f : fs) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(1, maxConcurrent.get(), "从不并发");
        // 1.2 秒 / 300ms 周期 → 最多 5 次（无锁时约 2 × 24 = 48 次）
        assertTrue(ran.get() >= 3 && ran.get() <= 5, "每个周期只执行一次，实际 " + ran.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"redis", "local"})
    void leaseRenewedWhileTaskRuns(String mode) throws Exception {
        MoozuJobLock[] nodes = instances(mode);
        String job = name();
        CountDownLatch started = new CountDownLatch(1);
        Thread a = new Thread(() -> nodes[0].tryRun(job, Duration.ofMillis(300), Duration.ZERO, () -> {
            started.countDown();
            sleep(1_000); // 远超租期 300ms，靠续期保持
        }));
        a.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        sleep(700);
        assertFalse(nodes[1].tryRun(job, Duration.ofMillis(300), Duration.ZERO, () -> fail("租期已续，另一实例不应拿到锁")));
        a.join();
        assertTrue(nodes[1].tryRun(job, Duration.ofMillis(300), Duration.ZERO, () -> { }), "执行完释放后可拿到");
    }

    @ParameterizedTest
    @ValueSource(strings = {"redis", "local"})
    void exclusiveCallsSerializeAndTimeout(String mode) throws Exception {
        MoozuJobLock[] nodes = instances(mode);
        String job = name();
        AtomicInteger concurrent = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        AtomicInteger ran = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            MoozuJobLock node = nodes[i % 2];
            fs.add(pool.submit(() -> node.callExclusive(job, Duration.ofSeconds(10), Duration.ofSeconds(10), () -> {
                maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
                sleep(100);
                concurrent.decrementAndGet();
                return ran.incrementAndGet();
            })));
        }
        for (Future<?> f : fs) {
            f.get(15, TimeUnit.SECONDS);
        }
        assertEquals(4, ran.get(), "等锁的调用全部执行");
        assertEquals(1, maxConcurrent.get(), "串行执行");
        // 被定时任务占住时，手动调用等待超时 → 423
        CountDownLatch holding = new CountDownLatch(1);
        Future<?> holder = pool.submit(() -> nodes[0].tryRun(job, Duration.ofSeconds(10), Duration.ZERO, () -> {
            holding.countDown();
            sleep(800);
        }));
        assertTrue(holding.await(5, TimeUnit.SECONDS));
        ServiceException ex = assertThrows(ServiceException.class,
                () -> nodes[1].callExclusive(job, Duration.ofMillis(200), Duration.ofSeconds(10), () -> 1));
        assertEquals(423, ex.getCode());
        holder.get(5, TimeUnit.SECONDS);
        pool.shutdown();
    }

    @ParameterizedTest
    @ValueSource(strings = {"redis", "local"})
    void expiredLockTakenByOtherIsNotReleasedByFormerHolder(String mode) throws Exception {
        MoozuJobLock[] nodes = instances(mode);
        Assumptions.assumeTrue(nodes[0] != nodes[1] || "local".equals(mode));
        String job = name();
        // A 的锁因进程"卡死"（这里直接模拟：租期极短且不续期 → 用 lockAtLeast 保留 100ms 后自然过期）
        nodes[0].tryRun(job, Duration.ofSeconds(5), Duration.ofMillis(100), () -> { });
        sleep(200);
        CountDownLatch bHolding = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread b = new Thread(() -> nodes[1].tryRun(job, Duration.ofSeconds(5), Duration.ZERO, () -> {
            bHolding.countDown();
            awaitQuietly(done);
        }));
        b.start();
        assertTrue(bHolding.await(5, TimeUnit.SECONDS), "过期后另一实例可拿到");
        // A 再次执行同名任务：拿不到（B 持有），也不会删掉 B 的锁
        assertFalse(nodes[0].tryRun(job, Duration.ofSeconds(5), Duration.ZERO, () -> fail("不应执行")));
        assertTrue(nodes[0].isLocked(job));
        done.countDown();
        b.join();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

}
