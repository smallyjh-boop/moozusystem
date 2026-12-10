package cn.iocoder.yudao.module.trade.service.sv;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvAccountDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvLedgerDO;
import cn.iocoder.yudao.module.trade.dal.mysql.SvAccountMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.SvLedgerMapper;
import cn.iocoder.yudao.module.trade.framework.TradeConfigKeys;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.SV_BALANCE_NOT_ENOUGH;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 储值消费：拆分策略取自品牌配置；并发下不扣成负数。
 *
 * 账户行用内存对象模拟：deduct 与数据库一样是"余额足够才扣"的条件原子更新；
 * 并发测试里 selectByIdForUpdate 故意返回不加锁的旧快照（模拟锁失效 / 读到旧值），验证条件扣减兜底。
 */
class StoredValueConsumeTest {

    private static final long ACCOUNT_ID = 7L;

    private final Object lock = new Object();
    private long principal;
    private long bonus;
    private final List<SvLedgerDO> ledgers = new CopyOnWriteArrayList<>();

    private StoredValueService service;
    private MoozuConfigService moozuConfigService;

    @BeforeEach
    void setUp() {
        SvAccountMapper accountMapper = mock(SvAccountMapper.class);
        when(accountMapper.selectByIdForUpdate(ACCOUNT_ID)).thenAnswer(inv -> snapshot());
        when(accountMapper.deduct(eq(ACCOUNT_ID), anyLong(), anyLong())).thenAnswer(inv -> {
            long p = inv.getArgument(1);
            long b = inv.getArgument(2);
            synchronized (lock) {
                if (principal >= p && bonus >= b) {
                    principal -= p;
                    bonus -= b;
                    return 1;
                }
                return 0;
            }
        });
        SvLedgerMapper ledgerMapper = mock(SvLedgerMapper.class);
        when(ledgerMapper.insert(any(SvLedgerDO.class))).thenAnswer(inv -> {
            ledgers.add(inv.getArgument(0));
            return 1;
        });
        StoreMapper storeMapper = mock(StoreMapper.class);
        StoreDO store = new StoreDO();
        store.setId(1L);
        store.setCurrency("CNY");
        when(storeMapper.selectById(any())).thenReturn(store);
        moozuConfigService = mock(MoozuConfigService.class);

        service = new StoredValueService();
        ReflectionTestUtils.setField(service, "accountMapper", accountMapper);
        ReflectionTestUtils.setField(service, "ledgerMapper", ledgerMapper);
        ReflectionTestUtils.setField(service, "storeMapper", storeMapper);
        ReflectionTestUtils.setField(service, "moozuConfigService", moozuConfigService);
        ReflectionTestUtils.setField(service, "clock", new TradeClock());
    }

    private SvAccountDO snapshot() {
        SvAccountDO a = new SvAccountDO();
        a.setId(ACCOUNT_ID);
        a.setCurrency("CNY");
        a.setStatus(0);
        synchronized (lock) {
            a.setPrincipalBalance(principal);
            a.setBonusBalance(bonus);
        }
        return a;
    }

    private void useStrategy(SvSplitStrategy strategy) {
        when(moozuConfigService.getEnum(TradeConfigKeys.SV_SPLIT_STRATEGY, SvSplitStrategy.class)).thenReturn(strategy);
    }

    @ParameterizedTest
    @CsvSource({
            "PROPORTIONAL, -5000, -1000",
            "PRINCIPAL_FIRST, -6000, 0",
            "BONUS_FIRST, -4000, -2000"})
    void splitFollowsBrandConfig(SvSplitStrategy strategy, long principalDelta, long bonusDelta) {
        principal = 10000;
        bonus = 2000;
        useStrategy(strategy);
        SvLedgerDO ledger = StoreUtils.execute(1L, () -> service.consumeInTransaction(ACCOUNT_ID, 6000, "k", "BILL", 1L));
        assertEquals(principalDelta, ledger.getPrincipalDelta());
        assertEquals(bonusDelta, ledger.getBonusDelta());
        assertEquals(10000 + principalDelta, principal);
        assertEquals(2000 + bonusDelta, bonus);
        assertEquals(principal, ledger.getPrincipalAfter());
        assertEquals(bonus, ledger.getBonusAfter());
    }

    @ParameterizedTest
    @EnumSource(SvSplitStrategy.class)
    void concurrentConsumeNeverGoesNegative(SvSplitStrategy strategy) throws Exception {
        principal = 15000;
        bonus = 2000;
        useStrategy(strategy);
        int n = 40;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger notEnough = new AtomicInteger();
        List<Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            int idx = i;
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    StoreUtils.execute(1L, () -> service.consumeInTransaction(ACCOUNT_ID, 500, "k" + idx, "BILL", 1L));
                    ok.incrementAndGet();
                } catch (ServiceException e) {
                    assertEquals(SV_BALANCE_NOT_ENOUGH.getCode(), e.getCode());
                    notEnough.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertTrue(principal >= 0 && bonus >= 0, strategy + " 余额不能为负：" + principal + "/" + bonus);
        assertEquals(n, ok.get() + notEnough.get());
        assertEquals(17000 - 500L * ok.get(), principal + bonus, strategy + " 扣款守恒");
        assertEquals(ok.get(), ledgers.size(), "每笔成功扣款恰好一条流水");
        long ledgerSum = ledgers.stream().mapToLong(l -> l.getPrincipalDelta() + l.getBonusDelta()).sum();
        assertEquals(-500L * ok.get(), ledgerSum, "流水合计 = 扣款合计");
        assertTrue(ok.get() <= 34, "最多 34 笔（17000 / 500）");
    }
}
