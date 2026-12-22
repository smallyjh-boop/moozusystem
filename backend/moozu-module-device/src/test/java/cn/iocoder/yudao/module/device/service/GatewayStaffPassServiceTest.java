package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.mysql.TechnicianMapper;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.StaffOfflinePassCrypto;
import cn.iocoder.yudao.module.platform.service.impersonation.ImpersonationService;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreStaffMapper;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** 员工断网凭证签发：按真实权限、只签当前门店与本人；停用 / 代登录 / 跨租户 / 无权限 / 无网关不签 */
class GatewayStaffPassServiceTest {

    static final String MASTER = "master-key-for-test";
    static final long NOW = 1_700_000_000_000L;

    private final DeviceMapper deviceMapper = mock(DeviceMapper.class);
    private final PermissionApi permissionApi = mock(PermissionApi.class);
    private final AdminUserApi adminUserApi = mock(AdminUserApi.class);
    private final TechnicianMapper technicianMapper = mock(TechnicianMapper.class);
    private final StoreStaffMapper staffMapper = mock(StoreStaffMapper.class);
    private final DeviceProperties props = new DeviceProperties();
    private final GatewayStaffPassService service = new GatewayStaffPassService();
    private final DeviceDO gateway = GatewayGuestPassServiceTest.gateway(1, "gw-01", 3, null);
    private final AdminUserRespDTO account = new AdminUserRespDTO();
    private final LoginUser login = new LoginUser().setId(7L).setUserType(UserTypeEnum.ADMIN.getValue()).setTenantId(101L);

