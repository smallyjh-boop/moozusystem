package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationAuditDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationAuditMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.roomsvc.service.deposit.DepositPaymentGateway;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.function.Consumer;

import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 手动标记爽约：原因必填、未过保留时间需强制 + 权限、定金按配置没收 / 退回（线上走通道退款）、写审计 */
class ReservationNoShowTest {

    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 12, 0);

    private final ReservationService service = new ReservationService();
    private final ReservationMapper reservationMapper = mock(ReservationMapper.class);
    private final ReservationAuditMapper auditMapper = mock(ReservationAuditMapper.class);
    private final SvcContext svcContext = mock(SvcContext.class);
    private final MoozuConfigService configService = mock(MoozuConfigService.class);
    private final DepositPaymentGateway gateway = mock(DepositPaymentGateway.class);
    private ReservationDO current;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        doAnswer(i -> {
            i.<Consumer<Object>>getArgument(0).accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
        ObjectProvider<DepositPaymentGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        ReflectionTestUtils.setField(service, "reservationMapper", reservationMapper);
        ReflectionTestUtils.setField(service, "reservationAuditMapper", auditMapper);
        ReflectionTestUtils.setField(service, "svcContext", svcContext);
        ReflectionTestUtils.setField(service, "configService", configService);
        ReflectionTestUtils.setField(service, "transactionTemplate", tx);
        ReflectionTestUtils.setField(service, "depositGateways", provider);
        ReflectionTestUtils.setField(service, "roomMapper", mock(RoomMapper.class));
        StoreDO store = new StoreDO();
        store.setTimezone("Asia/Shanghai");
        when(svcContext.store()).thenReturn(store);
        when(svcContext.nowUtc()).thenReturn(NOW);
        current = new ReservationDO();
        current.setId(1L);
        current.setReservationNo("R1");
        current.setStatus(ReservationDO.BOOKED);
        current.setDepositAmount(10000L);
        current.setDepositStatus(ReservationDO.DEPOSIT_PAID);
        current.setDepositMethod("ONLINE");
        current.setDepositPaymentRef("MOCK-1");
        current.setCurrency("CNY");
        current.setBusinessDate(LocalDate.of(2026, 12, 10));
        current.setStartUtc(NOW.minusMinutes(30));
        current.setEndUtc(NOW.plusHours(2));
        current.setHoldUntilUtc(NOW.minusMinutes(15));
        when(reservationMapper.selectById(1L)).thenAnswer(i -> current);
        when(reservationMapper.markNoShow(eq(1L), any(), any(), any(), anyBoolean())).thenReturn(1);
    }

    private int code(Runnable r) {
        return assertThrows(ServiceException.class, r::run).getCode();
    }

    @Test
    void reasonRequiredAndOnlyBooked() {
        assertEquals(RESERVATION_NO_SHOW_REASON_REQUIRED.getCode(), code(() -> service.markNoShow(1L, " ", false, 9L, false)));
        current.setStatus(ReservationDO.ARRIVED);
        assertEquals(RESERVATION_STATUS_INVALID.getCode(), code(() -> service.markNoShow(1L, "没来", false, 9L, true)));
        verifyNoInteractions(auditMapper);
    }

    @Test
    void notDueNeedsForceAndPermission() {
        current.setHoldUntilUtc(NOW.plusMinutes(10));
        assertEquals(RESERVATION_NO_SHOW_NOT_DUE.getCode(), code(() -> service.markNoShow(1L, "电话说不来了", false, 9L, true)));
        assertEquals(RESERVATION_NO_SHOW_FORCE_DENIED.getCode(), code(() -> service.markNoShow(1L, "电话说不来了", true, 9L, false)));
        when(configService.getBool(SvcConfigKeys.RESERVATION_FORFEIT_ON_NO_SHOW)).thenReturn(true);
        service.markNoShow(1L, "电话说不来了", true, 9L, true);
        verify(reservationMapper).markNoShow(eq(1L), eq(NOW), startsWith("经理强制标记爽约"), eq(ReservationDO.DEPOSIT_FORFEITED), eq(true));
        ArgumentCaptor<ReservationAuditDO> a = ArgumentCaptor.forClass(ReservationAuditDO.class);
        verify(auditMapper).insert(a.capture());
        assertTrue(a.getValue().getForced());
        assertEquals(ReservationDO.DEPOSIT_PAID, a.getValue().getDepositStatusBefore());
        assertEquals(ReservationDO.DEPOSIT_FORFEITED, a.getValue().getDepositStatusAfter());
        assertEquals(9L, a.getValue().getOperatorUserId());
        verifyNoInteractions(gateway);
    }

    @Test
    void dueRefundsOnlineDepositWhenConfigSaysNoForfeit() {
        when(configService.getBool(SvcConfigKeys.RESERVATION_FORFEIT_ON_NO_SHOW)).thenReturn(false);
        service.markNoShow(1L, "超时未到", false, 9L, false);
        verify(reservationMapper).markNoShow(eq(1L), eq(NOW), startsWith("手动标记爽约"), eq(ReservationDO.DEPOSIT_REFUNDED), eq(false));
        verify(gateway).refund("MOCK-1", 10000L, "CNY");
        ArgumentCaptor<ReservationAuditDO> a = ArgumentCaptor.forClass(ReservationAuditDO.class);
        verify(auditMapper).insert(a.capture());
        assertFalse(a.getValue().getForced());
    }

    @Test
    void lostRaceReportsLatestStatus() {
        when(reservationMapper.markNoShow(eq(1L), any(), any(), any(), anyBoolean())).thenAnswer(i -> {
            current.setStatus(ReservationDO.ARRIVED); // 同时到店了
            return 0;
        });
        assertEquals(RESERVATION_STATUS_INVALID.getCode(), code(() -> service.markNoShow(1L, "超时未到", false, 9L, false)));
        verifyNoInteractions(auditMapper);
    }

}
