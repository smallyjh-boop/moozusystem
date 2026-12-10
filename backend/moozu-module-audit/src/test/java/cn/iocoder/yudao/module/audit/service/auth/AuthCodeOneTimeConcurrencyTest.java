package cn.iocoder.yudao.module.audit.service.auth;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.audit.dal.dataobject.AuthGrantDO;
import cn.iocoder.yudao.module.audit.dal.mysql.AuthGrantMapper;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.audit.framework.AuditProperties;
import cn.iocoder.yudao.module.audit.isolation.AuditIsolationDbTestConfiguration;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.OpType;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 授权码"只能用一次"（H2 真实数据库 + 并发）：同一授权码 16 个线程在各自事务里同时使用，只有 1 个成功；
 * 业务事务回滚时授权码不消耗；远程审批同样只能用一次；以及过期、类型 / 金额 / 单据不符、错误码锁定、跨门店不可用。
 */
@Import(AuditIsolationDbTestConfiguration.class)
class AuthCodeOneTimeConcurrencyTest extends BaseDbUnitTest {

    static final long TENANT = 1L;
    static final long STORE = 11L;
    static final long OTHER_STORE = 12L;
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 12, 0);

    @Resource
    private AuthGrantMapper authGrantMapper;
    @Resource
    private PlatformTransactionManager transactionManager;

    private AuditAuthService service;
    private AuditClock clock;
    private final Map<Long, Integer> failures = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() {
        service = new AuditAuthService();
        clock = mock(AuditClock.class);
        when(clock.nowUtc()).thenAnswer(i -> NOW);
        when(clock.now()).thenAnswer(i -> NOW.toInstant(ZoneOffset.UTC));
        when(clock.businessDate()).thenReturn(LocalDate.of(2026, 12, 10));
        MoozuConfigService config = mock(MoozuConfigService.class);
        when(config.getInt(AuditConfigKeys.CODE_TTL_MINUTES)).thenReturn(5);
        when(config.getInt(AuditConfigKeys.REMOTE_TTL_MINUTES)).thenReturn(10);
        AuthAttemptLimiter limiter = new AuthAttemptLimiter() {
            @Override
            public boolean isLocked(Long tenantId, Long userId) {
                return failures.getOrDefault(userId, 0) >= 3;
            }

            @Override
            public void recordFailure(Long tenantId, Long userId) {
                failures.merge(userId, 1, Integer::sum);
            }
        };
        ReflectionTestUtils.setField(service, "authGrantMapper", authGrantMapper);
        ReflectionTestUtils.setField(service, "moozuConfigService", config);
        ReflectionTestUtils.setField(service, "auditClock", clock);
        ReflectionTestUtils.setField(service, "auditProperties", new AuditProperties());
        ReflectionTestUtils.setField(service, "authAttemptLimiter", limiter);
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private <R> R inStore(long store, java.util.function.Supplier<R> fn) {
        return TenantUtils.execute(TENANT, () -> StoreUtils.execute(store, fn));
    }

    private AuditAuthService.GeneratedCode code(Set<OpType> ops, long max) {
        return inStore(STORE, () -> service.generateCode(ops, max, null, null, null, "测试", 100L));
    }

    private AuditAuthService.Consumed consume(long store, AuditAuthService.Credential c, OpType op, long amount, Long user) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        return inStore(store, () -> tx.execute(s -> service.consume(c, op, amount, "SESSION", 1L, user)));
    }

    private static int code(Throwable e) {
        Throwable t = e;
        while (t != null && !(t instanceof ServiceException)) {
            t = t.getCause();
        }
        return t == null ? -1 : ((ServiceException) t).getCode();
    }

    @Test
    void sameCodeUsedConcurrentlyOnlyOnce() throws Exception {
        AuditAuthService.GeneratedCode g = code(EnumSet.of(OpType.DISCOUNT), 10_000);
        assertEquals(8, g.code().length());
        AuthGrantDO stored = inStore(STORE, () -> authGrantMapper.selectById(g.grantId()));
        assertNotEquals(g.code(), stored.getCodeDigest(), "库里只存摘要");
        assertEquals(64, stored.getCodeDigest().length());

        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        List<Integer> errors = Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            long user = 200L + i;
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    TransactionTemplate tx = new TransactionTemplate(transactionManager);
                    inStore(STORE, () -> tx.execute(s -> {
                        service.consume(new AuditAuthService.Credential(g.code(), null), OpType.DISCOUNT, 5_000,
                                "SESSION", 1L, user);
                        try {
                            Thread.sleep(30); // 持有行锁一会儿，让其他线程真正撞上
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return null;
                    }));
                    ok.incrementAndGet();
                } catch (Exception e) {
                    errors.add(code(e));
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertEquals(1, ok.get(), "并发使用同一授权码只能成功一次，失败：" + errors);
        assertEquals(threads - 1, errors.size());
        AuthGrantDO after = inStore(STORE, () -> authGrantMapper.selectById(g.grantId()));
        assertEquals(AuthGrantDO.USED, after.getStatus());
        assertEquals(5_000L, after.getUsedAmount());
        assertNotNull(after.getUsedByUserId());
        // 之后再用：已使用
        ServiceException again = assertThrows(ServiceException.class,
                () -> consume(STORE, new AuditAuthService.Credential(g.code(), null), OpType.DISCOUNT, 1, 300L));
        assertEquals(AUTH_CODE_USED.getCode(), again.getCode());
    }

    @Test
    void rolledBackBusinessDoesNotConsumeCode() {
        AuditAuthService.GeneratedCode g = code(EnumSet.of(OpType.VOID_ITEM), 10_000);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class, () -> inStore(STORE, () -> tx.execute(s -> {
            service.consume(new AuditAuthService.Credential(g.code(), null), OpType.VOID_ITEM, 100, "ITEM", 1L, 9L);
            throw new IllegalStateException("业务失败");
        })));
        assertEquals(AuthGrantDO.ACTIVE, inStore(STORE, () -> authGrantMapper.selectById(g.grantId())).getStatus());
        assertNotNull(consume(STORE, new AuditAuthService.Credential(g.code(), null), OpType.VOID_ITEM, 100, 9L));
    }

    @Test
    void codeBoundToOpAmountStoreAndExpiry() {
        AuditAuthService.GeneratedCode g = code(EnumSet.of(OpType.DISCOUNT, OpType.GIFT), 1_000);
        AuditAuthService.Credential c = new AuditAuthService.Credential(g.code(), null);
        assertEquals(AUTH_OP_NOT_ALLOWED.getCode(), assertThrows(ServiceException.class,
                () -> consume(STORE, c, OpType.FREE_BILL, 10, 9L)).getCode());
        assertEquals(AUTH_AMOUNT_EXCEEDED.getCode(), assertThrows(ServiceException.class,
                () -> consume(STORE, c, OpType.DISCOUNT, 1_001, 9L)).getCode());
        // 别的门店：摘要带门店编号，查不到
        assertEquals(AUTH_CODE_INVALID.getCode(), assertThrows(ServiceException.class,
                () -> consume(OTHER_STORE, c, OpType.DISCOUNT, 10, 9L)).getCode());
        // 过期
        when(clock.nowUtc()).thenAnswer(i -> NOW.plusMinutes(6));
        assertEquals(AUTH_CODE_EXPIRED.getCode(), assertThrows(ServiceException.class,
                () -> consume(STORE, c, OpType.DISCOUNT, 10, 9L)).getCode());
    }

    @Test
    void wrongCodesLockTheUser() {
        code(EnumSet.of(OpType.DISCOUNT), 1_000);
        for (int i = 0; i < 3; i++) {
            assertEquals(AUTH_CODE_INVALID.getCode(), assertThrows(ServiceException.class,
                    () -> consume(STORE, new AuditAuthService.Credential("00000000x", null), OpType.DISCOUNT, 1, 77L)).getCode());
        }
        assertEquals(AUTH_LOCKED.getCode(), assertThrows(ServiceException.class,
                () -> consume(STORE, new AuditAuthService.Credential("00000000x", null), OpType.DISCOUNT, 1, 77L)).getCode());
    }

    @Test
    void remoteApprovalUsedOnceByRequesterOnly() throws Exception {
        AuthGrantDO req = inStore(STORE, () -> service.requestRemote(OpType.SESSION_CANCEL, 3_800, "SESSION", 1L, "客人走错房", 9L));
        AuditAuthService.Credential c = new AuditAuthService.Credential(null, req.getId());
        assertEquals(AUTH_GRANT_NOT_APPROVED.getCode(), assertThrows(ServiceException.class,
                () -> consume(STORE, c, OpType.SESSION_CANCEL, 3_800, 9L)).getCode(), "未批准不能用");
        assertEquals(AUTH_SELF_APPROVE.getCode(), assertThrows(ServiceException.class,
                () -> inStore(STORE, () -> service.decide(req.getId(), true, null, null, 9L))).getCode());
        AuthGrantDO approved = inStore(STORE, () -> service.decide(req.getId(), true, null, "同意", 100L));
        assertEquals(AuthGrantDO.APPROVED, approved.getStatus());
        assertEquals(AUTH_GRANT_NOT_REQUESTER.getCode(), assertThrows(ServiceException.class,
                () -> consume(STORE, c, OpType.SESSION_CANCEL, 3_800, 10L)).getCode());
        // 申请人并发重试 8 次：只成功 1 次
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            fs.add(pool.submit(() -> {
                try {
                    TransactionTemplate tx = new TransactionTemplate(transactionManager);
                    inStore(STORE, () -> tx.execute(s -> {
                        service.consume(c, OpType.SESSION_CANCEL, 3_800, "SESSION", 1L, 9L);
                        try {
                            Thread.sleep(30);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return null;
                    }));
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }));
        }
        int ok = 0;
        for (Future<Boolean> f : fs) {
            ok += f.get(60, TimeUnit.SECONDS) ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(1, ok);
        AuthGrantDO used = inStore(STORE, () -> authGrantMapper.selectById(req.getId()));
        assertEquals(AuthGrantDO.USED, used.getStatus());
        assertEquals(100L, used.getIssuerUserId());
        // 审批单绑定了会话 1：用于别的单据被拒（新申请）
        AuthGrantDO req2 = inStore(STORE, () -> service.requestRemote(OpType.SESSION_CANCEL, 100, "SESSION", 2L, "x", 9L));
        inStore(STORE, () -> service.decide(req2.getId(), true, null, null, 100L));
        assertEquals(AUTH_REF_MISMATCH.getCode(), assertThrows(ServiceException.class,
                () -> consume(STORE, new AuditAuthService.Credential(null, req2.getId()), OpType.SESSION_CANCEL, 100, 9L)).getCode());
    }

}
