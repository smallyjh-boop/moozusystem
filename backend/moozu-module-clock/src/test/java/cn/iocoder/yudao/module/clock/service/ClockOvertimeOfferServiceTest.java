package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockExtensionMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.EXTENSION_NOT_EXISTS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 超时转加钟（E4）：只在开启时、超过容差后邀请一次；一律待顾客确认；顾客凭会话令牌只能确认本会话的超时邀请 */
class ClockOvertimeOfferServiceTest {

    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 13, 10);

    private ClockOvertimeOfferService service;
    private ClockOrderMapper orderMapper;
    private ClockExtensionMapper extensionMapper;
    private ClockOrderService clockOrderService;
    private MoozuConfigService configService;
    private ApplicationEventPublisher publisher;
    private ClockOrderDO order;

    @BeforeEach
    void setUp() {
        orderMapper = mock(ClockOrderMapper.class);
        extensionMapper = mock(ClockExtensionMapper.class);
        clockOrderService = mock(ClockOrderService.class);
        configService = mock(MoozuConfigService.class);
        publisher = mock(ApplicationEventPublisher.class);
        ClockContext ctx = mock(ClockContext.class);
        when(ctx.nowUtc()).thenReturn(NOW);
        when(configService.getInt(ClockConfigKeys.OVERTIME_GRACE_MINUTES)).thenReturn(5);
        when(configService.getInt(ClockConfigKeys.EXTENSION_CONFIRM_TTL_MINUTES)).thenReturn(10);

        order = new ClockOrderDO();
        order.setId(1L);
        order.setSessionId(10L);
        order.setStatus(ClockOrderDO.IN_SERVICE);
        order.setDurationMinutes(60);
        order.setItemPrice(19800L);
        order.setExtensionUnits(0);
        order.setPlannedEndAtUtc(NOW.minusMinutes(6)); // 超过容差 5 分钟
        when(orderMapper.selectInServiceEndedBefore(any())).thenReturn(List.of(order));
        when(orderMapper.selectById(1L)).thenReturn(order);

        service = new ClockOvertimeOfferService();
        ReflectionTestUtils.setField(service, "orderMapper", orderMapper);
        ReflectionTestUtils.setField(service, "extensionMapper", extensionMapper);
        ReflectionTestUtils.setField(service, "clockOrderService", clockOrderService);
        ReflectionTestUtils.setField(service, "auditWriter", mock(ClockAuditWriter.class));
        ReflectionTestUtils.setField(service, "ctx", ctx);
        ReflectionTestUtils.setField(service, "configService", configService);
        ReflectionTestUtils.setField(service, "applicationEventPublisher", publisher);
        ReflectionTestUtils.setField(service, "transactionTemplate",
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    private List<ClockOvertimeOfferService.Offer> scan() {
        return TenantUtils.execute(1L, () -> StoreUtils.execute(2L, service::scanCurrentStore));
    }

    @Test
    void disabledByDefault() {
        when(configService.getBool(ClockConfigKeys.OVERTIME_OFFER_EXTENSION)).thenReturn(false);
        assertTrue(scan().isEmpty());
        verify(extensionMapper, never()).insert(any(ClockExtensionDO.class));
    }

    @Test
    void offersOnePendingExtensionAndPublishesToken() {
        when(configService.getBool(ClockConfigKeys.OVERTIME_OFFER_EXTENSION)).thenReturn(true);
        List<ClockOvertimeOfferService.Offer> offers = scan();
        assertEquals(1, offers.size());
        verify(extensionMapper).insert(argThat((ClockExtensionDO x) -> ClockExtensionDO.PENDING.equals(x.getStatus())
                && x.getUnits() == 1 && x.getAmount() == 19800L && "overtime:1:0".equals(x.getIdempotencyKey())
                && x.getExpiresAtUtc().equals(NOW.plusMinutes(10)) && x.getTokenHash().length() == 64));
        verify(publisher).publishEvent(argThat((Object e) -> e instanceof ClockOvertimeOfferedEvent ev
                && ev.orderId() == 1L && ev.sessionId() == 10L && ev.token() != null && ev.tenantId() == 1L && ev.storeId() == 2L));
        // 不走"免确认直接生效"：从不调用确认
        verify(clockOrderService, never()).confirmInStore(any(), any(), any());
    }

    @Test
    void withinGraceOrAlreadyOfferedOrPendingIsSkipped() {
        when(configService.getBool(ClockConfigKeys.OVERTIME_OFFER_EXTENSION)).thenReturn(true);
        order.setPlannedEndAtUtc(NOW.minusMinutes(5)); // 正好在容差内
        assertTrue(scan().isEmpty());
        order.setPlannedEndAtUtc(NOW.minusMinutes(30));
        when(extensionMapper.selectByIdempotencyKey("overtime:1:0")).thenReturn(new ClockExtensionDO());
        assertTrue(scan().isEmpty(), "同一超时区间只邀请一次");
        when(extensionMapper.selectByIdempotencyKey("overtime:1:0")).thenReturn(null);
        ClockExtensionDO pending = new ClockExtensionDO();
        pending.setExpiresAtUtc(NOW.plusMinutes(3));
        when(extensionMapper.selectPendingListByOrderId(1L)).thenReturn(List.of(pending));
        assertTrue(scan().isEmpty(), "已有待确认的加钟");
        when(extensionMapper.selectPendingListByOrderId(1L)).thenReturn(List.of());
        doThrow(new DuplicateKeyException("dup")).when(extensionMapper).insert(any(ClockExtensionDO.class));
        assertTrue(scan().isEmpty(), "并发扫描撞唯一键");
        verify(publisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void customerConfirmsOnlyOvertimeOfferOfOwnSession() {
        ClockExtensionDO staff = new ClockExtensionDO();
        staff.setId(5L);
        staff.setOrderId(1L);
        staff.setIdempotencyKey("ext-abc");
        when(extensionMapper.selectById(5L)).thenReturn(staff);
        ClockExtensionDO offer = new ClockExtensionDO();
        offer.setId(6L);
        offer.setOrderId(1L);
        offer.setIdempotencyKey("overtime:1:0");
        when(extensionMapper.selectById(6L)).thenReturn(offer);

        assertEquals(EXTENSION_NOT_EXISTS.getCode(), code(() -> service.confirmByRoom(5L, List.of(10L))), "技师发起的普通加钟须扫码");
        assertEquals(EXTENSION_NOT_EXISTS.getCode(), code(() -> service.confirmByRoom(6L, List.of(11L))), "别的会话");
        assertEquals(EXTENSION_NOT_EXISTS.getCode(), code(() -> service.confirmByRoom(99L, List.of(10L))), "不存在");
        service.confirmByRoom(6L, List.of(10L));
        verify(clockOrderService).confirmInStore(6L, ClockExtensionDO.CHANNEL_ROOM, null);
    }

    private static Integer code(Runnable r) {
        try {
            r.run();
        } catch (ServiceException e) {
            return e.getCode();
        }
        return 0;
    }

}
