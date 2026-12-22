package cn.iocoder.yudao.module.pay.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.pay.api.PayBizHandler;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayChannelClient;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayPlatform;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayOrderDO;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayOrderMapper;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;
import cn.iocoder.yudao.module.pay.isolation.PayIsolationDbTestConfiguration;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/** 业务收款（没有账单，预订定金）：并发只入账一次、拒收只退不入、关单与付款竞态不丢钱、整笔退款失败重试且只退一次 */
@Import({PayIsolationDbTestConfiguration.class, MoozuPayOrderService.class, MoozuPayAuditService.class,
        MoozuPayProperties.class, MoozuPayBizOrderTest.Beans.class})
class MoozuPayBizOrderTest extends BaseDbUnitTest {

    @TestConfiguration
    static class Beans {
        @Bean
        MoozuJobLock moozuJobLock() {
            return new MoozuJobLock(null);
        }

        @Bean
        Handler handler() {
            return new Handler();
        }
    }

    static class Handler implements PayBizHandler {
        final Set<String> applied = ConcurrentHashMap.newKeySet();
        final AtomicInteger calls = new AtomicInteger();
        volatile boolean reject;
        volatile boolean crash;

        @Override
        public String bizType() {
            return "RSV_DEPOSIT";
        }

        @Override
        public void onPaid(Long bizId, String orderNo, String channel, long amount) {
            calls.incrementAndGet();
            if (crash) {
                throw new IllegalStateException("数据库断开");
            }
            if (reject) {
                throw new ServiceException(1, "已释放");
            }
            applied.add(orderNo);
        }

        @Override
        public String reconcile(Long bizId, String orderNo, long amount, String refundStatus) {
            return null;
        }
    }

    @MockitoBean private BillService billService;
    @MockitoBean private MoozuPayStoreContext moozuPayStoreContext;
    @MockitoBean private MoozuPayMerchantService moozuPayMerchantService;
    @MockitoBean private MoozuPayChannelRegistry moozuPayChannelRegistry;
    @Resource private MoozuPayOrderService service;
    @Resource private MoozuPayOrderMapper mapper;
    @Resource private Handler handler;

    private final MockPayPlatform platform = new MockPayPlatform();
    private final MerchantCredential merchant = new MerchantCredential("WECHAT", "1900000001", null, "s3cret");
    private final AtomicBoolean refundDown = new AtomicBoolean();
    private final AtomicInteger refundCalls = new AtomicInteger();

    @BeforeEach
    void setUp() {
        handler.applied.clear();
        handler.calls.set(0);
        handler.reject = handler.crash = false;
        when(moozuPayStoreContext.storeId()).thenReturn(11L);
        when(moozuPayStoreContext.nowUtc()).thenAnswer(i -> LocalDateTime.now());
        when(moozuPayStoreContext.businessDate()).thenReturn(LocalDate.of(2026, 12, 24));
        when(moozuPayMerchantService.resolve(any(), any())).thenReturn(merchant);
        when(moozuPayMerchantService.resolveBySubMch(any(), any(), any())).thenReturn(merchant);
        when(moozuPayChannelRegistry.payClient("WECHAT")).thenReturn(new MockPayChannelClient("WECHAT", platform) {
            @Override
            public RefundResult refund(MerchantCredential m, RefundRequest request) {
                refundCalls.incrementAndGet();
                if (refundDown.get()) {
                    throw new IllegalStateException("通道超时");
                }
                return super.refund(m, request);
            }
        });
    }

