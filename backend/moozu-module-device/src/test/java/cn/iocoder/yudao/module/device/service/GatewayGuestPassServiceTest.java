package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.GuestOfflinePassCrypto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** 断网点单凭证签发：没有网关 / 没配主密钥为空；内容字段正确；用网关设备密钥（同 Go 端）验得过；多台取最近在线 */
class GatewayGuestPassServiceTest {

    static final String MASTER = "master-key-for-test";

    private final DeviceMapper mapper = mock(DeviceMapper.class);
    private final DeviceProperties props = new DeviceProperties();
    private final GatewayGuestPassService service = new GatewayGuestPassService();

    @BeforeEach
    void setUp() {
        props.setMasterKey(MASTER);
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

    static DeviceDO gateway(long id, String code, int version, LocalDateTime lastSeen) {
        DeviceDO d = new DeviceDO();
        d.setId(id);
        d.setDeviceCode(code);
        d.setDeviceType("GATEWAY");
        d.setStatus(DeviceDO.STATUS_ACTIVE);
        d.setSecretVersion(version);
        d.setLastSeenAtUtc(lastSeen);
        return d;
    }

    @Test
    void noGatewayReturnsNull() {
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of());
        assertNull(service.issue(1L, 2L, 1_700_000_000_000L));
    }

    @Test
    void noMasterKeyReturnsNull() {
        props.setMasterKey("");
        when(mapper.selectActiveByType(anyString())).thenReturn(List.of(gateway(1, "gw-01", 1, null)));
        assertNull(service.issue(1L, 2L, 1_700_000_000_000L));
        verifyNoInteractions(mapper);
    }

    @Test
    void contentAndGatewaySecret() {
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gateway(1, "gw-01", 3, null)));
        String pass = service.issue(7L, 5L, 1_700_000_000_000L);
        assertNotNull(pass);
        // 网关本地持有的设备密钥（注册 / 轮换时返回的那个，含密钥版本）
        String gwSecret = DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "gw-01", 3);
        GuestOfflinePassCrypto.Pass p = GuestOfflinePassCrypto.verify(gwSecret, pass);
        assertEquals(new GuestOfflinePassCrypto.Pass(101L, 202L, "gw-01", 5L, 7L, 1_700_000_000_000L), p);
        assertNull(GuestOfflinePassCrypto.verify(DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "gw-01", 2), pass),
                "轮换前的旧密钥验不过");
        assertNull(GuestOfflinePassCrypto.verify(DeviceCrypto.deriveSecret(MASTER, 101L, 203L, "gw-01", 3), pass),
                "别的门店同编号网关验不过");
        assertNull(GuestOfflinePassCrypto.verify(MASTER, pass), "不是用主密钥直接签");
    }

    @Test
    void picksMostRecentlySeenGateway() {
        LocalDateTime t = LocalDateTime.of(2026, 12, 11, 10, 0);
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gateway(1, "gw-old", 1, t.minusDays(3)),
                gateway(2, "gw-new", 1, t), gateway(3, "gw-never", 1, null)));
        String pass = service.issue(7L, 5L, 1L);
        assertEquals("gw-new", GuestOfflinePassCrypto.verify(DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "gw-new", 1),
                pass).gatewayCode());
    }

    @Test
    void gatewayUrlOnlyPrivateAndOnlyFromSigningGateway() {
        LocalDateTime t = LocalDateTime.of(2026, 12, 11, 10, 0);
        DeviceDO older = gateway(1, "gw-old", 1, t.minusMinutes(5));
        older.setGuestBaseUrl("http://192.168.1.9:8090");
        DeviceDO latest = gateway(2, "gw-new", 1, t);
        latest.setGuestBaseUrl("http://192.168.1.2:8090");
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(older, latest));
        GatewayGuestPassService.Issued r = service.issueForSession(7L, 5L, 1L);
        assertEquals("http://192.168.1.2:8090", r.gatewayUrl(), "只给签凭证的那台（最近在线）网关的地址");
        latest.setGuestBaseUrl("http://203.0.113.5:8090");
        assertNull(service.issueForSession(7L, 5L, 1L).gatewayUrl(), "库里的旧值不是私网地址也不下发");
        latest.setGuestBaseUrl(null);
        assertNull(service.issueForSession(7L, 5L, 1L).gatewayUrl(), "签凭证的网关没上报地址：不拿别的网关的地址顶替");
        assertNotNull(service.issueForSession(7L, 5L, 1L).pass());
    }

    @Test
    void roomPassContentAndTtl() {
        props.setGuestRoomPassTtlMinutes(240);
        DeviceDO gw = gateway(1, "gw-01", 2, null);
        gw.setGuestBaseUrl("http://10.0.0.8:8090");
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gw));
        GatewayGuestPassService.Issued r = service.issueRoomPass(7L, 1_700_000_000_000L);
        GuestOfflinePassCrypto.RoomPass p = GuestOfflinePassCrypto.verifyRoom(
                DeviceCrypto.deriveSecret(MASTER, 101L, 202L, "gw-01", 2), r.pass());
        assertEquals(new GuestOfflinePassCrypto.RoomPass(101L, 202L, "gw-01", 7L, 1_700_000_000_000L + 240 * 60_000L,
                1_700_000_000_000L), p);
        assertEquals("http://10.0.0.8:8090", r.gatewayUrl());
        assertEquals(p.expiresAtMs(), r.expiresAtMs());
        when(mapper.selectActiveByType("GATEWAY")).thenReturn(List.of());
        assertNull(service.issueRoomPass(7L, 1L), "没有网关不签");
    }

}
