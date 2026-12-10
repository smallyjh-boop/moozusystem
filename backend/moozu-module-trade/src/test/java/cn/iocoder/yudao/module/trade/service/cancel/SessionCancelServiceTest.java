package cn.iocoder.yudao.module.trade.service.cancel;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import cn.iocoder.yudao.module.trade.event.RoomSessionEventPublisher;
import cn.iocoder.yudao.module.trade.framework.TradeConfigKeys;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 误开台取消：宽限期、明细判断（冲销后为 0 视为无）、授权、原因、状态、幂等 */
class SessionCancelServiceTest {

    private static final long SESSION = 1L;
    private static final long BILL = 2L;
    private static final long ROOM = 3L;

    private RoomSessionMapper sessionMapper;
    private RoomOccupancyMapper occupancyMapper;
    private BillMapper billMapper;
    private BillItemMapper itemMapper;
    private SessionCancelAuditMapper auditMapper;
    private MoozuConfigService moozuConfigService;
    private TradeClock clock;
    private RoomSessionEventPublisher eventPublisher;
    private SessionCancelService service;
    private final List<BillItemDO> items = new ArrayList<>();
    private RoomSessionDO session;

    @BeforeEach
    void setUp() {
        sessionMapper = mock(RoomSessionMapper.class);
        occupancyMapper = mock(RoomOccupancyMapper.class);
        billMapper = mock(BillMapper.class);
        itemMapper = mock(BillItemMapper.class);
        auditMapper = mock(SessionCancelAuditMapper.class);
        moozuConfigService = mock(MoozuConfigService.class);
        clock = new TradeClock();
        eventPublisher = mock(RoomSessionEventPublisher.class);

        session = new RoomSessionDO();
        session.setId(SESSION);
        session.setStatus("OPEN");
        session.setBusinessDate(LocalDate.of(2026, 12, 10));
        session.setOpenedAtUtc(LocalDateTime.ofInstant(clock.now(), ZoneOffset.UTC));
        when(sessionMapper.selectById(SESSION)).thenReturn(session);
        when(sessionMapper.markCancelled(eq(SESSION), any())).thenReturn(1);
        when(sessionMapper.selectListByMergedInto(SESSION)).thenReturn(List.of());
        BillDO bill = new BillDO();
        bill.setId(BILL);
        bill.setSessionId(SESSION);
        when(billMapper.selectBySessionId(SESSION)).thenReturn(bill);
        when(billMapper.markCancelled(BILL)).thenReturn(1);
        when(itemMapper.selectListByBillIds(List.of(BILL))).thenReturn(items);
        RoomOccupancyDO occ = new RoomOccupancyDO();
        occ.setRoomId(ROOM);
        when(occupancyMapper.selectActiveBySession(SESSION)).thenReturn(occ);
        when(moozuConfigService.getInt(TradeConfigKeys.CANCEL_GRACE_MINUTES)).thenReturn(5);

        service = new SessionCancelService();
        ReflectionTestUtils.setField(service, "sessionMapper", sessionMapper);
        ReflectionTestUtils.setField(service, "occupancyMapper", occupancyMapper);
        ReflectionTestUtils.setField(service, "billMapper", billMapper);
        ReflectionTestUtils.setField(service, "itemMapper", itemMapper);
        ReflectionTestUtils.setField(service, "auditMapper", auditMapper);
        ReflectionTestUtils.setField(service, "moozuConfigService", moozuConfigService);
        ReflectionTestUtils.setField(service, "clock", clock);
        ReflectionTestUtils.setField(service, "eventPublisher", eventPublisher);
        ReflectionTestUtils.setField(service, "transactionTemplate",
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    private static BillItemDO item(long id, String type, Long reverses) {
        BillItemDO i = new BillItemDO();
        i.setId(id);
        i.setItemType(type);
        i.setReversesItemId(reverses);
        return i;
    }

    private static int code(Runnable r) {
        return assertThrows(ServiceException.class, r::run).getCode();
    }

    @Test
    void decisionRules() {
        assertFalse(SessionCancelService.needsOverride(Duration.ofMinutes(5), 5, false), "恰好 N 分钟仍在宽限内");
        assertTrue(SessionCancelService.needsOverride(Duration.ofMinutes(5).plusSeconds(1), 5, false));
        assertTrue(SessionCancelService.needsOverride(Duration.ZERO, 5, true), "有明细即需授权");
        assertTrue(SessionCancelService.needsOverride(Duration.ofSeconds(1), 0, false), "宽限配置为 0：一律需授权");

        assertFalse(SessionCancelService.hasEffectiveItems(List.of()));
        assertTrue(SessionCancelService.hasEffectiveItems(List.of(item(1, "PRODUCT", null))));
        assertFalse(SessionCancelService.hasEffectiveItems(List.of(item(1, "PRODUCT", null), item(2, "VOID", 1L))),
                "全部冲销视为无明细");
        assertTrue(SessionCancelService.hasEffectiveItems(List.of(item(1, "PRODUCT", null), item(2, "VOID", 1L),
                item(3, "SERVICE", null))));
        assertTrue(SessionCancelService.hasEffectiveItems(List.of(item(1, "ADJUST", null))));
    }

    @Test
    void directCancelWithinGraceWithoutItems() {
        SessionCancelAuditDO audit = service.cancel(SESSION, null, "k1", 100L, false);
        assertFalse(audit.getOverridden());
        assertFalse(audit.getHadItems());
        assertNull(audit.getAuthorizerUserId());
        assertEquals(100L, audit.getOperatorUserId());
        assertEquals(ROOM, audit.getRoomId());
        assertEquals(LocalDate.of(2026, 12, 10), audit.getBusinessDate());
        assertEquals(5, audit.getGraceMinutes());
        verify(billMapper).markCancelled(BILL);
        verify(sessionMapper).markCancelled(eq(SESSION), any());
        verify(occupancyMapper).closeAllActive(eq(List.of(SESSION)), any());
        // 取消后发布"包房释放"事件（设备模块据此给继电器断电）
        verify(eventPublisher).publish(eq(RoomSessionEvent.Type.CANCELLED), eq(SESSION), eq(List.of()),
                eq(List.of(ROOM)), any());
        verify(auditMapper).insert(audit);
    }

    @Test
    void voidedItemsCountAsNone() {
        items.add(item(1, "PRODUCT", null));
        items.add(item(2, "VOID", 1L));
        assertFalse(service.cancel(SESSION, null, "k1", 100L, false).getOverridden());
    }

    @Test
    void itemsRequireOverride() {
        items.add(item(1, "PRODUCT", null));
        assertEquals(SESSION_CANCEL_NEED_AUTH.getCode(), code(() -> service.cancel(SESSION, "误点", "k1", 100L, false)));
        verify(auditMapper, never()).insert(any(SessionCancelAuditDO.class));
        verify(sessionMapper, never()).markCancelled(anyLong(), any());

        assertEquals(SESSION_CANCEL_REASON_REQUIRED.getCode(), code(() -> service.cancel(SESSION, " ", "k1", 200L, true)));
        SessionCancelAuditDO audit = service.cancel(SESSION, " 客人点错房 ", "k1", 200L, true);
        assertTrue(audit.getOverridden());
        assertTrue(audit.getHadItems());
        assertEquals(200L, audit.getAuthorizerUserId());
        assertEquals("客人点错房", audit.getReason());
    }

    @Test
    void overGraceRequiresOverride() {
        clock.advance(Duration.ofMinutes(6));
        try {
            assertEquals(SESSION_CANCEL_NEED_AUTH.getCode(), code(() -> service.cancel(SESSION, "x", "k1", 100L, false)));
            SessionCancelAuditDO audit = service.cancel(SESSION, "开错台", "k1", 200L, true);
            assertTrue(audit.getOverridden());
            assertFalse(audit.getHadItems());
            assertTrue(audit.getOpenSeconds() >= 360);
        } finally {
            clock.reset();
        }
    }

    @Test
    void storeOverrideOfGraceIsUsed() {
        when(moozuConfigService.getInt(TradeConfigKeys.CANCEL_GRACE_MINUTES)).thenReturn(30);
        clock.advance(Duration.ofMinutes(20));
        try {
            assertFalse(service.cancel(SESSION, null, "k1", 100L, false).getOverridden());
        } finally {
            clock.reset();
        }
    }

    @Test
    void onlyOpenSessionsCanBeCancelled() {
        session.setStatus("SETTLING");
        assertEquals(SESSION_NOT_OPEN.getCode(), code(() -> service.cancel(SESSION, "x", "k1", 100L, true)));
        session.setStatus("OPEN");
        // 并发：读到 OPEN 后账单已被结账锁定
        when(billMapper.markCancelled(BILL)).thenReturn(0);
        assertEquals(SESSION_NOT_OPEN.getCode(), code(() -> service.cancel(SESSION, "x", "k1", 100L, true)));
        when(billMapper.markCancelled(BILL)).thenReturn(1);
        when(sessionMapper.selectListByMergedInto(SESSION)).thenReturn(List.of(new RoomSessionDO()));
        assertEquals(SESSION_CANCEL_HAS_MERGED.getCode(), code(() -> service.cancel(SESSION, "x", "k1", 100L, true)));
        assertEquals(SESSION_NOT_EXISTS.getCode(), code(() -> service.cancel(99L, "x", "k1", 100L, true)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void closeGuardBlocksCancel() {
        // 扩展点（如钟房"有未下钟的技师"）抛异常 → 取消中止，不写审计
        cn.iocoder.yudao.module.trade.service.bill.SessionCloseGuard guard = (ids, action) -> {
            assertEquals(List.of(SESSION), ids);
            assertEquals(cn.iocoder.yudao.module.trade.service.bill.SessionCloseGuard.Action.CANCEL, action);
            throw new ServiceException(1_103_002_006, "有未下钟的技师");
        };
        org.springframework.beans.factory.ObjectProvider<cn.iocoder.yudao.module.trade.service.bill.SessionCloseGuard> provider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.orderedStream()).thenAnswer(inv -> java.util.stream.Stream.of(guard));
        ReflectionTestUtils.setField(service, "closeGuards", provider);
        assertEquals(1_103_002_006, code(() -> service.cancel(SESSION, null, "k1", 100L, true)));
        verify(auditMapper, never()).insert(any(SessionCancelAuditDO.class));
    }

    @Test
    void idempotentReplay() {
        SessionCancelAuditDO existing = new SessionCancelAuditDO();
        when(auditMapper.selectByIdempotencyKey("k1")).thenReturn(existing);
        assertSame(existing, service.cancel(SESSION, null, "k1", 100L, false));
        verify(billMapper, never()).markCancelled(anyLong());
    }
}
