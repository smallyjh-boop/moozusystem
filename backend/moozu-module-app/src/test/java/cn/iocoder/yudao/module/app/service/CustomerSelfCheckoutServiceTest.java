package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.app.framework.MiniAppConfigKeys;
import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.roomsvc.service.SvcOrderService;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.enums.TradeErrorCodes;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 顾客自助结账（E4）：开关、拒绝条件、并发幂等。
 * 账单头条件更新（OPEN → SETTLING 只成功一次）用 CAS 模拟；数据库层面的互斥见端到端 app_e2e（顾客与店员同时结账）。
 */
class CustomerSelfCheckoutServiceTest {

    static final long SESSION = 10L;
    static final RoomPrincipal P = new RoomPrincipal(1L, 2L, 3L, 4L, SESSION, null, null);

    private CustomerSelfCheckoutService service;
    private BillService billService;
    private ClockOrderService clockOrderService;
    private SvcOrderService svcOrderService;
    private MoozuConfigService configService;
    private final AtomicReference<String> status = new AtomicReference<>("OPEN");
    private final AtomicInteger priced = new AtomicInteger();

    @BeforeEach
    void setUp() {
        billService = mock(BillService.class);
        clockOrderService = mock(ClockOrderService.class);
        svcOrderService = mock(SvcOrderService.class);
        configService = mock(MoozuConfigService.class);
        CustomerQueryService queryService = mock(CustomerQueryService.class);
        when(configService.getBool(MiniAppConfigKeys.SELF_CHECKOUT_ENABLED)).thenReturn(true);
        when(billService.getSessionGroup(SESSION)).thenReturn(List.of(SESSION));
        when(billService.getBillBySession(SESSION)).thenAnswer(inv -> {
            BillDO b = new BillDO();
            b.setId(20L);
            b.setStatus(status.get());
            return b;
        });
        // 开始结账 = 账单头条件更新 OPEN → SETTLING：并发时只有一个成功并计价一次，其余 BILL_NOT_OPEN
        when(billService.startSettle(SESSION)).thenAnswer(inv -> {
            if (!status.compareAndSet("OPEN", "SETTLING")) {
                throw new ServiceException(TradeErrorCodes.BILL_NOT_OPEN);
            }
            priced.incrementAndGet();
            return null;
        });
        when(queryService.myBill(any())).thenAnswer(inv -> {
            CustomerQueryService.MyBill b = new CustomerQueryService.MyBill();
            b.setStatus(status.get());
            b.setAmountDue("OPEN".equals(status.get()) ? null : 26800L);
            b.setPaidAmount(800L);
            return b;
        });

        service = new CustomerSelfCheckoutService();
        ReflectionTestUtils.setField(service, "billService", billService);
        ReflectionTestUtils.setField(service, "clockOrderService", clockOrderService);
        ReflectionTestUtils.setField(service, "svcOrderService", svcOrderService);
        ReflectionTestUtils.setField(service, "configService", configService);
        ReflectionTestUtils.setField(service, "customerQueryService", queryService);
        ReflectionTestUtils.setField(service, "transactionTemplate",
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    private static Integer code(Runnable r) {
        try {
            r.run();
        } catch (ServiceException e) {
            return e.getCode();
        }
        return 0;
    }

    @Test
    void disabledByDefault() {
        when(configService.getBool(MiniAppConfigKeys.SELF_CHECKOUT_ENABLED)).thenReturn(false);
        assertEquals(SELF_CHECKOUT_DISABLED.getCode(), code(() -> service.selfCheckout(P)));
        verify(billService, never()).startSettle(any());
    }

    @Test
    void rejectsActiveClockPendingExtensionAndUndeliveredOrders() {
        ClockOrderDO active = new ClockOrderDO();
        active.setId(7L);
        active.setStatus(ClockOrderDO.IN_SERVICE);
        active.setItemName("足疗 60 分钟");
        when(clockOrderService.listBySession(SESSION)).thenReturn(List.of(active));
        assertEquals(SELF_CHECKOUT_CLOCK_ACTIVE.getCode(), code(() -> service.selfCheckout(P)));

        ClockExtensionDO pending = new ClockExtensionDO();
        pending.setStatus(ClockExtensionDO.PENDING);
        when(clockOrderService.listExtensions(7L)).thenReturn(List.of(pending));
        assertEquals(SELF_CHECKOUT_EXTENSION_PENDING.getCode(), code(() -> service.selfCheckout(P)));

        active.setStatus(ClockOrderDO.FINISHED);
        when(svcOrderService.countUndeliveredTickets(any())).thenReturn(2L);
        assertEquals(SELF_CHECKOUT_ORDER_UNDELIVERED.getCode(), code(() -> service.selfCheckout(P)));
        verify(billService, never()).startSettle(any());
        assertEquals("OPEN", status.get());
    }

    @Test
    void undeliveredOrderFoundAfterLockRollsBack() {
        // 锁前检查通过，锁后（startSettle 已执行）才看到刚提交的点单：抛错 → 整个事务回滚（mock 事务管理器收到 rollback）
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        ReflectionTestUtils.setField(service, "transactionTemplate", new TransactionTemplate(tm));
        when(svcOrderService.countUndeliveredTickets(any())).thenReturn(0L, 1L);
        assertEquals(SELF_CHECKOUT_ORDER_UNDELIVERED.getCode(), code(() -> service.selfCheckout(P)));
        verify(tm).rollback(any());
        verify(tm, never()).commit(any());
    }

    @Test
    void repeatAfterStartIsIdempotent() {
        CustomerSelfCheckoutService.Result first = service.selfCheckout(P);
        CustomerSelfCheckoutService.Result again = service.selfCheckout(P);
        assertTrue(first.isStarted());
        assertFalse(again.isStarted());
        assertEquals(26000L, first.getToPay());
        assertEquals(26000L, again.getToPay());
        assertEquals(1, priced.get(), "房费 / 低消只计一次");
    }

    @Test
    void concurrentCustomersAndStaffPriceOnce() throws Exception {
        int n = 12;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<CustomerSelfCheckoutService.Result>> futures = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return service.selfCheckout(P);
            }));
        }
        // 店员同时点"开始结账"
        Future<?> staff = pool.submit(() -> {
            go.await();
            try {
                billService.startSettle(SESSION);
            } catch (ServiceException ignored) {
                // 顾客先到：店员看到"已进入结账"
            }
            return null;
        });
        go.countDown();
        int started = 0;
        for (Future<CustomerSelfCheckoutService.Result> f : futures) {
            CustomerSelfCheckoutService.Result r = f.get(10, TimeUnit.SECONDS);
            assertEquals(26000L, r.getToPay(), "每个请求都拿到同一个待付金额");
            started += r.isStarted() ? 1 : 0;
        }
        staff.get(10, TimeUnit.SECONDS);
        pool.shutdown();
        assertEquals(1, priced.get(), "并发只开始结账一次");
        assertTrue(started <= 1, "最多一个顾客请求真正开始结账（店员先到时为 0）");
        assertEquals("SETTLING", status.get());
    }

}
