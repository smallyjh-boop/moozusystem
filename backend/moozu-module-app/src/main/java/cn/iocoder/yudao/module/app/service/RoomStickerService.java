package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniSceneDO;
import cn.iocoder.yudao.module.app.dal.dataobject.RoomStickerPrintDO;
import cn.iocoder.yudao.module.app.dal.dataobject.StoreGuestWifiDO;
import cn.iocoder.yudao.module.app.dal.mysql.MiniSceneMapper;
import cn.iocoder.yudao.module.app.dal.mysql.RoomStickerPrintMapper;
import cn.iocoder.yudao.module.app.dal.mysql.StoreGuestWifiMapper;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.framework.WifiQr;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import cn.iocoder.yudao.module.device.framework.GuestBaseUrls;
import cn.iocoder.yudao.module.device.service.GatewayStickerService;
import cn.iocoder.yudao.module.pay.framework.MoozuPaySecretCrypto;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreFloorMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 包房二维码贴纸（I2，门店级）：包房码（主码）+ 断网码 + 店内 Wi-Fi 一次印在一张贴纸上。
 * <ul>
 *     <li>主码：小程序已接通（REAL）用小程序码；模拟模式 / 微信接口出错时用 H5 地址二维码，绝不把模拟占位图印出去</li>
 *     <li>重复打开、重打都是同一个码；只有"更换包房码"才换，旧码立即失效</li>
 *     <li>记住每张贴纸印的内容版本，换码、网关密钥轮换、网关地址变、Wi-Fi 改名改密、包房改号后自动标"需要重新打印"</li>
 * </ul>
 * 含码的数据（包房码、断网码、Wi-Fi 密码）只在 {@link #sheet} 返回，不写日志。
 */
@Service
@Slf4j
public class RoomStickerService {

    /** 贴纸主码印得大（最大约 76 毫米），小程序码按 860 像素要，约 290 dpi */
    private static final int WXACODE_WIDTH = 860;

    @Resource
    private MiniSceneService miniSceneService;
    @Resource
    private MiniSceneMapper miniSceneMapper;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private WxMiniClient miniWxClient;
    @Resource
    private MiniAppProperties miniAppProperties;
    @Resource
    private StoreGuestWifiMapper storeGuestWifiMapper;
    @Resource
    private RoomStickerPrintMapper roomStickerPrintMapper;
    @Resource
    private MoozuPaySecretCrypto moozuPaySecretCrypto;
    @Resource
    private GatewayStickerService gatewayStickerService;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private StoreFloorMapper storeFloorMapper;
    @Resource
    private StoreMapper storeMapper;

    /** 主码类型 */
    public enum CodeType { WXACODE, H5, NONE }

    /** 贴纸要重打的原因 */
    public enum Reason {
        /** 没打印过 */
        NEVER_PRINTED,
        /** 包房码换过 / 作废 / 快到期 */
        ROOM_CODE_CHANGED,
        /** 包房改了号 */
        ROOM_NO_CHANGED,
        /** 装了网关，贴纸上还没有断网码 */
        OFFLINE_CODE_MISSING,
        /** 网关密钥换过 */
        GATEWAY_KEY_CHANGED,
        /** 网关店内地址变了 */
        GATEWAY_ADDRESS_CHANGED,
        /** 贴纸上断网码对应的网关已吊销 */
        GATEWAY_REVOKED,
        /** Wi-Fi 改过 */
        WIFI_CHANGED
    }

    @Data
    public static class WifiView {
        private String ssid;
        private String security;
        private boolean hidden;
        private boolean hasPassword;
        private int revision;
    }

    @Data
    public static class RoomView {
        private Long roomId;
        private String roomNo;
        private String name;
        private Long floorId;
        private Integer status;
        private LocalDateTime printedAtUtc;
        private List<Reason> reasons;
    }

    @Data
    public static class FloorView {
        private Long floorId;
        private Integer floorNo;
        private String name;
    }

    /** 页面概况：不含任何码和密码 */
    @Data
    public static class Overview {
        private String storeName;
        private CodeType codeType;
        /** H5 入口是本机 / 内网 / 非 https 地址：顾客手机可能打不开 */
        private boolean h5Unreachable;
        private GatewayStickerService.State offlineState;
        private String gatewayCode;
        private int gatewayCount;
        private WifiView wifi;
        private List<FloorView> floors;
        private List<RoomView> rooms;
    }

    /** 贴纸内容版本：打印后原样回传给 {@link #markPrinted} */
    @Data
    public static class Version {
        private Long roomId;
        private Long sceneId;
        private String roomNo;
        private String gatewayCode;
        private Integer gatewaySecretVersion;
        private String gatewayUrl;
        private Integer wifiRevision;
    }

    @Data
    public static class Sticker {
        private Long roomId;
        private String roomNo;
        private String roomName;
        private CodeType codeType;
        /** 小程序码图片（data:image/...;base64,...），H5 时为空 */
        @ToString.Exclude
        private String image;
        /** 二维码内容（H5 地址），小程序码时为空 */
        @ToString.Exclude
        private String text;
        /** 微信接口出错改用了 H5 码 */
        private boolean fallback;
        /** 断网码内容；不能印时为空 */
        @ToString.Exclude
        private String offlineText;
        private Version version;
    }

    @Data
    public static class Sheet {
        private String storeName;
        private String wifiSsid;
        @ToString.Exclude
        private String wifiPassword;
        /** 扫码连 Wi-Fi 的二维码内容 */
        @ToString.Exclude
        private String wifiText;
        private List<Sticker> stickers;
    }

    // ==================== 查看 ====================

    public Overview overview() {
        Overview o = new Overview();
        o.setStoreName(storeName());
        o.setCodeType(codeType());
        o.setH5Unreachable(o.getCodeType() == CodeType.H5 && !publicHttps(miniAppProperties.getH5EntryUrl()));
        GatewayStickerService.Gateway gw = gatewayStickerService.current();
        o.setOfflineState(gw.state());
        o.setGatewayCode(gw.gatewayCode());
        o.setGatewayCount(gw.gatewayCount());
        StoreGuestWifiDO wifi = storeGuestWifiMapper.selectCurrent();
        o.setWifi(wifiView(wifi));
        o.setFloors(storeFloorMapper.selectList().stream()
                .sorted(Comparator.comparing(StoreFloorDO::getFloorNo))
                .map(f -> {
                    FloorView v = new FloorView();
                    v.setFloorId(f.getId());
                    v.setFloorNo(f.getFloorNo());
                    v.setName(f.getName());
                    return v;
                }).toList());
        List<RoomDO> rooms = roomMapper.selectListByFloor(null);
        Map<Long, Long> scenes = miniSceneService.currentStickerScenes(rooms.stream().map(RoomDO::getId).toList());
        Map<Long, RoomStickerPrintDO> printed = roomStickerPrintMapper.selectList().stream()
                .collect(Collectors.toMap(RoomStickerPrintDO::getRoomId, Function.identity(), (a, b) -> a));
        // 同店贴纸基本都印的同一台网关：按印的版本缓存判断结果，避免每间房查一次
        Map<List<Object>, GatewayStickerService.PrintedState> checked = new HashMap<>();
        o.setRooms(rooms.stream().map(r -> {
            RoomStickerPrintDO p = printed.get(r.getId());
            RoomView v = new RoomView();
            v.setRoomId(r.getId());
            v.setRoomNo(r.getRoomNo());
            v.setName(r.getName());
            v.setFloorId(r.getFloorId());
            v.setStatus(r.getStatus());
            v.setPrintedAtUtc(p == null ? null : p.getPrintedAtUtc());
            v.setReasons(reasons(r, p, scenes.get(r.getId()), gw, wifi, p == null || p.getGatewayCode() == null ? null
                    : checked.computeIfAbsent(Arrays.asList(p.getGatewayCode(), p.getGatewaySecretVersion(), p.getGatewayUrl()),
                    k -> gatewayStickerService.checkPrinted(p.getGatewayCode(), p.getGatewaySecretVersion(), p.getGatewayUrl()))));
            return v;
        }).toList());
        return o;
    }

    static List<Reason> reasons(RoomDO room, RoomStickerPrintDO p, Long sceneId, GatewayStickerService.Gateway gw,
                                StoreGuestWifiDO wifi, GatewayStickerService.PrintedState printedGateway) {
        if (p == null) {
            return List.of(Reason.NEVER_PRINTED);
        }
        List<Reason> out = new ArrayList<>();
        if (!Objects.equals(p.getSceneId(), sceneId)) {
            out.add(Reason.ROOM_CODE_CHANGED);
        }
        if (!Objects.equals(p.getRoomNo(), room.getRoomNo())) {
            out.add(Reason.ROOM_NO_CHANGED);
        }
        if (printedGateway == null) {
            if (gw.state() == GatewayStickerService.State.READY) {
                out.add(Reason.OFFLINE_CODE_MISSING);
            }
        } else {
            switch (printedGateway) {
                case KEY_CHANGED -> out.add(Reason.GATEWAY_KEY_CHANGED);
                case ADDRESS_CHANGED -> out.add(Reason.GATEWAY_ADDRESS_CHANGED);
                case REVOKED -> out.add(Reason.GATEWAY_REVOKED);
                case VALID -> {
                }
            }
        }
        if (!Objects.equals(p.getWifiRevision(), wifiRevision(wifi))) {
            out.add(Reason.WIFI_CHANGED);
        }
        return out;
    }

    // ==================== 取贴纸内容 ====================

    /** 贴纸内容（含包房码、断网码、Wi-Fi 密码）；任何一间不属于本店就整体拒绝 */
    public Sheet sheet(Collection<Long> roomIds) {
        List<RoomDO> rooms = requireRooms(roomIds);
        GatewayStickerService.Gateway gw = gatewayStickerService.current();
        StoreGuestWifiDO wifi = storeGuestWifiMapper.selectCurrent();
        CodeType type = codeType();
        Sheet sheet = new Sheet();
        sheet.setStoreName(storeName());
        if (wifiRevision(wifi) > 0) {
            String password = StrUtil.isEmpty(wifi.getPasswordCipher()) ? null
                    : moozuPaySecretCrypto.decrypt(wifi.getPasswordCipher(), wifiAad());
            sheet.setWifiSsid(wifi.getSsid());
            sheet.setWifiPassword(password);
            sheet.setWifiText(WifiQr.text(wifi.getSsid(), password, Boolean.TRUE.equals(wifi.getHidden())));
        }
        sheet.setStickers(rooms.stream().map(r -> sticker(r, type, gw, wifi)).toList());
        return sheet;
    }

    private Sticker sticker(RoomDO room, CodeType type, GatewayStickerService.Gateway gw, StoreGuestWifiDO wifi) {
        MiniSceneService.PrintScene scene = miniSceneService.ensureStickerScene(room.getId());
        Sticker s = new Sticker();
        s.setRoomId(room.getId());
        s.setRoomNo(room.getRoomNo());
        s.setRoomName(room.getName());
        s.setCodeType(type);
        if (type == CodeType.WXACODE) {
            try {
                byte[] img = miniWxClient.getUnlimitedQrCode(scene.scene(), miniAppProperties.getWechat().getEntryPage(),
                        WXACODE_WIDTH);
                s.setImage(dataUrl(img));
            } catch (RuntimeException e) {
                // 只记原因，不带 scene；改用 H5 码（同一个包房码，照样能进房）
                log.warn("[sticker][包房 {} 取小程序码失败，改用 H5 码：{}]", room.getId(), e.getMessage());
                s.setFallback(true);
                s.setCodeType(miniSceneService.h5Url("x") == null ? CodeType.NONE : CodeType.H5);
            }
        }
        if (s.getCodeType() == CodeType.H5) {
            s.setText(miniSceneService.h5Url(scene.scene()));
        }
        s.setOfflineText(gatewayStickerService.stickerUrl(gw, room.getId()));
        Version v = new Version();
        v.setRoomId(room.getId());
        v.setSceneId(scene.row().getId());
        v.setRoomNo(room.getRoomNo());
        if (s.getOfflineText() != null) {
            v.setGatewayCode(gw.gatewayCode());
            v.setGatewaySecretVersion(gw.secretVersion());
            v.setGatewayUrl(gw.baseUrl());
        }
        v.setWifiRevision(wifiRevision(wifi));
        s.setVersion(v);
        return s;
    }

    /** 记下贴纸已打印（按打印时页面拿到的内容版本，打印后又换码的仍会提示重打） */
    @Transactional(rollbackFor = Exception.class)
    public void markPrinted(List<Version> versions) {
        Map<Long, RoomDO> rooms = requireRooms(versions.stream().map(Version::getRoomId).toList()).stream()
                .collect(Collectors.toMap(RoomDO::getId, Function.identity()));
        LocalDateTime now = miniTokenService.nowUtc();
        // 固定顺序加锁，避免两人同时确认时互相等待
        versions.stream().sorted(Comparator.comparing(Version::getRoomId)).forEach(v -> {
            MiniSceneDO scene = v.getSceneId() == null ? null : miniSceneMapper.selectById(v.getSceneId());
            if (scene == null || !Objects.equals(scene.getRoomId(), v.getRoomId())) {
                throw exception(STICKER_ROOMS_INVALID);
            }
            roomMapper.selectByIdForUpdate(v.getRoomId());
            RoomStickerPrintDO p = roomStickerPrintMapper.selectByRoom(v.getRoomId());
            boolean insert = p == null;
            if (insert) {
                p = new RoomStickerPrintDO();
                p.setRoomId(v.getRoomId());
            }
            p.setSceneId(v.getSceneId());
            p.setRoomNo(StrUtil.blankToDefault(v.getRoomNo(), rooms.get(v.getRoomId()).getRoomNo()));
            boolean offline = StrUtil.isNotBlank(v.getGatewayCode()) && v.getGatewaySecretVersion() != null;
            p.setGatewayCode(offline ? v.getGatewayCode() : null);
            p.setGatewaySecretVersion(offline ? v.getGatewaySecretVersion() : null);
            p.setGatewayUrl(offline ? GuestBaseUrls.normalize(v.getGatewayUrl()) : null);
            p.setWifiRevision(v.getWifiRevision() == null ? 0 : v.getWifiRevision());
            p.setPrintedAtUtc(now);
            if (insert) {
                roomStickerPrintMapper.insert(p);
            } else {
                roomStickerPrintMapper.updateById(p);
            }
        });
    }

    // ==================== Wi-Fi ====================

    /**
     * 保存本店顾客 Wi-Fi。ssid 为空 = 贴纸不印 Wi-Fi；password 为 null = 不改原密码。
     * 校验都在这里做并且报错不带原值：用注解校验会把被拒的值写进日志。
     */
    @Transactional(rollbackFor = Exception.class)
    public WifiView saveWifi(String ssid, String security, String password, boolean hidden) {
        StoreGuestWifiDO w = storeGuestWifiMapper.selectCurrent();
        boolean insert = w == null;
        if (insert) {
            w = new StoreGuestWifiDO();
            w.setRevision(0);
            w.setSsid("");
        }
        if (StrUtil.isBlank(ssid)) {
            w.setSsid("");
            w.setSecurity(StoreGuestWifiDO.OPEN);
            w.setPasswordCipher("");
            w.setHidden(false);
        } else {
            if (!WifiQr.validSsid(ssid)) {
                throw exception(STICKER_WIFI_SSID_INVALID);
            }
            if (StoreGuestWifiDO.OPEN.equals(security)) {
                w.setPasswordCipher("");
            } else if (StoreGuestWifiDO.WPA.equals(security)) {
                boolean keep = password == null && StrUtil.isNotEmpty(w.getPasswordCipher());
                if (!keep) {
                    if (!WifiQr.validWpaPassword(password)) {
                        throw exception(STICKER_WIFI_PASSWORD_INVALID);
                    }
                    w.setPasswordCipher(moozuPaySecretCrypto.encrypt(password, wifiAad()));
                }
            } else {
                throw exception(STICKER_WIFI_SECURITY_INVALID, StrUtil.maxLength(security, 10));
            }
            w.setSsid(ssid);
            w.setSecurity(security);
            w.setHidden(hidden);
        }
        w.setRevision(w.getRevision() + 1);
        if (insert) {
            storeGuestWifiMapper.insert(w);
        } else {
            storeGuestWifiMapper.updateById(w);
        }
        return wifiView(w);
    }

    // ==================== 内部 ====================

    private List<RoomDO> requireRooms(Collection<Long> roomIds) {
        Set<Long> ids = new LinkedHashSet<>(roomIds);
        Map<Long, RoomDO> found = roomMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(RoomDO::getId, Function.identity()));
        if (ids.isEmpty() || found.size() != ids.size()) {
            throw exception(STICKER_ROOMS_INVALID);
        }
        return ids.stream().map(found::get).toList();
    }

    private String storeName() {
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        return store == null ? "" : store.getName();
    }

    private CodeType codeType() {
        if ("REAL".equalsIgnoreCase(miniAppProperties.getWechat().getMode())) {
            return CodeType.WXACODE;
        }
        return StrUtil.isBlank(miniAppProperties.getH5EntryUrl()) ? CodeType.NONE : CodeType.H5;
    }

    static boolean publicHttps(String url) {
        try {
            URI u = URI.create(url);
            String host = u.getHost();
            return "https".equalsIgnoreCase(u.getScheme()) && host != null && host.contains(".")
                    && !host.startsWith("127.") && !GuestBaseUrls.isPrivateIpv4(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** 微信返回 JPEG 或 PNG，按文件头判断 */
    static String dataUrl(byte[] img) {
        boolean jpeg = img.length > 2 && (img[0] & 0xff) == 0xff && (img[1] & 0xff) == 0xd8;
        return "data:image/" + (jpeg ? "jpeg" : "png") + ";base64," + Base64.getEncoder().encodeToString(img);
    }

    /** 0 = 不印 Wi-Fi */
    private static int wifiRevision(StoreGuestWifiDO w) {
        return w == null || StrUtil.isBlank(w.getSsid()) ? 0 : w.getRevision();
    }

    private static WifiView wifiView(StoreGuestWifiDO w) {
        WifiView v = new WifiView();
        v.setSsid(w == null ? "" : w.getSsid());
        v.setSecurity(w == null || StrUtil.isBlank(w.getSsid()) ? StoreGuestWifiDO.WPA : w.getSecurity());
        v.setHidden(w != null && Boolean.TRUE.equals(w.getHidden()));
        v.setHasPassword(w != null && StrUtil.isNotEmpty(w.getPasswordCipher()));
        v.setRevision(wifiRevision(w));
        return v;
    }

    private static String wifiAad() {
        return "app-guest-wifi|" + TenantContextHolder.getRequiredTenantId() + "|" + StoreContextHolder.getRequiredStoreId();
    }

}
