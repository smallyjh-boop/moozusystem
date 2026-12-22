package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.isolation.MiniAppIsolationDbTestConfiguration;
import cn.iocoder.yudao.module.app.service.RoomStickerService.CodeType;
import cn.iocoder.yudao.module.app.service.RoomStickerService.Reason;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.GuestOfflinePassCrypto;
import cn.iocoder.yudao.module.device.service.GatewayStickerService;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;
import cn.iocoder.yudao.module.pay.framework.MoozuPaySecretCrypto;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/** 包房贴纸（H2）：同一个码可重打、换码、重打原因、跨品牌 / 跨门店取不到、没网关 / 吊销不印断网码、Wi-Fi 密码只存密文 */
@Import({MiniAppIsolationDbTestConfiguration.class, RoomStickerService.class, MiniSceneService.class,
        MiniAppProperties.class, MoozuPaySecretCrypto.class, MoozuPayProperties.class, GatewayStickerService.class,
        DeviceProperties.class})
class RoomStickerServiceTest extends BaseDbUnitTest {

    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 22, 12, 0);
    static final String MASTER = "m-key";

    @Resource
    private RoomStickerService service;
    @Resource
    private MiniSceneService sceneService;
    @Resource
    private MiniAppProperties appProperties;
    @Resource
    private MoozuPayProperties payProperties;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private DataSource dataSource;
    @MockitoBean
    private MiniTokenService miniTokenService;
    @MockitoBean
    private WxMiniClient miniWxClient;
    @MockitoBean
    private ClockOrderService clockOrderService;
    @MockitoBean
    private MiniMessageService miniMessageService;

    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        payProperties.setSecretKey(Base64.getEncoder().encodeToString(new byte[32]));
        deviceProperties.setMasterKey(MASTER);
        appProperties.setH5EntryUrl("https://h5.example.com/#/pages/index/index");
        appProperties.getWechat().setMode("MOCK");
        when(miniTokenService.nowUtc()).thenReturn(T0);
        // 品牌 1：门店 11（包房 1、2）、门店 12（包房 3）；品牌 2：门店 21（包房 4）
        room(1, 1, 11, "V101");
        room(2, 1, 11, "V102");
        room(3, 1, 12, "V101");
        room(4, 2, 21, "V101");
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private void room(long id, long tenant, long store, String no) {
        jdbc.update("INSERT INTO \"moozu_room\" (\"id\",\"tenant_id\",\"store_id\",\"floor_id\",\"room_no\",\"room_type\") VALUES (?,?,?,1,?,'KTV_SPA')",
                id, tenant, store, no);
    }

    private void gateway(long id, long tenant, long store, String url) {
        jdbc.update("INSERT INTO \"moozu_device\" (\"id\",\"tenant_id\",\"store_id\",\"device_code\",\"device_type\",\"registered_at_utc\",\"guest_base_url\") VALUES (?,?,?,'gw-01','GATEWAY',CURRENT_TIMESTAMP,?)",
                id, tenant, store, url);
    }

    private static <R> R in(long tenant, long store, Supplier<R> s) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, s));
    }

    private static void run(long tenant, long store, Runnable r) {
        in(tenant, store, () -> {
            r.run();
            return null;
        });
    }

    private static void assertCode(ErrorCode code, org.junit.jupiter.api.function.Executable e) {
        assertEquals(code.getCode(), assertThrows(ServiceException.class, e).getCode());
    }

    private RoomStickerService.Sheet sheet(Long... rooms) {
        return in(1, 11, () -> service.sheet(List.of(rooms)));
    }

    private List<Reason> reasons(long roomId) {
        return in(1, 11, () -> service.overview()).getRooms().stream().filter(r -> r.getRoomId() == roomId).findFirst()
                .orElseThrow().getReasons();
    }

    private void print(Long... rooms) {
        List<RoomStickerService.Version> v = sheet(rooms).getStickers().stream().map(RoomStickerService.Sticker::getVersion).toList();
        run(1, 11, () -> service.markPrinted(v));
    }

    @Test
    void reopeningReturnsSameCodeAndRotateChangesOnlyThatRoom() {
        RoomStickerService.Sheet a = sheet(1L, 2L);
        assertEquals(List.of("V101", "V102"), a.getStickers().stream().map(RoomStickerService.Sticker::getRoomNo).toList());
        String text1 = a.getStickers().get(0).getText();
        assertTrue(text1.startsWith("https://h5.example.com/#/pages/index/index?scene=1.B."), text1);
        assertEquals(text1, sheet(1L).getStickers().get(0).getText(), "重复打开是同一个码");
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM \"moozu_app_scene\"", Integer.class));
        String cipher = jdbc.queryForObject("SELECT \"code_cipher\" FROM \"moozu_app_scene\" WHERE \"room_id\" = 1", String.class);
        assertFalse(cipher.contains(text1.substring(text1.indexOf("scene=") + 6)), "库里没有明文");
        // 贴纸上的码 10 年有效
        LocalDateTime exp = jdbc.queryForObject("SELECT \"expires_at_utc\" FROM \"moozu_app_scene\" WHERE \"room_id\" = 1", LocalDateTime.class);
        assertTrue(exp.isAfter(T0.plusYears(9)));
        String old = text1.substring(text1.indexOf("scene=") + 6);
        TenantUtils.execute(1L, () -> assertEquals(1L, sceneService.resolve(old).roomId()));

        run(1, 11, () -> sceneService.revokeRoomCodes(1L));
        TenantUtils.execute(1L, () -> assertCode(SCENE_REVOKED, () -> sceneService.resolve(old)));
        RoomStickerService.Sheet b = sheet(1L, 2L);
        assertNotEquals(text1, b.getStickers().get(0).getText());
        assertEquals(a.getStickers().get(1).getText(), b.getStickers().get(1).getText(), "别的包房不受影响");
    }

    @Test
    void cipherMovedToAnotherRoomIsNotReused() {
        String t1 = sheet(1L).getStickers().get(0).getText();
        jdbc.update("UPDATE \"moozu_app_scene\" SET \"room_id\" = 2");
        assertNotEquals(t1, sheet(2L).getStickers().get(0).getText(), "密文绑定包房，挪用解不开就另生成");
    }

    @Test
    void crossStoreAndCrossTenantDenied() {
        assertCode(STICKER_ROOMS_INVALID, () -> sheet(1L, 3L));
        assertCode(STICKER_ROOMS_INVALID, () -> sheet(4L));
        assertCode(SCENE_ROOM_NOT_EXISTS, () -> run(1, 11, () -> sceneService.revokeRoomCodes(3L)));
        assertCode(SCENE_ROOM_NOT_EXISTS, () -> run(1, 11, () -> sceneService.revokeRoomCodes(4L)));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM \"moozu_app_scene\"", Integer.class), "被拒时没有生成任何码");
        RoomStickerService.Version v = sheet(1L).getStickers().get(0).getVersion();
        assertCode(STICKER_ROOMS_INVALID, () -> run(1, 12, () -> service.markPrinted(List.of(v))));
        v.setRoomId(2L);
        assertCode(STICKER_ROOMS_INVALID, () -> run(1, 11, () -> service.markPrinted(List.of(v))));
        // Wi-Fi 与断网码各店独立
        run(1, 11, () -> service.saveWifi("store11", "WPA", "password11", false));
        gateway(1, 1, 11, "http://192.168.1.2:8090");
        RoomStickerService.Sheet other = in(1, 12, () -> service.sheet(List.of(3L)));
        assertNull(other.getWifiSsid());
        assertNull(other.getStickers().get(0).getOfflineText());
        assertEquals(GatewayStickerService.State.NO_GATEWAY, in(2, 21, () -> service.overview()).getOfflineState());
    }

    @Test
    void offlineCodeAndReprintReasons() {
        assertEquals(List.of(Reason.NEVER_PRINTED), reasons(1));
        print(1L);
        assertEquals(List.of(), reasons(1));
        gateway(1, 1, 11, null);
        assertEquals(GatewayStickerService.State.NO_ADDRESS, in(1, 11, () -> service.overview()).getOfflineState());
        assertNull(sheet(1L).getStickers().get(0).getOfflineText());
        assertEquals(List.of(), reasons(1), "还不能印断网码时不催重打");
        jdbc.update("UPDATE \"moozu_device\" SET \"guest_base_url\" = 'http://192.168.1.2:8090'");
        assertEquals(List.of(Reason.OFFLINE_CODE_MISSING), reasons(1));
        print(1L);
        assertEquals(List.of(), reasons(1));
        assertEquals("http://192.168.1.2:8090/guest/#room=1&k=" + GuestOfflinePassCrypto.stickerKey(
                DeviceCrypto.deriveSecret(MASTER, 1L, 11L, "gw-01", 1), 1L), sheet(1L).getStickers().get(0).getOfflineText());

        jdbc.update("UPDATE \"moozu_device\" SET \"secret_version\" = 2");
        assertEquals(List.of(Reason.GATEWAY_KEY_CHANGED), reasons(1));
        print(1L);
        jdbc.update("UPDATE \"moozu_device\" SET \"guest_base_url\" = 'http://192.168.1.9:8090'");
        assertEquals(List.of(Reason.GATEWAY_ADDRESS_CHANGED), reasons(1));
        print(1L);
        run(1, 11, () -> service.saveWifi("MOOZU", "WPA", "12345678", false));
        jdbc.update("UPDATE \"moozu_room\" SET \"room_no\" = 'V201' WHERE \"id\" = 1");
        run(1, 11, () -> sceneService.revokeRoomCodes(1L));
        assertEquals(List.of(Reason.ROOM_CODE_CHANGED, Reason.ROOM_NO_CHANGED, Reason.WIFI_CHANGED), reasons(1));
        print(1L);
        assertEquals(List.of(), reasons(1));

        jdbc.update("UPDATE \"moozu_device\" SET \"status\" = 'REVOKED'");
        assertEquals(List.of(Reason.GATEWAY_REVOKED), reasons(1));
        assertNull(sheet(1L).getStickers().get(0).getOfflineText(), "吊销的网关不印断网码");
        print(1L);
        assertEquals(List.of(), reasons(1), "重打后（不带断网码）清掉旧网关版本");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM \"moozu_app_room_sticker\"", Integer.class), "每房一行");
    }

    @Test
    void wifiStoredEncryptedAndValidated() {
        run(1, 11, () -> service.saveWifi("A;B", "WPA", "p:ass\"word", true));
        RoomStickerService.Sheet s = sheet(1L);
        assertEquals("p:ass\"word", s.getWifiPassword());
        assertEquals("WIFI:T:WPA;S:A\\;B;P:p\\:ass\\\"word;H:true;;", s.getWifiText());
        assertFalse(s.toString().contains("p:ass"), "toString 不带密码");
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM \"moozu_app_guest_wifi\"");
        assertFalse(String.valueOf(row.get("password_cipher")).contains("p:ass"));
        assertEquals(1, row.get("revision"));
        // 不填密码 = 保留原密码
        run(1, 11, () -> service.saveWifi("A2", "WPA", null, false));
        assertEquals("p:ass\"word", sheet(1L).getWifiPassword());
        assertCode(STICKER_WIFI_PASSWORD_INVALID, () -> run(1, 11, () -> service.saveWifi("A2", "WPA", "short", false)));
        assertCode(STICKER_WIFI_SSID_INVALID, () -> run(1, 11, () -> service.saveWifi("x".repeat(33), "WPA", null, false)));
        assertCode(STICKER_WIFI_SECURITY_INVALID, () -> run(1, 11, () -> service.saveWifi("A2", "WEP", null, false)));
        run(1, 11, () -> service.saveWifi("open", "OPEN", null, false));
        assertNull(sheet(1L).getWifiPassword());
        assertCode(STICKER_WIFI_PASSWORD_INVALID, () -> run(1, 11, () -> service.saveWifi("again", "WPA", null, false)));
        run(1, 11, () -> service.saveWifi("", "WPA", null, false));
        assertNull(sheet(1L).getWifiText(), "清空名称 = 不印");
    }

    @Test
    void codeTypeNeverPrintsMockImage() {
        when(miniWxClient.getUnlimitedQrCode(any(), any(), anyInt())).thenReturn(new byte[]{(byte) 0xff, (byte) 0xd8, 1});
        RoomStickerService.Sticker mock = sheet(1L).getStickers().get(0);
        assertEquals(CodeType.H5, mock.getCodeType());
        assertNull(mock.getImage(), "模拟模式不印占位图");

        appProperties.getWechat().setMode("REAL");
        RoomStickerService.Sticker real = sheet(1L).getStickers().get(0);
        assertEquals(CodeType.WXACODE, real.getCodeType());
        assertTrue(real.getImage().startsWith("data:image/jpeg;base64,"));
        assertNull(real.getText());

        when(miniWxClient.getUnlimitedQrCode(any(), any(), anyInt())).thenThrow(new IllegalStateException("45009"));
        RoomStickerService.Sticker fallback = sheet(1L).getStickers().get(0);
        assertEquals(CodeType.H5, fallback.getCodeType());
        assertTrue(fallback.isFallback());
        assertEquals(mock.getText(), fallback.getText(), "改用 H5 仍是同一个包房码");

        appProperties.getWechat().setMode("MOCK");
        appProperties.setH5EntryUrl("");
        assertEquals(CodeType.NONE, sheet(1L).getStickers().get(0).getCodeType());
        assertTrue(RoomStickerService.publicHttps("https://h5.example.com/#/x"));
        assertFalse(RoomStickerService.publicHttps("http://localhost:48098/#/x"));
        assertFalse(RoomStickerService.publicHttps("https://192.168.1.2/#/x"));
    }

}
