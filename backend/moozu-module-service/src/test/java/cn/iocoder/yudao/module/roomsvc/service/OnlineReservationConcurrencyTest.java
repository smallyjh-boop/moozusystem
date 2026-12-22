package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.roomsvc.isolation.SvcIsolationDbTestConfiguration;
import cn.iocoder.yudao.module.roomsvc.service.OnlineReservationService.*;
import cn.iocoder.yudao.module.roomsvc.service.deposit.OnlineDepositRefunder;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 线上预订并发（H2 + 真实 Mapper / 事务；包房、门店、配置用模拟）：抢最后一间、重复点击、每人上限、
 * 付款与释放 / 取消同时发生时不丢钱。包房时段排他约束只有 PostgreSQL 有，由端到端覆盖。
 */
@Import({SvcIsolationDbTestConfiguration.class, ReservationService.class, OnlineReservationService.class,
        OnlineReservationConcurrencyTest.Beans.class})
class OnlineReservationConcurrencyTest extends BaseDbUnitTest {

    @TestConfiguration
    static class Beans {
        @Bean
        MoozuJobLock moozuJobLock() {
            return new MoozuJobLock(null);
        }

        @Bean
        TransactionTemplate transactionTemplate(PlatformTransactionManager manager) {
            return new TransactionTemplate(manager);
        }
    }

