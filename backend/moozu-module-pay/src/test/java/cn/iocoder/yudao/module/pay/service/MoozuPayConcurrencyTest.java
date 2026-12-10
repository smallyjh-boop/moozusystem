package cn.iocoder.yudao.module.pay.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayChannelClient;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayPlatform;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import cn.iocoder.yudao.module.pay.dal.mysql.*;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;
import cn.iocoder.yudao.module.pay.isolation.PayIsolationDbTestConfiguration;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillPaymentMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.reconcile.ReconcileService;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/**
 * 资金类并发（H2 + 真实 Mapper，条件更新 / 唯一索引在数据库里生效）：
 * <ol>
 *     <li>同一支付单的回调、回调重放、主动查询并发：PAYING→SUCCESS 只成功一次，账单只入账一次（同一幂等键）</li>
 *     <li>同一笔收款并发部分退款：累计不超过原收款（可退余额条件累加）；同一幂等键并发只退一次</li>
 *     <li>同一班次并发交班只成功一次</li>
 *     <li>账单已不能入账时原路自动全额退款（REJECTED）</li>
 * </ol>
 * 交易模块（BillService）用内存模拟：payExternal 按幂等键只入账一次（与真实实现的唯一索引语义一致）、防超付。
 */
@Import({PayIsolationDbTestConfiguration.class, MoozuPayOrderService.class, MoozuPayRefundService.class,
        MoozuCashierShiftService.class, MoozuPayAuditService.class, MoozuPayProperties.class})
class MoozuPayConcurrencyTest extends BaseDbUnitTest {

    static final long TENANT = 1L;
    static final long STORE = 11L;
    static final long BILL = 500L;
    static final LocalDate DAY = LocalDate.of(2026, 12, 10);

    @MockitoBean
    private BillService billService;
    @MockitoBean
    private MoozuPayStoreContext moozuPayStoreContext;
    @MockitoBean
    private MoozuPayMerchantService moozuPayMerchantService;
    @MockitoBean
    private MoozuPayChannelRegistry moozuPayChannelRegistry;
    @MockitoBean
    private StoredValueService storedValueService;
    @MockitoBean
    private BillPaymentMapper billPaymentMapper;
    @MockitoBean
    private ReconcileService reconcileService;

    @Resource
    private MoozuPayOrderService moozuPayOrderService;
    @Resource
    private MoozuPayRefundService moozuPayRefundService;
    @Resource
    private MoozuCashierShiftService moozuCashierShiftService;
    @Resource
    private MoozuPayOrderMapper moozuPayOrderMapper;
    @Resource
    private MoozuPayRefundMapper moozuPayRefundMapper;
    @Resource
    private MoozuPayRefundableMapper moozuPayRefundableMapper;
    @Resource
    private MoozuPayShiftMapper moozuPayShiftMapper;

    /** 模拟账单：应收、已收、幂等键 → 收款 */
    private final AtomicLong paid = new AtomicLong();
    private long due = 10_000;
    private String billStatus = "SETTLING";
    private final Map<String, BillPaymentDO> paymentsByKey = new ConcurrentHashMap<>();
    private final Map<Long, BillPaymentDO> paymentsById = new ConcurrentHashMap<>();
    private final AtomicInteger realInserts = new AtomicInteger();
    private final MockPayPlatform platform = new MockPayPlatform();
    private final MerchantCredential merchant = new MerchantCredential("WECHAT", "1900000001", null, "s3cret");

    @BeforeEach
    void setUp() {
        when(moozuPayStoreContext.storeId()).thenReturn(STORE);
        when(moozuPayStoreContext.nowUtc()).thenAnswer(i -> LocalDateTime.now());
        when(moozuPayStoreContext.businessDate()).thenReturn(DAY);
        when(moozuPayStoreContext.operatorId()).thenReturn(100L);
        StoreDO store = new StoreDO();
        store.setId(STORE);
        store.setCurrency("CNY");
        when(moozuPayStoreContext.store()).thenReturn(store);
        when(moozuPayMerchantService.resolve(any(), any())).thenReturn(merchant);
        when(moozuPayMerchantService.resolveBySubMch(any(), any(), any())).thenReturn(merchant);
        MoozuPayChannelClient client = new MockPayChannelClient("WECHAT", platform);
        when(moozuPayChannelRegistry.payClient("WECHAT")).thenReturn(client);
        when(billService.getBill(BILL)).thenAnswer(i -> {
            BillDO b = new BillDO();
            b.setId(BILL);
            b.setStatus(billStatus);
            b.setAmountDue(due);
            b.setPaidAmount(paid.get());
            b.setCurrency("CNY");
            return b;
        });
        when(billService.payExternal(eq(BILL), anyString(), anyLong(), any(), anyString())).thenAnswer(i -> {
            String key = i.getArgument(4);
            long amount = i.getArgument(2);
            synchronized (this) { // 与真实实现同样语义：幂等键唯一、条件累加防超付
                BillPaymentDO existing = paymentsByKey.get(key);
                if (existing != null) {
                    return existing;
                }
                if (!"SETTLING".equals(billStatus) || paid.get() + amount > due) {
                    throw new ServiceException(1_101_001_003, "支付金额超过未付金额，或账单状态已变化");
                }
                paid.addAndGet(amount);
                BillPaymentDO p = payment(i.getArgument(1), amount, key);
                paymentsByKey.put(key, p);
                realInserts.incrementAndGet();
                return p;
            }
        });
        when(billService.getPayment(anyLong())).thenAnswer(i -> paymentsById.get(i.<Long>getArgument(0)));
        when(billService.getPayments(BILL)).thenAnswer(i -> paymentsById.values().stream()
                .filter(p -> p.getBillId().equals(BILL)).sorted(Comparator.comparing(BillPaymentDO::getId)).toList());
    }

