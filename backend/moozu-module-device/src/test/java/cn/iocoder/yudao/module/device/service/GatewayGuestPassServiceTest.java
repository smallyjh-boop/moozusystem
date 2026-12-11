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

}