    static final long TENANT = 1L;
    static final long STORE = 11L;
    /** 门店当地（东八区）2026-12-24 14:00 */
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 24, 6, 0);
    static final LocalDateTime SLOT = LocalDateTime.of(2026, 12, 24, 19, 0);

    @MockitoBean private SvcContext svcContext;
    @MockitoBean private MoozuConfigService configService;
    @MockitoBean private StoreMapper storeMapper;
    @MockitoBean private RoomMapper roomMapper;
    @MockitoBean private RoomOccupancyMapper roomOccupancyMapper;
    @MockitoBean private BrandMemberService brandMemberService;
    @MockitoBean private RoomSessionService roomSessionService;
    @MockitoBean private BillService billService;
    @MockitoBean private SvcSessionResolver svcSessionResolver;
    @MockitoBean private OnlineDepositRefunder onlineDepositRefunder;

    @Resource private OnlineReservationService online;
    @Resource private ReservationService reservationService;
    @Resource private ReservationMapper reservationMapper;
    @Resource private DataSource dataSource;

    private final Map<String, String> config = new ConcurrentHashMap<>();
    private final List<RoomDO> rooms = new CopyOnWriteArrayList<>();
    private volatile LocalDateTime now;

    /** 与正式库一致的唯一约束（每店一行锁、幂等键）；只在本测试期间建，别的隔离测试会故意插同键行 */
    @BeforeEach
    void createUniqueIndexes() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE UNIQUE INDEX uk_t_rsv_lock ON moozu_svc_reservation_lock (tenant_id, store_id)");
        jdbc.execute("CREATE UNIQUE INDEX uk_t_rsv_idem ON moozu_svc_reservation (tenant_id, store_id, idempotency_key)");
    }

    @AfterEach
    void dropUniqueIndexes() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP INDEX uk_t_rsv_lock");
        jdbc.execute("DROP INDEX uk_t_rsv_idem");
    }

    @BeforeEach
    void setUp() {
        now = NOW;
        config.clear();
        new SvcConfigKeys().configDefinitions().forEach(d -> config.put(d.key(), d.defaultValue()));
        config.put(SvcConfigKeys.ONLINE_ENABLED, "true");
        when(configService.getInt(anyString())).thenAnswer(i -> Integer.parseInt(config.get(i.<String>getArgument(0))));
        when(configService.getLong(anyString())).thenAnswer(i -> Long.parseLong(config.get(i.<String>getArgument(0))));
        when(configService.getBool(anyString())).thenAnswer(i -> Boolean.parseBoolean(config.get(i.<String>getArgument(0))));
        StoreDO store = new StoreDO();
        store.setId(STORE);
        store.setName("一店");
        store.setStatus(0);
        store.setTimezone("Asia/Shanghai");
        store.setCurrency("CNY");
        store.setBusinessDayCutover(LocalTime.of(6, 0));
        when(storeMapper.selectById(STORE)).thenReturn(store);
        when(svcContext.store()).thenReturn(store);
        when(svcContext.nowUtc()).thenAnswer(i -> now);
        rooms.clear();
        rooms.add(room(1L));
        when(roomMapper.selectList()).thenAnswer(i -> List.copyOf(rooms));
        when(roomMapper.selectById(any())).thenAnswer(i -> rooms.stream().filter(r -> r.getId().equals(i.getArgument(0))).findFirst().orElse(null));
        when(roomOccupancyMapper.selectList(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of());
        when(onlineDepositRefunder.supports("WECHAT")).thenReturn(true);
    }

    static RoomDO room(long id) {
        RoomDO r = new RoomDO();
        r.setId(id);
        r.setRoomNo("V" + id);
        r.setRoomType("KTV_MEDIUM");
        r.setSeatCount(0);
        r.setStatus(0);
        return r;
    }

    private <T> T inTenant(Callable<T> fn) {
        return TenantUtils.execute(TENANT, () -> {
            try {
                return fn.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private <T> T inStore(Callable<T> fn) {
        return inTenant(() -> StoreUtils.execute(STORE, () -> {
            try {
                return fn.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    private List<Object> race(List<Callable<?>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(tasks.size(), 6));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> fs = new ArrayList<>();
        for (Callable<?> t : tasks) {
            fs.add(pool.submit(() -> {
                start.await();
                try {
                    return inTenant(t);
                } catch (ServiceException e) {
                    return e.getCode();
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

    private MyReservation book(long account, String key) {
        return online.create(new Guest(account, account, "o" + account), new CreateCmd(STORE, "KTV_MEDIUM", SLOT, 4, "王", null),
                key, () -> true);
    }

    private ReservationDO db(Long id) {
        return inStore(() -> reservationMapper.selectById(id));
    }

    private int code(Callable<?> c) {
        return assertThrows(ServiceException.class, () -> inTenant(c)).getCode();
    }

    @Test
    void lastRoomOnlyOneWinner() throws Exception {
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            long account = 100 + i;
            tasks.add(() -> book(account, "k"));
        }
        List<Object> out = race(tasks);
        assertEquals(1, out.stream().filter(MyReservation.class::isInstance).count(), out.toString());
        assertEquals(11, out.stream().filter(x -> ONLINE_FULL.getCode().equals(x)).count(), out.toString());
        AvailabilityView v = inTenant(() -> online.availability(STORE, LocalDate.of(2026, 12, 24), 4, null));
        assertEquals("FULL", v.getSlots().stream().filter(s -> s.getStartLocal().endsWith("T19:00")).findFirst().orElseThrow().getLevels().get("KTV_MEDIUM"));
        assertEquals("FEW", v.getSlots().stream().filter(s -> s.getStartLocal().endsWith("T22:00")).findFirst().orElseThrow().getLevels().get("KTV_MEDIUM"));
    }

    @Test
    void repeatedClickCreatesOneAndLimitHoldsUnderConcurrency() throws Exception {
        for (long i = 2; i <= 9; i++) {
            rooms.add(room(i));
        }
        List<Object> same = race(Collections.nCopies(8, () -> book(7L, "same")));
        assertEquals(1, same.stream().map(x -> ((MyReservation) x).getId()).distinct().count(), same.toString());
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String key = "other" + i;
            tasks.add(() -> book(7L, key));
        }
        List<Object> more = race(tasks);
        assertEquals(1, more.stream().filter(MyReservation.class::isInstance).count(), "上限 2 个：已有 1 个，再并发 6 个只成功 1 个 " + more);
        assertEquals(5, more.stream().filter(x -> ONLINE_LIMIT.getCode().equals(x)).count());
    }

    @Test
    void depositPaidReleasedAndRefundRules() {
        config.put(SvcConfigKeys.ONLINE_DEPOSIT_REQUIRED, "true");
        MyReservation a = inTenant(() -> book(1L, "a"));
        assertEquals("PENDING", a.getDepositStatus());
        assertEquals(15 * 60L, a.getPayRemainingSeconds());
        assertEquals(ONLINE_FULL.getCode(), code(() -> book(2L, "b")), "等付款时占着房");
        // 金额不符：拒收
        assertEquals(DEPOSIT_CALLBACK_INVALID.getCode(), code(() -> { inStore(() -> { online.onDepositPaid(a.getId(), "MP1", "WECHAT", 1); return 0; }); return 0; }));
        // 到期未付：释放、不算爽约
        now = NOW.plusMinutes(16);
        assertEquals("CANCELLED", inTenant(() -> online.get(1L, a.getId())).getStatus());
        assertEquals("UNPAID", db(a.getId()).getCancelType());
        assertEquals(ONLINE_DEPOSIT_NOT_PAYABLE.getCode(), code(() -> online.requirePayable(1L, a.getId())));
        // 钱晚到、还有房：重新占上；回调重放幂等
        inStore(() -> { online.onDepositPaid(a.getId(), "MP1", "WECHAT", 10000); online.onDepositPaid(a.getId(), "MP1", "WECHAT", 10000); return 0; });
        assertEquals("BOOKED", db(a.getId()).getStatus());
        assertEquals("PAID", db(a.getId()).getDepositStatus());
        // 另一张单又付了一次：拒收（由支付模块退款）
        assertEquals(ONLINE_DEPOSIT_REJECTED.getCode(), code(() -> inStore(() -> { online.onDepositPaid(a.getId(), "MP2", "WECHAT", 10000); return 0; })));
        // 顾客取消：默认退
        assertEquals(RESERVATION_NOT_EXISTS.getCode(), code(() -> online.cancel(2L, a.getId())), "别人的预订当不存在");
        assertEquals("REFUNDED", inTenant(() -> online.cancel(1L, a.getId())).getDepositStatus());
        verify(onlineDepositRefunder).begin(eq("MP1"), anyString());
        verify(onlineDepositRefunder).run("MP1");
        // 取消后又付到账：拒收
        assertEquals(ONLINE_DEPOSIT_REJECTED.getCode(), code(() -> inStore(() -> { online.onDepositPaid(a.getId(), "MP3", "WECHAT", 10000); return 0; })));
    }

    /** 释放后被别人订走的同时钱到了：两边只有一个占到房，付款方要么恢复、要么被拒收退款 */
    @Test
    void latePaymentRacesWithAnotherBooking() throws Exception {
        for (int round = 0; round < 6; round++) {
            now = NOW;
            config.put(SvcConfigKeys.ONLINE_DEPOSIT_REQUIRED, "true");
            long acc = 1000 + round * 10;
            int r = round;
            LocalDateTime slot = SLOT.plusDays(round);
            MyReservation a = inTenant(() -> online.create(new Guest(acc, null, "o"), new CreateCmd(STORE, "KTV_MEDIUM", slot, 2, "", null), "k", () -> true));
            now = NOW.plusMinutes(20);
            inStore(() -> reservationService.releaseOverdue());
            config.put(SvcConfigKeys.ONLINE_DEPOSIT_REQUIRED, "false");
            List<Object> out = race(List.of(
                    () -> inStore(() -> { online.onDepositPaid(a.getId(), "MP" + r, "WECHAT", 10000); return "PAID"; }),
                    () -> online.create(new Guest(acc + 1, null, "o"), new CreateCmd(STORE, "KTV_MEDIUM", slot, 2, "", null), "k", () -> true)));
            boolean revived = "PAID".equals(out.get(0));
            assertNotEquals(revived, out.get(1) instanceof MyReservation, "只有一方占到房 " + out);
            assertEquals(revived ? "BOOKED" : "CANCELLED", db(a.getId()).getStatus());
            if (!revived) {
                assertEquals(ONLINE_DEPOSIT_REJECTED.getCode(), out.get(0));
            }
        }
    }

    /** 顾客取消与付款到账同时发生：要么取消时已收 → 退款，要么已取消 → 拒收退款；绝不出现"已取消、钱收了没退" */
    @Test
    void cancelRacesWithPayment() throws Exception {
        config.put(SvcConfigKeys.ONLINE_DEPOSIT_REQUIRED, "true");
        AtomicInteger refunds = new AtomicInteger();
        doAnswer(i -> refunds.incrementAndGet()).when(onlineDepositRefunder).begin(anyString(), anyString());
        for (int round = 0; round < 8; round++) {
            long acc = 2000 + round;
            MyReservation a = inTenant(() -> book(acc, "k"));
            int before = refunds.get();
            List<Object> out = race(List.of(
                    () -> inStore(() -> { online.onDepositPaid(a.getId(), "MPC" + acc, "WECHAT", 10000); return "PAID"; }),
                    () -> online.cancel(acc, a.getId())));
            ReservationDO after = db(a.getId());
            assertEquals("CANCELLED", after.getStatus(), out.toString());
            if ("PAID".equals(out.get(0))) {
                assertEquals("REFUNDED", after.getDepositStatus());
                assertEquals(before + 1, refunds.get());
            } else {
                assertEquals(ONLINE_DEPOSIT_REJECTED.getCode(), out.get(0));
                assertEquals("NONE", after.getDepositStatus());
                assertEquals(before, refunds.get());
            }
        }
    }

    @Test
    void noShowRulesPayUnavailableAndStoreClosed() {
        for (int i = 0; i < 9; i++) {
            rooms.add(room(20 + i));
        }
        MyReservation a = inTenant(() -> book(5L, "n1"));
        now = LocalDateTime.of(2026, 12, 24, 11, 16); // 19:16 已过保留时间
        inStore(() -> reservationService.releaseOverdue());
        assertEquals("NO_SHOW", db(a.getId()).getStatus());
        now = NOW;
        MyReservation b = inTenant(() -> book(5L, "n2"));
        assertEquals(10000, b.getDepositAmount(), "爽约 1 次后要付定金");
        assertEquals(ONLINE_PAY_UNAVAILABLE.getCode(), code(() -> online.create(new Guest(5L, null, "o"),
                new CreateCmd(STORE, "KTV_MEDIUM", SLOT, 2, "", null), "n3", () -> false)));
        config.put(SvcConfigKeys.ONLINE_NO_SHOW_BLOCK, "1");
        assertEquals(ONLINE_BLOCKED.getCode(), code(() -> book(5L, "n4")));
        config.put(SvcConfigKeys.ONLINE_ENABLED, "false");
        assertEquals(ONLINE_DISABLED.getCode(), code(() -> book(6L, "x")));
        assertTrue(inTenant(() -> online.mine(null)).isEmpty(), "没有账号不能查到任何人的预订");
        assertEquals(2, inTenant(() -> online.mine(5L)).size());
        // 门店停用：24 小时内到店的自动取消
        StoreDO closed = svcContext.store();
        closed.setStatus(1);
        assertEquals(1, inStore(() -> online.cancelWhenStoreClosed()));
        assertEquals("STORE_CLOSED", db(b.getId()).getCancelType());
    }

    @Test
    void occupiedRoomBlocksNearSlotsAndAutoAssignPicksFreeRoom() {
        rooms.add(room(2L));
        RoomOccupancyDO busy = new RoomOccupancyDO();
        busy.setRoomId(1L);
        busy.setActiveRoomId(1L);
        busy.setStartAtUtc(LocalDateTime.of(2026, 12, 24, 10, 0)); // 18:00 开台，预计 21:00 走
        when(roomOccupancyMapper.selectList(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of(busy));
        now = LocalDateTime.of(2026, 12, 24, 10, 15);
        MyReservation a = inTenant(() -> book(1L, "a"));
        assertEquals(ONLINE_FULL.getCode(), code(() -> book(2L, "b")), "另一间正在用，19:00 空不出来");
        assertEquals(1, inStore(() -> reservationService.autoAssign()));
        ReservationDO r = db(a.getId());
        assertEquals(2L, r.getRoomId(), "分到空闲的那间");
        assertTrue(r.getRoomAutoAssigned());
        assertNull(inTenant(() -> online.get(1L, a.getId())).getRoomNo(), "提前分的房号不告诉顾客");
        assertEquals(0, inStore(() -> reservationService.autoAssign()), "已分好的不动");
        // 分到的房被停用：换到刚空出来的那间
        rooms.get(1).setStatus(1);
        when(roomOccupancyMapper.selectList(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of());
        assertEquals(1, inStore(() -> reservationService.autoAssign()));
        assertEquals(1L, db(a.getId()).getRoomId());
    }

}