    private BillPaymentDO payment(String method, long amount, String key) {
        BillPaymentDO p = new BillPaymentDO();
        p.setId(9000L + paymentsById.size());
        p.setBillId(BILL);
        p.setMethod(method);
        p.setAmount(amount);
        p.setStatus("SUCCESS");
        p.setIdempotencyKey(key);
        p.setPaidAtUtc(LocalDateTime.now());
        paymentsById.put(p.getId(), p);
        return p;
    }

    private <T> T inStore(Callable<T> fn) {
        return TenantUtils.execute(TENANT, () -> StoreUtils.execute(STORE, () -> {
            try {
                return fn.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    /** 并发跑 n 个任务，返回成功结果与异常 */
    private <T> List<Object> race(int n, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(n, 6));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            fs.add(pool.submit(() -> {
                start.await();
                try {
                    return inStore(task);
                } catch (ServiceException e) {
                    return e;
                }
            }));
        }
        start.countDown();
        List<Object> out = new ArrayList<>();
        for (Future<Object> f : fs) {
            out.add(f.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return out;
    }

    @Test
    void notifyReplayAndQueryConcurrentlyApplyOnce() throws Exception {
        MoozuPayOrderDO order = inStore(() -> moozuPayOrderService.create(BILL, "WECHAT", "NATIVE", 3000, null, "k-order"));
        assertEquals("PAYING", order.getStatus());
        platform.markPaid("WECHAT", merchant.subMchId(), order.getOrderNo());
        String body = platform.notifyBody("WECHAT", merchant.subMchId(), order.getOrderNo());
        String sign = MockPayPlatform.sign(merchant.secret(), body);
        AtomicInteger turn = new AtomicInteger();
        List<Object> results = race(12, () -> turn.getAndIncrement() % 3 == 0
                ? moozuPayOrderService.sync(order.getOrderNo()).getApplyStatus()
                : moozuPayOrderService.handleNotify("WECHAT", Map.of(MockPayPlatform.SIGN_HEADER, sign), body).result());
        assertTrue(results.stream().noneMatch(r -> r instanceof Exception), results.toString());
        assertEquals(1, realInserts.get(), "账单只入账一次");
        assertEquals(3000, paid.get());
        MoozuPayOrderDO after = inStore(() -> moozuPayOrderMapper.selectById(order.getId()));
        assertEquals("SUCCESS", after.getStatus());
        assertEquals("APPLIED", after.getApplyStatus());
        assertNotNull(after.getBillPaymentId());
        assertEquals(8, after.getNotifyCount(), "8 次有效回调都计数");
        // 坏签名被拒
        ServiceException bad = assertThrows(ServiceException.class, () -> inStore(() ->
                moozuPayOrderService.handleNotify("WECHAT", Map.of(MockPayPlatform.SIGN_HEADER, "00"), body)));
        assertEquals(PAY_NOTIFY_BAD_SIGN.getCode(), bad.getCode());
    }

    @Test
    void paidButBillCannotAcceptIsAutoRefunded() throws Exception {
        MoozuPayOrderDO order = inStore(() -> moozuPayOrderService.create(BILL, "WECHAT", "NATIVE", 3000, null, "k-rej"));
        billStatus = "OPEN"; // 收银取消了结账
        platform.markPaid("WECHAT", merchant.subMchId(), order.getOrderNo());
        MoozuPayOrderDO after = inStore(() -> moozuPayOrderService.sync(order.getOrderNo()));
        assertEquals("REJECTED", after.getApplyStatus());
        assertNotNull(after.getAutoRefundNo());
        assertEquals(0, realInserts.get());
        assertEquals("SUCCESS", platform.queryRefund("WECHAT", merchant.subMchId(), order.getOrderNo(),
                after.getAutoRefundNo()).status(), "通道侧已原路退款");
    }

    @Test
    void micropaySuccessAppliesImmediatelyAndAmountGuard() throws Exception {
        MoozuPayOrderDO order = inStore(() -> moozuPayOrderService.create(BILL, "WECHAT", "MICROPAY", 4000, "134567", "k-mp"));
        assertEquals("APPLIED", order.getApplyStatus());
        // 剩余 6000，支付中的 5000 占额度后再要 2000 超出
        inStore(() -> moozuPayOrderService.create(BILL, "WECHAT", "NATIVE", 5000, null, "k-n1"));
        ServiceException e = assertThrows(ServiceException.class,
                () -> inStore(() -> moozuPayOrderService.create(BILL, "WECHAT", "NATIVE", 2000, null, "k-n2")));
        assertEquals(PAY_AMOUNT_EXCEEDS.getCode(), e.getCode());
        // 付款码失败
        MoozuPayOrderDO failed = inStore(() -> moozuPayOrderService.create(BILL, "WECHAT", "MICROPAY", 100, "fail-1", "k-f"));
        assertEquals("FAILED", failed.getStatus());
    }

    @Test
    void concurrentPartialRefundsNeverExceedPayment() throws Exception {
        billStatus = "PAID";
        BillPaymentDO cash = payment("CASH", 1000, "cash-1");
        AtomicInteger n = new AtomicInteger();
        List<Object> results = race(10, () -> moozuPayRefundService.refundPayment(BILL, cash.getId(), 300L, "顾客退单",
                "r-" + n.getAndIncrement()));
        long ok = results.stream().filter(r -> r instanceof MoozuPayRefundDO).count();
        assertEquals(3, ok, results.toString());
        assertTrue(results.stream().filter(r -> r instanceof ServiceException)
                .allMatch(r -> ((ServiceException) r).getCode().equals(REFUND_EXCEEDS.getCode())));
        inStore(() -> {
            assertEquals(900, moozuPayRefundableMapper.selectByPaymentId(cash.getId()).getRefundedAmount());
            assertEquals(3, moozuPayRefundMapper.selectListByPaymentId(cash.getId()).size());
            return null;
        });
        // 同一幂等键并发：只退一次
        BillPaymentDO cash2 = payment("CASH", 500, "cash-2");
        List<Object> same = race(8, () -> moozuPayRefundService.refundPayment(BILL, cash2.getId(), 200L, "重复点击", "same-key"));
        Set<Long> ids = new HashSet<>();
        same.stream().filter(r -> r instanceof MoozuPayRefundDO).forEach(r -> ids.add(((MoozuPayRefundDO) r).getId()));
        assertEquals(1, ids.size(), same.toString());
        inStore(() -> {
            assertEquals(200, moozuPayRefundableMapper.selectByPaymentId(cash2.getId()).getRefundedAmount());
            return null;
        });
    }

    @Test
    void refundableBeforeAnyRefundIsComputedFromPayments() {
        billStatus = "PAID";
        BillPaymentDO cash = payment("CASH", 1000, "q-cash");
        BillPaymentDO wx = payment("WECHAT", 2000, "q-wx");
        payment("CREDIT", 700, "q-credit"); // 挂账不能原路退：不列出
        BillPaymentDO reversal = payment("CASH", -100, "q-rev"); // 负数冲销行：不列出
        reversal.setStatus("SUCCESS");
        // 从未退过款：没有可退余额行，直接查也要返回全额可退
        List<MoozuPayRefundableDO> before = inStore(() -> moozuPayRefundService.refundableByBill(BILL));
        assertEquals(List.of(cash.getId(), wx.getId()), before.stream().map(MoozuPayRefundableDO::getPaymentId).toList());
        assertTrue(before.stream().allMatch(r -> r.getRefundedAmount() == 0 && r.getId() == null));
        assertEquals(List.of(1000L, 2000L), before.stream().map(MoozuPayRefundableDO::getPaidAmount).toList());
        inStore(() -> {
            assertNull(moozuPayRefundableMapper.selectByPaymentId(cash.getId()), "查询不建行（只读）");
            return null;
        });
        // 退过一次之后以余额行为准
        inStore(() -> moozuPayRefundService.refundPayment(BILL, cash.getId(), 300L, "少收", "q-r1"));
        List<MoozuPayRefundableDO> after = inStore(() -> moozuPayRefundService.refundableByBill(BILL));
        MoozuPayRefundableDO c = after.stream().filter(r -> r.getPaymentId().equals(cash.getId())).findFirst().orElseThrow();
        assertEquals(300, c.getRefundedAmount());
        assertNotNull(c.getId());
        assertEquals(0, after.stream().filter(r -> r.getPaymentId().equals(wx.getId())).findFirst().orElseThrow().getRefundedAmount());
    }

    @Test
    void concurrentRefundableQueriesAndRefundsNeverExceed() throws Exception {
        billStatus = "PAID";
        BillPaymentDO cash = payment("CASH", 1000, "cq-cash");
        AtomicInteger n = new AtomicInteger();
        List<Object> results = race(16, () -> {
            int i = n.getAndIncrement();
            if (i % 2 == 0) {
                return moozuPayRefundService.refundableByBill(BILL);
            }
            return moozuPayRefundService.refundPayment(BILL, cash.getId(), 300L, "并发退款", "cq-" + i);
        });
        long ok = results.stream().filter(r -> r instanceof MoozuPayRefundDO).count();
        assertEquals(3, ok, results.toString());
        for (Object r : results) {
            if (r instanceof List<?> list) {
                MoozuPayRefundableDO row = (MoozuPayRefundableDO) list.get(0);
                assertEquals(1000, row.getPaidAmount());
                assertTrue(row.getRefundedAmount() >= 0 && row.getRefundedAmount() <= 900
                        && row.getRefundedAmount() % 300 == 0, String.valueOf(row.getRefundedAmount()));
            } else if (r instanceof ServiceException e) {
                assertEquals(REFUND_EXCEEDS.getCode(), e.getCode());
            }
        }
        MoozuPayRefundableDO fin = inStore(() -> moozuPayRefundService.refundableByBill(BILL)).get(0);
        assertEquals(900, fin.getRefundedAmount());
    }

    @Test
    void refundRequiresReasonAndPaidOrSettlingBill() {
        billStatus = "PAID";
        BillPaymentDO cash = payment("CASH", 1000, "cash-x");
        ServiceException e = assertThrows(ServiceException.class,
                () -> inStore(() -> moozuPayRefundService.refundPayment(BILL, cash.getId(), 100L, " ", "k")));
        assertEquals(REFUND_REASON_REQUIRED.getCode(), e.getCode());
        billStatus = "OPEN";
        e = assertThrows(ServiceException.class,
                () -> inStore(() -> moozuPayRefundService.refundPayment(BILL, cash.getId(), 100L, "x", "k")));
        assertEquals(REFUND_BILL_STATUS.getCode(), e.getCode());
    }

    @Test
    void concurrentShiftCloseOnlyOnce() throws Exception {
        when(billPaymentMapper.selectListByPaidAtBetween(any(), any())).thenReturn(List.of());
        MoozuPayShiftDO shift = inStore(() -> moozuCashierShiftService.open(5000));
        ServiceException again = assertThrows(ServiceException.class, () -> inStore(() -> moozuCashierShiftService.open(0)));
        assertEquals(SHIFT_ALREADY_OPEN.getCode(), again.getCode());
        List<Object> results = race(8, () -> moozuCashierShiftService.close(shift.getId(), 5000, null, false));
        assertEquals(1, results.stream().filter(r -> r instanceof MoozuCashierShiftService.ShiftView).count(), results.toString());
        inStore(() -> {
            MoozuPayShiftDO closed = moozuPayShiftMapper.selectById(shift.getId());
            assertEquals("CLOSED", closed.getStatus());
            assertEquals(0, closed.getCashDiff());
            return null;
        });
    }

    @Test
    void shiftCashDiffNeedsReason() {
        BillPaymentDO cash = payment("CASH", 2500, "c1");
        cash.setCreator("100");
        BillPaymentDO wx = payment("WECHAT", 4000, "c2");
        wx.setCreator("100");
        BillPaymentDO other = payment("CASH", 999, "c3");
        other.setCreator("200"); // 别的收银员
        when(billPaymentMapper.selectListByPaidAtBetween(any(), any())).thenReturn(List.of(cash, wx, other));
        MoozuPayShiftDO shift = inStore(() -> moozuCashierShiftService.open(1000));
        MoozuCashierShiftService.ShiftView cur = inStore(() -> moozuCashierShiftService.current());
        assertEquals(3500, cur.summary().expectedCash());
        assertEquals(6500, cur.summary().collectedTotal());
        ServiceException e = assertThrows(ServiceException.class,
                () -> inStore(() -> moozuCashierShiftService.close(shift.getId(), 3400, "", false)));
        assertEquals(SHIFT_DIFF_REASON_REQUIRED.getCode(), e.getCode());
        MoozuCashierShiftService.ShiftView v = inStore(() -> moozuCashierShiftService.close(shift.getId(), 3400, "找零错", false));
        assertEquals(-100, v.shift().getCashDiff());
    }

}
