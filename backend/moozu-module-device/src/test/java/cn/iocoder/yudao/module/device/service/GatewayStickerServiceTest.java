package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.service.GatewayStickerService.PrintedState;
import cn.iocoder.yudao.module.device.service.GatewayStickerService.State;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 断网码：能不能印的各种原因、地址与共享向量一致、密钥轮换 / 地址变 / 吊销后判断贴纸失效 */
class GatewayStickerServiceTest {

    private final DeviceMapper mapper = mock(DeviceMapper.class);
    private final DeviceProperties props = new DeviceProperties();
    private final GatewayStickerService service = new GatewayStickerService();

    @BeforeEach
    void setUp() {
        props.setMasterKey(GatewayGuestPassServiceTest.MASTER);
        ReflectionTestUtils.setField(service, "deviceMapper", mapper);
        ReflectionTestUtils.setField(service, "deviceProperties", props);
        TenantContextHolder.setTenantId(101L);
        StoreContextHolder.setStoreId(202L);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private DeviceDO gateway(int version, String url) {
        DeviceDO d = GatewayGuestPassServiceTest.gateway(1, "gw-01", version, LocalDateTime.of(2026, 12, 22, 10, 0));
        d.setGuestBaseUrl(url);
        return d;
    }

    @Test
    void urlMatchesSharedVector() {
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gateway(1, "http://192.168.1.2:8090")));
        GatewayStickerService.Gateway gw = service.current();
        assertEquals(State.READY, gw.state());
        // vectors.json：主密钥 / 101 / 202 / gw-01 / 版本 1 → stickerKeyRoom7
        assertEquals("http://192.168.1.2:8090/guest/#room=7&k=3354594aec2051623c9f", service.stickerUrl(gw, 7L));
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gateway(2, "http://192.168.1.2:8090")));
        assertNotEquals("http://192.168.1.2:8090/guest/#room=7&k=3354594aec2051623c9f",
                service.stickerUrl(service.current(), 7L), "轮换后码变了");
        StoreContextHolder.setStoreId(203L);
        assertNotEquals(service.stickerUrl(gw, 7L), "http://192.168.1.2:8090/guest/#room=7&k=3354594aec2051623c9f");
    }

    @Test
    void reasonsWhenNotPrintable() {
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of());
        when(mapper.selectCount(any())).thenReturn(0L);
        assertEquals(State.NO_GATEWAY, service.current().state());
        when(mapper.selectCount(any())).thenReturn(1L);
        assertEquals(State.REVOKED, service.current().state());
        assertNull(service.stickerUrl(service.current(), 7L));
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gateway(1, null)));
        assertEquals(State.NO_ADDRESS, service.current().state());
        assertNull(service.stickerUrl(service.current(), 7L));
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gateway(1, "http://203.0.113.5:8090")));
        assertEquals(State.NO_ADDRESS, service.current().state(), "公网地址不印");
        props.setMasterKey("");
        assertEquals(State.NOT_CONFIGURED, service.current().state());
    }

    @Test
    void printedStickerState() {
        String url = "http://192.168.1.2:8090";
        when(mapper.selectByCode("gw-01")).thenReturn(gateway(1, url));
        assertEquals(PrintedState.VALID, service.checkPrinted("gw-01", 1, url));
        assertEquals(PrintedState.ADDRESS_CHANGED, service.checkPrinted("gw-01", 1, "http://192.168.1.3:8090"));
        when(mapper.selectByCode("gw-01")).thenReturn(gateway(2, url));
        assertEquals(PrintedState.KEY_CHANGED, service.checkPrinted("gw-01", 1, url));
        when(mapper.selectByCode("gw-01")).thenReturn(gateway(1, null));
        assertEquals(PrintedState.VALID, service.checkPrinted("gw-01", 1, url), "暂时没上报地址不算变");
        DeviceDO revoked = gateway(1, url);
        revoked.setStatus(DeviceDO.STATUS_REVOKED);
        when(mapper.selectByCode("gw-01")).thenReturn(revoked);
        assertEquals(PrintedState.REVOKED, service.checkPrinted("gw-01", 1, url));
        assertEquals(PrintedState.REVOKED, service.checkPrinted("gw-xx", 1, url));
    }

}
