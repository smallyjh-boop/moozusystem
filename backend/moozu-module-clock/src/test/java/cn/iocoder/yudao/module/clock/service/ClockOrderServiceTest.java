package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ServiceItemDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockCommissionMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.bill.SessionCloseGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 钟单服务的关键分支（Mock）：结账中不能下钟写账、有未下钟的钟不能结账、排他约束翻译、确认令牌 */
class ClockOrderServiceTest {

    static final long ORDER = 1L;
    static final long SESSION = 10L;
    static final long BILL = 20L;
    static final long TECH = 30L;

    private ClockOrderService service;
    private ClockOrderMapper orderMapper;
    private BillMapper billMapper;
    private BillService billService;
    private ClockCommissionMapper commissionMapper;

    @BeforeEach
    void setUp() {
        orderMapper = mock(ClockOrderMapper.class);
        billMapper = mock(BillMapper.class);
        billService = mock(BillService.class);
        commissionMapper = mock(ClockCommissionMapper.class);
        RoomSessionMapper sessionMapper = mock(RoomSessionMapper.class);
        ClockContext ctx = mock(ClockContext.class);
        TechnicianService technicianService = mock(TechnicianService.class);
        ServiceItemService itemService = mock(ServiceItemService.class);
        MoozuConfigService configService = mock(MoozuConfigService.class);

        ClockOrderDO order = new ClockOrderDO();
        order.setId(ORDER);
        order.setSessionId(SESSION);
        order.setTechnicianId(TECH);
        order.setItemId(5L);
        order.setStatus(ClockOrderDO.IN_SERVICE);
        order.setStartedAtUtc(LocalDateTime.of(2026, 12, 10, 12, 0));
        order.setDurationMinutes(60);
        order.setExtensionUnits(0);
        order.setItemPrice(19800L);
        when(orderMapper.selectById(ORDER)).thenReturn(order);
        RoomSessionDO session = new RoomSessionDO();
        session.setId(SESSION);
        when(sessionMapper.selectById(SESSION)).thenReturn(session);
        BillDO bill = new BillDO();
        bill.setId(BILL);
        when(billMapper.selectBySessionId(SESSION)).thenReturn(bill);
        StoreDO store = new StoreDO();
        store.setCurrency("CNY");
        when(ctx.store()).thenReturn(store);
        when(ctx.nowUtc()).thenReturn(LocalDateTime.of(2026, 12, 10, 13, 0));
        TechnicianDO tech = new TechnicianDO();
        tech.setId(TECH);
        tech.setTechNo("007");
        tech.setLevel("SENIOR");
        TechnicianService.TechnicianView view = new TechnicianService.TechnicianView();
        view.setTechnician(tech);
        when(technicianService.get(TECH)).thenReturn(view);
        when(technicianService.mapByIds(any())).thenReturn(Map.of(TECH, tech));
        when(itemService.get(5L)).thenReturn(new ServiceItemDO());
        when(configService.getBool(ClockConfigKeys.REQUESTED_KEEPS_POSITION)).thenReturn(false);
        when(configService.getInt(anyString())).thenReturn(5);

        service = new ClockOrderService();
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "billMapper", billMapper);
        ReflectionTestUtils.setField(service, "billService", billService);
        ReflectionTestUtils.setField(service, "commissionMapper", commissionMapper);
        ReflectionTestUtils.setField(service, "sessionMapper", sessionMapper);
        ReflectionTestUtils.setField(service, "ctx", ctx);
        ReflectionTestUtils.setField(service, "technicianService", technicianService);
        ReflectionTestUtils.setField(service, "itemService", itemService);
        ReflectionTestUtils.setField(service, "configService", configService);
        ReflectionTestUtils.setField(service, "transactionTemplate",
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    private static int code(Runnable r) {
        try {
            r.run();
        } catch (ServiceException e) {
            return e.getCode();
        }
        return 0;
    }

    @Test
    void finishRejectedWhenBillSettling() {
        // 账单头条件更新失败 = 已进入结账 / 已结清 → 明确错误，不写账单、不改钟单、不算提成
        when(billMapper.lockIfOpen(BILL)).thenReturn(0);
        assertEquals(BILL_SETTLING_CANNOT_FINISH.getCode(), code(() -> service.finish(ORDER, 1L, null)));
        verify(orderMapper, never()).finish(anyLong(), any());
        verify(billService, never()).addItem(anyLong(), anyString(), anyString(), anyInt(), anyLong(), anyString());
        verifyNoInteractions(commissionMapper);
    }

    @Test
    void finishOnlyByOwnTechnician() {
        assertEquals(NOT_MY_ORDER.getCode(), code(() -> service.finish(ORDER, 1L, 999L)));
    }

    @Test
    void finishRequiresStarted() {
        orderMapper.selectById(ORDER).setStatus(ClockOrderDO.DISPATCHED);
        assertEquals(ORDER_STATUS_INVALID.getCode(), code(() -> service.finish(ORDER, 1L, null)));
    }

    @Test
    void settleGuardBlocksUnfinishedClocks() {
        ClockSessionCloseGuard guard = new ClockSessionCloseGuard();
        ReflectionTestUtils.setField(guard, "orderMapper", orderMapper);
        TechnicianService technicianService = mock(TechnicianService.class);
        TechnicianDO tech = new TechnicianDO();
        tech.setTechNo("007");
        when(technicianService.mapByIds(any())).thenReturn(Map.of(TECH, tech));
        ReflectionTestUtils.setField(guard, "technicianService", technicianService);

        when(orderMapper.selectActiveListBySessionIds(List.of(SESSION))).thenReturn(List.of());
        assertDoesNotThrow(() -> guard.beforeClose(List.of(SESSION), SessionCloseGuard.Action.SETTLE));

        ClockOrderDO active = orderMapper.selectById(ORDER);
        active.setItemName("足疗");
        when(orderMapper.selectActiveListBySessionIds(List.of(SESSION))).thenReturn(List.of(active));
        ServiceException e = assertThrows(ServiceException.class,
                () -> guard.beforeClose(List.of(SESSION), SessionCloseGuard.Action.SETTLE));
        assertEquals(CLOCK_UNFINISHED.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("007 号"), e.getMessage());
    }

    @Test
    void exclusionViolationTranslatedToBusinessError() {
        SQLException pg = new SQLException("conflicting key value violates exclusion constraint", "23P01");
        RuntimeException translated = ClockOrderService.translateExclusion(new DataIntegrityViolationException("x", pg));
        assertInstanceOf(ServiceException.class, translated);
        assertEquals(TECHNICIAN_TIME_CONFLICT.getCode(), ((ServiceException) translated).getCode());
        // 其他完整性错误原样抛出
        DataIntegrityViolationException other = new DataIntegrityViolationException("x", new SQLException("fk", "23503"));
        assertSame(other, ClockOrderService.translateExclusion(other));
    }

    @Test
    void confirmTokenIsRandomAndOnlyHashStored() {
        String t1 = ClockOrderService.newToken();
        String t2 = ClockOrderService.newToken();
        assertNotEquals(t1, t2);
        assertEquals(32, t1.length(), "24 字节随机数 base64url");
        assertEquals(64, ClockOrderService.sha256(t1).length());
        assertEquals(ClockOrderService.sha256(t1), ClockOrderService.sha256(t1));
        assertNotEquals(ClockOrderService.sha256(t1), ClockOrderService.sha256(t2));
    }

    @Test
    void replayedConfirmLocatesExtensionByIdempotencyKey() {
        // 网关离线确认的加钟重放：按加钟请求幂等键定位；云端没有这次加钟 → 明确错误（命令标 REJECTED）
        cn.iocoder.yudao.module.clock.dal.mysql.ClockExtensionMapper extensionMapper =
                mock(cn.iocoder.yudao.module.clock.dal.mysql.ClockExtensionMapper.class);
        ReflectionTestUtils.setField(service, "extensionMapper", extensionMapper);
        assertEquals(EXTENSION_NOT_EXISTS.getCode(), code(() -> service.confirmReplayed("ext-gw-1")));
        // 已确认（例如顾客在线时已在云端确认）→ 幂等返回，不重复加钟
        cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO ext = new cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO();
        ext.setId(77L);
        ext.setOrderId(ORDER);
        ext.setUnits(1);
        ext.setMinutes(60);
        ext.setAmount(19800L);
        ext.setStatus(cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO.CONFIRMED);
        when(extensionMapper.selectByIdempotencyKey("ext-gw-2")).thenReturn(ext);
        when(extensionMapper.selectById(77L)).thenReturn(ext);
        ClockOrderService.ConfirmResult r = service.confirmReplayed("ext-gw-2");
        assertEquals(77L, r.extensionId());
        verify(orderMapper, never()).addExtensionUnits(anyLong(), anyInt());
    }

    @Test
    void replayedDispatchRequiresTechnician() {
        assertThrows(IllegalArgumentException.class,
                () -> service.dispatchReplayed(SESSION, 1L, 5L, null, true, "clock-ref"));
    }

}
