package cn.iocoder.yudao.framework.store.core.context;

import cn.iocoder.yudao.framework.mq.redis.core.message.AbstractRedisMessage;
import cn.iocoder.yudao.framework.store.core.db.StoreDatabaseInterceptor;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.db.TenantDatabaseInterceptor;
import cn.iocoder.yudao.framework.tenant.core.job.TenantJob;
import cn.iocoder.yudao.framework.tenant.core.job.TenantJobAspect;
import cn.iocoder.yudao.framework.tenant.core.mq.redis.TenantRedisMessageInterceptor;
import cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.security.core.context.TransmittableThreadLocalSecurityContextHolderStrategy;
import com.alibaba.ttl.threadpool.TtlExecutors;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import net.sf.jsqlparser.expression.LongValue;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static cn.iocoder.yudao.framework.web.core.util.WebFrameworkUtils.HEADER_TENANT_ID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 拦截器"缺上下文即报错"在各种执行路径上都成立：主线程、新线程、线程池、ForkJoin、CompletableFuture、
 * 定时任务（@TenantJob 以外的 Job）、MQ 消费（消息不带租户头）。
 *
 * 拦截器取值点：TenantDatabaseInterceptor#getTenantId → TenantContextHolder.getRequiredTenantId()（NPE）；
 * StoreDatabaseInterceptor#getTenantId → StoreContextHolder.getRequiredStoreId()（IllegalStateException）。
 * MyBatis Plus 的 TenantLineInnerInterceptor 只要表不被忽略就会调用 getTenantId，所以这里的异常就是 SQL 执行时的异常。
 */
class IsolationContextFailClosedTest {

    private final TenantDatabaseInterceptor tenantInterceptor = new TenantDatabaseInterceptor(new TenantProperties());
    private final StoreDatabaseInterceptor storeInterceptor = new StoreDatabaseInterceptor();

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    /** 在当前线程执行：租户、门店拦截器取值时都必须报错 */
    private void assertBothFail() {
        assertThrows(NullPointerException.class, tenantInterceptor::getTenantId, "缺租户上下文必须报错");
        assertThrows(IllegalStateException.class, storeInterceptor::getTenantId, "缺门店上下文必须报错");
    }