    @BeforeEach
    void setUp() {
        props.setMasterKey(MASTER);
        ReflectionTestUtils.setField(service, "deviceMapper", deviceMapper);
        ReflectionTestUtils.setField(service, "deviceProperties", props);
        ReflectionTestUtils.setField(service, "permissionApi", permissionApi);
        ReflectionTestUtils.setField(service, "adminUserApi", adminUserApi);
        ReflectionTestUtils.setField(service, "staffPassTechnicianMapper", technicianMapper);
        ReflectionTestUtils.setField(service, "staffPassStoreStaffMapper", staffMapper);
        gateway.setGuestBaseUrl("http://192.168.1.2:8090");
        when(deviceMapper.selectActiveByType("GATEWAY")).thenReturn(List.of(gateway));
        account.setId(7L).setNickname("前台小王").setStatus(0);
        when(adminUserApi.getUser(7L)).thenReturn(account);
        TenantContextHolder.setTenantId(101L);
        StoreContextHolder.setStoreId(202L);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private void grant(String... permissions) {
        Set<String> set = Set.of(permissions);
        when(permissionApi.hasAnyPermissions(eq(7L), any(String[].class))).thenAnswer(i -> set.contains((String) i.getArgument(1)));
    }

    private String secret(long store) {
        return DeviceCrypto.deriveSecret(MASTER, 101L, store, "gw-01", 3);
    }

    @Test
    void mapsRealPermissions() {
        grant("trade:session:operate", "trade:bill:settle", "service:order:place", "store:room:query");
        GatewayStaffPassService.Issued r = service.issue(login, "https://admin.example.com", NOW);
        StaffOfflinePassCrypto.Pass p = StaffOfflinePassCrypto.verify(secret(202L), r.pass());
        assertEquals(new StaffOfflinePassCrypto.Pass(101L, 202L, "gw-01", 7L, 0L, List.of("open", "settle", "order"), NOW,
                NOW + 12 * 3600_000L, "前台小王", "https://admin.example.com"), p);
        assertEquals(StaffOfflinePassCrypto.key(secret(202L), r.pass()), r.key());
        assertEquals("http://192.168.1.2:8090", r.gatewayUrl());
        assertNull(r.technicianId());
        assertFalse(r.pass().contains(r.key()));
    }

    @Test
    void everyPermissionCodeMapsToOneRealPermission() {
        for (var e : GatewayStaffPassService.PERMISSIONS.entrySet()) {
            grant(e.getValue());
            TechnicianDO t = new TechnicianDO();
            t.setId(9L);
            t.setStatus(0);
            when(technicianMapper.selectByUserId(7L)).thenReturn(t);
            assertEquals(List.of(e.getKey()), service.issue(login, null, NOW).perms(), e.getValue());
        }
    }

    @Test
    void passOnlyForCurrentStore() {
        grant("trade:session:operate");
        StoreContextHolder.setStoreId(303L);
        String pass = service.issue(login, null, NOW).pass();
        assertNull(StaffOfflinePassCrypto.verify(secret(202L), pass), "别的门店（同编号网关）验不过");
        assertEquals(303L, StaffOfflinePassCrypto.verify(secret(303L), pass).storeId());
    }

    @Test
    void technicianNeedsEnabledProfile() {
        grant("clock:tech:self");
        assertNull(service.issue(login, null, NOW), "有技师权限但没有技师档案：没有可用权限，不签");
        TechnicianDO tech = new TechnicianDO();
        tech.setId(9L);
        tech.setStatus(1);
        when(technicianMapper.selectByUserId(7L)).thenReturn(tech);
        assertNull(service.issue(login, null, NOW), "技师档案停用不签");
        tech.setStatus(0);
        GatewayStaffPassService.Issued r = service.issue(login, null, NOW);
        assertEquals(List.of("tech"), r.perms());
        assertEquals(9L, r.technicianId());
        assertEquals(9L, StaffOfflinePassCrypto.verify(secret(202L), r.pass()).technicianId());
    }

    @Test
    void refusesDisabledImpersonatedCrossTenantAndPowerless() {
        grant();
        assertNull(service.issue(login, null, NOW), "没有任何断网可用的权限");
        grant("trade:session:operate");
        assertNotNull(service.issue(login, null, NOW));
        account.setStatus(1);
        assertNull(service.issue(login, null, NOW), "账号已停用（令牌还没过期）");
        account.setStatus(0);
        when(adminUserApi.getUser(7L)).thenReturn(null);
        assertNull(service.issue(login, null, NOW), "账号已删除");
        when(adminUserApi.getUser(7L)).thenReturn(account);
        login.setScopes(List.of(ImpersonationService.SCOPE_PREFIX + "5"));
        assertNull(service.issue(login, null, NOW), "代登录不签");
        login.setScopes(null);
        login.setVisitTenantId(102L);
        assertNull(service.issue(login, null, NOW), "跨租户访问不签");
        login.setVisitTenantId(null);
        login.setUserType(UserTypeEnum.MEMBER.getValue());
        assertNull(service.issue(login, null, NOW), "会员账号不签");
        assertNull(service.issue(null, null, NOW));
    }

    @Test
    void noGatewayOrNoLanAddress() {
        grant("trade:session:operate");
        gateway.setGuestBaseUrl("http://203.0.113.5:8090");
        assertNull(service.issue(login, null, NOW), "不是私网地址");
        gateway.setGuestBaseUrl(null);
        assertNull(service.issue(login, null, NOW), "网关没上报地址");
        when(deviceMapper.selectActiveByType("GATEWAY")).thenReturn(List.of());
        assertNull(service.issue(login, null, NOW), "没有网关");
        props.setMasterKey("");
        assertNull(service.issue(login, null, NOW), "没配设备主密钥");
    }

    @Test
    void expiryCappedByEmploymentEnd() {
        grant("trade:session:operate");
        StoreStaffDO staff = new StoreStaffDO();
        staff.setValidTo(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(NOW + 60_000), ZoneId.systemDefault()));
        when(staffMapper.selectByUserId(7L)).thenReturn(staff);
        assertEquals(NOW + 60_000, service.issue(login, null, NOW).expiresAtMs());
    }

    @Test
    void returnOriginOnlySafeSchemes() {
        assertEquals("https://admin.example.com:8443", GatewayStaffPassService.normalizeOrigin("https://Admin.example.com:8443"));
        assertEquals("http://192.168.1.10:48098", GatewayStaffPassService.normalizeOrigin("http://192.168.1.10:48098"));
        assertEquals("http://localhost:48097", GatewayStaffPassService.normalizeOrigin("http://localhost:48097"));
        for (String bad : new String[]{null, "", "http://evil.example.com", "javascript:alert(1)", "https://a.com/path",
                "https://a.com@b.com", "https://a.com|x", "file://x"}) {
            assertEquals("", GatewayStaffPassService.normalizeOrigin(bad), String.valueOf(bad));
        }
    }

}
