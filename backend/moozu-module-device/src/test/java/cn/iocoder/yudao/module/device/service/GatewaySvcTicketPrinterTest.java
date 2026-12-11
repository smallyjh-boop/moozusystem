package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcTicketDO;
import cn.iocoder.yudao.module.roomsvc.service.SvcOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * G3 出品单经网关打印：没有网关 / 关掉开关不下发；下发给最近在线的网关，带点单幂等键（网关按它 + 档口去重），
 * 异步确认（网关回报后标记已打印），网关轮询时重发未确认的
 */
class GatewaySvcTicketPrinterTest {

    private final DeviceMapper mapper = mock(DeviceMapper.class);
    private final DeviceUplinkService uplink = mock(DeviceUplinkService.class);
    private final SvcOrderService orders = mock(SvcOrderService.class);
    private final DeviceProperties props = new DeviceProperties();
    private final GatewaySvcTicketPrinter printer = new GatewaySvcTicketPrinter();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(printer, "deviceMapper", mapper);
        ReflectionTestUtils.setField(printer, "deviceProperties", props);
        ReflectionTestUtils.setField(printer, "deviceUplinkService", uplink);
        ReflectionTestUtils.setField(printer, "svcOrderService", orders);
    }

    static SvcTicketDO ticket() {
        SvcTicketDO t = new SvcTicketDO();
        t.setId(77L);
        t.setOrderId(5001L);
        t.setStation("BAR");
        t.setContent("包房 V01｜扫码｜单号 5001\n啤酒（单瓶） × 1\n");
        return t;
    }

    static SvcOrderDO order(String key) {
        SvcOrderDO o = new SvcOrderDO();
        o.setId(5001L);
        o.setIdempotencyKey(key);
        return o;
    }

    @Test
    void noGatewayKeepsPending() {
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of());
        assertNull(printer.print(ticket(), order("g:9001:k1")));
        verifyNoInteractions(uplink);
    }

    @Test
    void switchedOff() {
        props.setSvcTicketViaGateway(false);
        assertNull(printer.print(ticket(), order("g:9001:k1")));
        verifyNoInteractions(mapper, uplink);
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendsToLatestGatewayWithOrderKey() {
        DeviceDO old = GatewayGuestPassServiceTest.gateway(1, "gw-old", 1, LocalDateTime.of(2026, 1, 1, 0, 0));
        DeviceDO recent = GatewayGuestPassServiceTest.gateway(2, "gw-new", 1, LocalDateTime.of(2026, 6, 1, 0, 0));
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(old, recent));
        assertNull(printer.print(ticket(), order("g:9001:k1")), "异步确认：先保持待出品");
        verify(orders).markTicketDispatched(77L, "svct-77");
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(uplink).sendEvent(eq(recent), eq("svct-77"), eq("svc.ticket"), payload.capture());
        Map<String, Object> p = (Map<String, Object>) payload.getValue();
        assertEquals("g:9001:k1", p.get("orderKey"));
        assertEquals("BAR", p.get("station"));
        assertEquals("5001", p.get("orderId"));
        assertEquals(List.of("包房 V01｜扫码｜单号 5001", "啤酒（单瓶） × 1"), p.get("lines"));
    }

    @Test
    void orderWithoutKeyUsesOrderId() {
        assertEquals("order:5001", GatewaySvcTicketPrinter.orderKey(ticket(), order(null)));
        assertEquals("order:5001", GatewaySvcTicketPrinter.orderKey(ticket(), null));
    }


    static DeviceUplinkEvent done(String msgId, String status) {
        return new DeviceUplinkEvent(1L, 2L, 3L, "gw-new", "GATEWAY", "done-" + msgId, "svc.ticket.done",
                Map.of("msgId", msgId, "status", status));
    }

    @Test
    void gatewayAckConfirms() {
        printer.onDeviceUplink(done("svct-77", "PRINTED"));
        verify(orders).confirmTicketPrinted(77L, "svct-77");
        printer.onDeviceUplink(done("svct-78", "DUPLICATE"));
        verify(orders).confirmTicketPrinted(78L, "svct-78");
        printer.onDeviceUplink(done("svct-79", "NO_PRINTER"));
        verify(orders).markTicketDispatched(79L, "gw-no-printer");
        printer.onDeviceUplink(done("svct-80", "FAILED"));
        printer.onDeviceUplink(done("other-1", "PRINTED"));
        printer.onDeviceUplink(new DeviceUplinkEvent(1L, 2L, 3L, "p", "PRINTER", "m", "printer.done", Map.of("msgId", "svct-81")));
        verifyNoMoreInteractions(orders);
    }

    @Test
    void resendUnconfirmedOnPollThrottled() {
        DeviceDO gw = GatewayGuestPassServiceTest.gateway(2, "gw-new", 1, null);
        when(orders.listUnconfirmedTickets("svct-", props.getResendAfterMs(), props.getEventTtlMs())).thenReturn(List.of(ticket()));
        when(orders.get(5001L)).thenReturn(order("g:9001:k1"));
        printer.onDevicePolled(new DevicePolledEvent(gw));
        printer.onDevicePolled(new DevicePolledEvent(gw));
        verify(uplink, times(1)).sendEvent(eq(gw), eq("svct-77"), eq("svc.ticket"), argThat(p ->
                "g:9001:k1".equals(((Map<?, ?>) p).get("orderKey"))));
        // 不是网关的设备不处理
        DeviceDO relay = GatewayGuestPassServiceTest.gateway(3, "relay", 1, null);
        relay.setDeviceType("RELAY");
        printer.onDevicePolled(new DevicePolledEvent(relay));
        verify(orders, times(1)).listUnconfirmedTickets(anyString(), anyLong(), anyLong());
    }

}