    private Throwable runIn(ExecutorService executor, Runnable task) throws Exception {
        try {
            executor.submit(task).get(10, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        }
    }

    // ========== 各种线程 ==========

    @Test
    void mainThreadWithoutContextFails() {
        assertBothFail();
    }

    @Test
    void newThreadWithoutContextFails() throws Exception {
        CompletableFuture<Throwable> result = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try {
                assertBothFail();
                result.complete(null);
            } catch (Throwable e) {
                result.complete(e);
            }
        });
        t.start();
        assertNull(result.get(10, TimeUnit.SECONDS));
    }

    @Test
    void threadPoolWithoutContextFails() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            assertNull(runIn(pool, this::assertBothFail));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void forkJoinAndCompletableFutureWithoutContextFail() throws Exception {
        assertNull(ForkJoinPool.commonPool().submit(() -> {
            assertBothFail();
            return null;
        }).get(10, TimeUnit.SECONDS));
        assertDoesNotThrow(() -> CompletableFuture.runAsync(this::assertBothFail).get(10, TimeUnit.SECONDS));
    }

    @Test
    void ttlExecutorTransmitsContextAndDoesNotLeakIt() throws Exception {
        ExecutorService pool = TtlExecutors.getTtlExecutorService(Executors.newFixedThreadPool(1));
        try {
            // 在 A 租户 1 号门店提交：任务里能看到上下文（@Async 走的就是这条路）
            TenantContextHolder.setTenantId(1L);
            StoreContextHolder.setStoreId(11L);
            Long[] seen = pool.submit(() -> new Long[]{
                    ((LongValue) tenantInterceptor.getTenantId()).getValue(),
                    ((LongValue) storeInterceptor.getTenantId()).getValue()}).get(10, TimeUnit.SECONDS);
            assertArrayEquals(new Long[]{1L, 11L}, seen);
            // 之后从没有上下文的线程提交：同一个工作线程上不能残留上次的上下文
            TenantContextHolder.clear();
            StoreContextHolder.clear();
            assertNull(runIn(pool, this::assertBothFail));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void storeContextIsNotInheritedByThreadsCreatedInsideAStore() throws Exception {
        // 线程池的工作线程在某门店的请求里被懒创建：不能因此永久带上该门店（或 ignore=true）
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            StoreContextHolder.setStoreId(11L);
            StoreContextHolder.setIgnore(true);
            Object[] seen = pool.submit(() -> new Object[]{StoreContextHolder.getStoreId(), StoreContextHolder.isIgnore()})
                    .get(10, TimeUnit.SECONDS);
            assertNull(seen[0], "新线程不应继承门店");
            assertEquals(false, seen[1], "新线程不应继承 ignore");
            StoreContextHolder.clear();
            assertNull(runIn(pool, () -> assertThrows(IllegalStateException.class, storeInterceptor::getTenantId)));
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * 已修复（芋道原有风险，见 backend/UPSTREAM.md）：TenantContextHolder 原来用默认的 TransmittableThreadLocal，
     * 会被"创建线程"继承。普通线程池（没有 TtlExecutors 包装，例如 CacheUtils.buildAsyncReloadingCache 里的
     * Executors.newCachedThreadPool()）的工作线程如果在 A 租户请求里被创建，之后执行的所有任务都带着 A 租户（或 ignore=true），
     * 缺上下文时不报错而是静默使用 A。现在关掉了继承：工作线程里缺上下文必须报错。
     */
    @Test
    void fixed_tenantContextIsNotInheritedByThreadsCreatedInsideATenant() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            TenantContextHolder.setTenantId(1L);
            TenantContextHolder.setIgnore(true);
            // 在 A 租户（且 ignore）上下文里创建工作线程：新线程里看不到
            Object[] seen = pool.submit(() -> new Object[]{TenantContextHolder.getTenantId(), TenantContextHolder.isIgnore()})
                    .get(10, TimeUnit.SECONDS);
            assertNull(seen[0], "新线程不应继承租户");
            assertEquals(false, seen[1], "新线程不应继承 ignore");
            TenantContextHolder.clear();
            // 之后的任务：租户拦截器取值必须报错
            assertNull(runIn(pool, () -> assertThrows(NullPointerException.class, tenantInterceptor::getTenantId)));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void fixed_securityContextIsNotInheritedByNewThreads() throws Exception {
        // 登录用户（及其租户）同样不能被线程池懒创建的工作线程继承；@Async 仍经 TtlRunnable 显式传递
        TransmittableThreadLocalSecurityContextHolderStrategy strategy = new TransmittableThreadLocalSecurityContextHolderStrategy();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        ExecutorService ttlPool = TtlExecutors.getTtlExecutorService(Executors.newFixedThreadPool(1));
        try {
            Authentication auth = new TestingAuthenticationToken("user-of-tenant-1", null);
            strategy.getContext().setAuthentication(auth);
            assertNull(pool.submit(() -> strategy.getContext().getAuthentication()).get(10, TimeUnit.SECONDS),
                    "新线程不应继承登录用户");
            assertSame(auth, ttlPool.submit(() -> strategy.getContext().getAuthentication()).get(10, TimeUnit.SECONDS),
                    "TtlExecutors 仍显式传递登录用户");
        } finally {
            strategy.clearContext();
            pool.shutdownNow();
            ttlPool.shutdownNow();
        }
    }

    @Test
    void asyncExecutorDecoratedWithTtlRunnableTransmitsTenantAndDoesNotLeakIt() throws Exception {
        // 与 YudaoAsyncAutoConfiguration 对 @Async 线程池的处理一致：setTaskDecorator(TtlRunnable::get)
        org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor executor =
                new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setTaskDecorator(com.alibaba.ttl.TtlRunnable::get);
        executor.initialize();
        try {
            TenantContextHolder.setTenantId(3L);
            assertEquals(3L, executor.submit(TenantContextHolder::getTenantId).get(10, TimeUnit.SECONDS));
            TenantContextHolder.clear();
            assertNull(executor.submit(TenantContextHolder::getTenantId).get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdown();
        }
    }

    // ========== 定时任务 ==========

    @Test
    void jobWithoutTenantJobAnnotationHasNoTenantAndFails() throws Exception {
        // Quartz 工作线程里没有任何上下文：普通 Job 访问租户表必须报错，而不是查全部租户
        ExecutorService quartzLikeWorker = Executors.newSingleThreadExecutor();
        try {
            assertNull(runIn(quartzLikeWorker, this::assertBothFail));
        } finally {
            quartzLikeWorker.shutdownNow();
        }
    }

    @Test
    void tenantJobRunsEachTenantWithItsOwnContextAndWithoutStore() throws Throwable {
        TenantFrameworkService tenantService = mock(TenantFrameworkService.class);
        when(tenantService.getTenantIdList()).thenReturn(List.of(1L, 2L, 3L));
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        Map<Long, Throwable> storeErrors = new ConcurrentHashMap<>();
        when(joinPoint.proceed()).thenAnswer(inv -> {
            Long tenantId = ((LongValue) tenantInterceptor.getTenantId()).getValue();
            try {
                storeInterceptor.getTenantId();
            } catch (Throwable e) {
                storeErrors.put(tenantId, e);
            }
            return "ok-" + tenantId;
        });
        String result = new TenantJobAspect(tenantService).around(joinPoint, mock(TenantJob.class));
        assertTrue(result.contains("\"1\":\"ok-1\"") && result.contains("\"2\":\"ok-2\"") && result.contains("\"3\":\"ok-3\""), result);
        // 租户级 Job 里没有门店上下文：访问门店级表必须报错（门店级 Job 需显式 StoreUtils.execute 逐店执行）
        assertEquals(3, storeErrors.size());
        storeErrors.values().forEach(e -> assertInstanceOf(IllegalStateException.class, e));
        // 执行完不残留
        assertNull(TenantContextHolder.getTenantId());
    }

    // ========== MQ 消费 ==========

    static class DemoMessage extends AbstractRedisMessage {
    }

    @Test
    void mqConsumerWithoutTenantHeaderFails() {
        TenantRedisMessageInterceptor interceptor = new TenantRedisMessageInterceptor();
        DemoMessage message = new DemoMessage();
        // 生产者在无租户上下文时发送：不带租户头
        interceptor.sendMessageBefore(message);
        assertNull(message.getHeader(HEADER_TENANT_ID));
        interceptor.consumeMessageBefore(message);
        try {
            assertBothFail();
        } finally {
            interceptor.consumeMessageAfter(message);
        }
    }

    @Test
    void mqConsumerRestoresTenantFromHeaderAndClearsAfterwards() {
        TenantRedisMessageInterceptor interceptor = new TenantRedisMessageInterceptor();
        DemoMessage message = new DemoMessage();
        TenantUtils.execute(7L, () -> interceptor.sendMessageBefore(message));
        assertEquals("7", message.getHeader(HEADER_TENANT_ID));

        interceptor.consumeMessageBefore(message);
        assertEquals(7L, ((LongValue) tenantInterceptor.getTenantId()).getValue());
        // 消息不带门店：消费者访问门店级表必须报错
        assertThrows(IllegalStateException.class, storeInterceptor::getTenantId);
        interceptor.consumeMessageAfter(message);
        assertThrows(NullPointerException.class, tenantInterceptor::getTenantId, "消费完必须清理租户上下文");
    }

    // ========== 工具方法的恢复语义 ==========

    @Test
    void executeHelpersRestorePreviousContextEvenOnException() {
        Supplier<Object> boom = () -> {
            throw new IllegalArgumentException("boom");
        };
        assertThrows(IllegalArgumentException.class, () -> StoreUtils.execute(5L, boom));
        assertThrows(IllegalArgumentException.class, () -> StoreUtils.executeIgnore(boom));
        assertThrows(RuntimeException.class, () -> TenantUtils.executeIgnore(() -> {
            throw new IllegalArgumentException("boom");
        }));
        assertNull(StoreContextHolder.getStoreId());
        assertFalse(StoreContextHolder.isIgnore());
        assertFalse(TenantContextHolder.isIgnore());
        assertBothFail();
    }

}