    private <T> T in(Callable<T> fn) {
        return TenantUtils.execute(1L, () -> StoreUtils.execute(11L, () -> {
            try {
                return fn.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    private MoozuPayOrderDO order(long biz) {
        return in(() -> service.createBizJsapi("RSV_DEPOSIT", biz, "预订定金", 10000, "CNY", "WECHAT", "wx", "o1").order());
    }

    private MoozuPayOrderDO reload(MoozuPayOrderDO o) {
        return in(() -> mapper.selectById(o.getId()));
    }

    private String notifyPaid(MoozuPayOrderDO o) {
        platform.markPaid("WECHAT", merchant.subMchId(), o.getOrderNo());
        String body = platform.notifyBody("WECHAT", merchant.subMchId(), o.getOrderNo());
        return in(() -> service.handleNotify("WECHAT", Map.of(MockPayPlatform.SIGN_HEADER, MockPayPlatform.sign("s3cret", body)), body).result());
    }

    private String channelRefund(MoozuPayOrderDO o) {
        return platform.queryRefund("WECHAT", merchant.subMchId(), o.getOrderNo(), reload(o).getAutoRefundNo()).status();
    }

    private <T> List<T> race(int n, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            fs.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
        }
        start.countDown();
        List<T> out = new ArrayList<>();
        for (Future<T> f : fs) {
            out.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return out;
    }

    @Test
    void onePayingOrderPerBizAndConcurrentNotifyAppliesOnce() throws Exception {
        List<MoozuPayOrderDO> created = race(8, () -> order(1));
        assertEquals(1, created.stream().map(MoozuPayOrderDO::getOrderNo).distinct().count(), "同一预订并发下单只有一张支付中的单");
        MoozuPayOrderDO o = created.get(0);
        assertNull(o.getBillId());
        List<String> r = race(10, () -> notifyPaid(o));
        assertTrue(Set.of("APPLIED", "DUPLICATE").containsAll(r), r.toString());
        assertEquals(1, handler.calls.get(), "业务只被通知一次到账");
        assertEquals(Set.of(o.getOrderNo()), handler.applied);
        assertEquals("APPLIED", reload(o).getApplyStatus());
    }

    @Test
    void rejectedIsRefundedAndNeverAppliedAfterwards() {
        MoozuPayOrderDO o = order(2);
        handler.reject = true;
        refundDown.set(true);
        assertEquals("PENDING", notifyPaid(o), "拒收但退款超时：保持待处理");
        handler.reject = false; // 之后又有房了：已经决定退款，不能再入账
        refundDown.set(false);
        in(() -> service.syncBiz("RSV_DEPOSIT", x -> true));
        assertEquals("REJECTED", reload(o).getApplyStatus());
        assertTrue(handler.applied.isEmpty());
        assertEquals("SUCCESS", channelRefund(o));
    }

    @Test
    void temporaryFailureIsRetried() {
        MoozuPayOrderDO o = order(3);
        handler.crash = true;
        assertThrows(IllegalStateException.class, () -> notifyPaid(o));
        assertEquals("PENDING", reload(o).getApplyStatus());
        handler.crash = false;
        in(() -> service.syncBiz("RSV_DEPOSIT", x -> true));
        assertEquals("APPLIED", reload(o).getApplyStatus());
        assertEquals(0, refundCalls.get());
    }

    @Test
    void closeRaceDoesNotLoseMoney() {
        // 通道已付、回调丢失，业务过期去关单：通道说已付 → 按成功处理
        MoozuPayOrderDO o = order(4);
        platform.markPaid("WECHAT", merchant.subMchId(), o.getOrderNo());
        in(() -> service.syncBiz("RSV_DEPOSIT", x -> false));
        assertEquals("APPLIED", reload(o).getApplyStatus());
        // 本地已关闭、通道却确认已付：重新入账
        MoozuPayOrderDO p = order(5);
        platform.markPaid("WECHAT", merchant.subMchId(), p.getOrderNo());
        in(() -> mapper.markClosed(p.getId()));
        assertEquals("APPLIED", notifyPaid(p));
        assertTrue(handler.applied.contains(p.getOrderNo()));
        // 没付的过期单正常关闭，再下是新单
        MoozuPayOrderDO q = order(6);
        in(() -> service.syncBiz("RSV_DEPOSIT", x -> false));
        assertEquals("CLOSED", reload(q).getStatus());
        assertNotEquals(q.getOrderNo(), order(6).getOrderNo());
    }

    @Test
    void refundOnceAndRetriedUntilDone() throws Exception {
        MoozuPayOrderDO o = order(7);
        assertEquals("APPLIED", notifyPaid(o));
        assertEquals(1, race(8, () -> in(() -> service.beginBizRefund(o.getOrderNo(), "取消预订"))).stream().filter(x -> x).count());
        refundDown.set(true);
        in(() -> { service.runBizRefund(o.getOrderNo()); return 0; });
        assertEquals("PROCESSING", reload(o).getRefundStatus(), "通道超时保持处理中");
        refundDown.set(false);
        race(4, () -> in(() -> service.syncBiz("RSV_DEPOSIT", x -> true)));
        assertEquals("SUCCESS", reload(o).getRefundStatus());
        assertEquals("SUCCESS", channelRefund(o));
        assertNotNull(reload(o).getRefundedAtUtc());
    }

}
