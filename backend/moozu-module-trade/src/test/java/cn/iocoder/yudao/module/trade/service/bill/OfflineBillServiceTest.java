package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.config.MoozuStoreAutoConfiguration;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.config.YudaoTenantAutoConfiguration;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.member.api.BrandMemberTradeApi;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import cn.iocoder.yudao.module.trade.event.RoomSessionEventPublisher;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.fee.RoomFeeCalculator;
import cn.iocoder.yudao.module.trade.service.rule.RoomPricingService;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.BILL_NOT_OPEN;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** 断网收银重放（H2，真实事务）：差额入账、现金不丢、重复 / 并发重放只记一次，对账等式始终成立 */
@Import({OfflineBillServiceTest.Config.class, OfflineBillService.class, BillService.class, RoomFeeCalculator.class, TradeClock.class})
class OfflineBillServiceTest extends BaseDbUnitTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean
        public TransactionTemplate transactionTemplate(PlatformTransactionManager tm) {
            return new TransactionTemplate(tm);
        }

        @Bean
        @Lazy(false)
        public TenantLineInnerInterceptor tenantLineInnerInterceptor(MybatisPlusInterceptor interceptor) {
            return new YudaoTenantAutoConfiguration().tenantLineInnerInterceptor(new TenantProperties(), interceptor);
        }

        @Bean
        @Lazy(false)
        public TenantLineInnerInterceptor storeLineInnerInterceptor(MybatisPlusInterceptor interceptor,
                                                                    @Qualifier("tenantLineInnerInterceptor") TenantLineInnerInterceptor tenantLine) {
            return new MoozuStoreAutoConfiguration().storeLineInnerInterceptor(interceptor);
        }
    }

    private static final long TENANT = 1L;
    private static final long STORE = 11L;
    /** 开台 1 小时、默认每小时 10000 */
    private static final long DUE = 10_000;

    @MockitoBean
    private RoomPricingService roomPricingService;
    @MockitoBean
    private StoreMapper storeMapper;
    @MockitoBean
    private StoredValueService storedValueService;
    @MockitoBean
    private RoomSessionEventPublisher eventPublisher;
    @MockitoBean
    private BrandMemberTradeApi memberApi;
    @Resource
    private OfflineBillService offlineBillService;
    @Resource
    private BillService billService;
    @Resource
    private BillMapper billMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private BillPaymentMapper paymentMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;

    private Long session;

    @BeforeEach
    void seed() {
        StoreDO store = new StoreDO();
        store.setId(STORE);
        when(storeMapper.selectById(any())).thenReturn(store);
        session = in(() -> open("k"));
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private Long open(String key) {
        LocalDateTime opened = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(60).minusSeconds(5);
        RoomSessionDO s = new RoomSessionDO();
        s.setBusinessDate(LocalDate.of(2026, 12, 22));
        s.setStatus("OPEN");
        s.setGuestCount(2);
        s.setOpenedAtUtc(opened);
        s.setIdempotencyKey(key);
        sessionMapper.insert(s);
        RoomOccupancyDO o = new RoomOccupancyDO();
        o.setSessionId(s.getId());
        o.setRoomId(300L);
        o.setActiveRoomId(300L);
        o.setRoomType("KTV");
        o.setStartAtUtc(opened);
        occupancyMapper.insert(o);
        BillDO b = new BillDO();
        b.setSessionId(s.getId());
        b.setBusinessDate(s.getBusinessDate());
        b.setCurrency("CNY");
        b.setStatus("OPEN");
        b.setAmountDue(0L);
        b.setPaidAmount(0L);
        b.setItemSeq(0);
        billMapper.insert(b);
        return s.getId();
    }

    @Test
    void sameAmountLeavesNoAdjustment() {
        OfflineBillService.SettleResult r = in(() -> offlineBillService.settle(session, DUE, "s1"));
        assertEquals(DUE, r.cloudDue());
        assertFalse(r.adjusted());
        assertEquals(0, in(() -> offlineBillService.payCash(r.bill().getId(), DUE, "p1")).extra());
        assertBalanced(DUE, 1);
        assertTrue(adjustments().isEmpty());
    }

    @Test
    void differenceIsBookedAndSessionCloses() {
        // 店内少算 1000：以已收现金为准，差额写负数明细，账单照常结清（不会一直占着包房）
        OfflineBillService.SettleResult r = in(() -> offlineBillService.settle(session, DUE - 1000, "s1"));
        assertTrue(r.adjusted());
        assertEquals(DUE, r.cloudDue());
        in(() -> offlineBillService.payCash(r.bill().getId(), DUE - 1000, "p1"));
        assertBalanced(DUE - 1000, 1);
        assertEquals(List.of(-1000L), adjustments());
        // 重放中途崩溃后再来一次：结果相同，不重复写差额
        OfflineBillService.SettleResult again = in(() -> offlineBillService.settle(session, DUE - 1000, "s1"));
        assertTrue(again.adjusted());
        assertEquals(DUE, again.cloudDue());
        assertBalanced(DUE - 1000, 1);
    }

    @Test
    void zeroDueStoreSideClosesImmediately() {
        in(() -> offlineBillService.settle(session, 0L, "s1"));
        assertBalanced(0, 0);
    }

    @Test
    void cashIsKeptWhenCloudAlreadyPaid() {
        // 断网期间顾客在手机上已付清，店内又收了现金：现金原样入账，多出部分写差额待退款
        BillDO bill = in(() -> billService.startSettle(session));
        in(() -> billService.pay(bill.getId(), "CASH", DUE, null, "online"));
        OfflineBillService.SettleResult r = in(() -> offlineBillService.settle(session, DUE, "s1"));
        assertFalse(r.adjusted());
        assertEquals(DUE, in(() -> offlineBillService.payCash(bill.getId(), DUE, "p1")).extra());
        assertEquals(DUE, in(() -> offlineBillService.payCash(bill.getId(), DUE, "p1")).extra(), "重复重放返回同一结果");
        assertBalanced(DUE * 2, 2);
        assertEquals(List.of(DUE), adjustments());
    }

    @Test
    void partlyPaidInCloudKeepsAllCash() {
        BillDO bill = in(() -> billService.startSettle(session));
        in(() -> billService.pay(bill.getId(), "CASH", 4000, null, "online"));
        assertEquals(4000, in(() -> offlineBillService.payCash(bill.getId(), DUE, "p1")).extra());
        assertBalanced(DUE + 4000, 2);
    }

    @Test
    void cancelledSessionIsRejectedForManualHandling() {
        in(() -> billMapper.markCancelled(billMapper.selectBySessionId(session).getId()));
        ServiceException e = assertThrows(ServiceException.class, () -> in(() -> offlineBillService.settle(session, DUE, "s1")));
        assertEquals(BILL_NOT_OPEN.getCode(), e.getCode());
        assertThrows(ServiceException.class, () -> in(() -> offlineBillService.payCash(
                billMapper.selectBySessionId(session).getId(), DUE, "p1")));
    }

    /** 同一批命令被并发上传、同时云端还有在线收款：结账一次、每笔现金各入账一次 */
    @Test
    void concurrentReplaysBookOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            String k = "c" + round;
            session = in(() -> open(k));
            Long billId = in(() -> billMapper.selectBySessionId(session).getId());
            ExecutorService pool = Executors.newFixedThreadPool(6);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    in(() -> offlineBillService.settle(session, DUE + 500, "s" + k));
                    return in(() -> offlineBillService.payCash(billId, DUE + 500, "p" + k));
                }));
            }
            go.countDown();
            for (Future<?> f : fs) {
                f.get(30, TimeUnit.SECONDS);
            }
            pool.shutdown();
            assertBalanced(DUE + 500, 1);
            assertEquals(List.of(500L), adjustments());
        }
    }

    private void assertBalanced(long due, int payments) {
        in(() -> {
            BillDO b = billMapper.selectBySessionId(session);
            assertEquals("PAID", b.getStatus());
            assertEquals("CLOSED", sessionMapper.selectById(session).getStatus());
            assertEquals(due, b.getAmountDue());
            assertEquals(due, b.getPaidAmount());
            assertEquals(due, itemMapper.selectListByBillIds(List.of(b.getId())).stream().mapToLong(BillItemDO::getAmount).sum());
            List<BillPaymentDO> pays = paymentMapper.selectListByBillId(b.getId());
            assertEquals(payments, pays.size());
            assertEquals(due, pays.stream().mapToLong(BillPaymentDO::getAmount).sum());
            return null;
        });
    }

    private List<Long> adjustments() {
        return in(() -> itemMapper.selectListByBillIds(List.of(billMapper.selectBySessionId(session).getId())).stream()
                .filter(i -> "ADJUST".equals(i.getItemType())).map(BillItemDO::getAmount).toList());
    }

    private static <T> T in(Supplier<T> fn) {
        return TenantUtils.execute(TENANT, (Callable<T>) () -> StoreUtils.execute(STORE, fn));
    }

}
