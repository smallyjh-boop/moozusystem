package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniMessageDO;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniSceneDO;
import cn.iocoder.yudao.module.app.dal.mysql.MiniRoomTokenMapper;
import cn.iocoder.yudao.module.app.dal.mysql.MiniSceneMapper;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.framework.MiniCodes;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.pay.framework.MoozuPaySecretCrypto;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 小程序码短码：scene = &lt;租户 base62&gt;.&lt;门店 base62&gt;.&lt;随机串&gt;（≤ 32 字符，微信 getwxacodeunlimit 的限制）。
 * <ul>
 *     <li>包房码（ROOM）：店员生成、打印成桌贴；长期有效（默认 365 天），可吊销后重新生成</li>
 *     <li>加钟确认码（CLOCK_EXT）：技师发起加钟后生成，有效期 = 加钟请求的有效期；码里携带加钟一次性令牌（AES-GCM，
 *     密钥由 scene 派生，库里只有摘要和密文），顾客扫码后解析出令牌再预览 / 确认</li>
 * </ul>
 * H5 不走小程序码：同一个 scene 放进 H5 入口链接 ?scene=...，解析逻辑完全相同。
 */
@Service
public class MiniSceneService {

    @Resource
    private MiniSceneMapper miniSceneMapper;
    @Resource
    private MiniRoomTokenMapper miniRoomTokenMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private ClockOrderService clockOrderService;
    @Resource
    private WxMiniClient miniWxClient;
    @Resource
    private MiniAppProperties miniAppProperties;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private MiniMessageService miniMessageService;
    @Resource
    private MoozuPaySecretCrypto moozuPaySecretCrypto;

    @Data
    public static class SceneView {
        private Long id;
        private String sceneType;
        private Long roomId;
        private String roomNo;
        private Long refId;
        private LocalDateTime expiresAtUtc;
        private boolean revoked;
        private Integer useCount;
        private LocalDateTime lastUsedAtUtc;
        private String remark;
        /** scene 明文：只在生成时返回 */
        private String scene;
        /** H5 入口链接（配置了 moozu.app.h5-entry-url 时） */
        private String h5Url;
        /** 小程序码 PNG（base64；模拟实现为占位图） */
        private String wxacodeBase64;
        /** 加钟确认码生成时给会话顾客发的订阅消息 */
        private List<MiniMessageDO> notified;
    }

    /** 解析结果（扫码后） */
    public record Resolved(Long sceneId, String sceneType, Long tenantId, Long storeId, Long roomId, Long refId,
                           String secret) {
    }

    // ==================== 生成（店员 / 技师，门店上下文） ====================

    public SceneView createRoomScene(Long roomId, Integer ttlDays, String remark) {
        RoomDO room = roomMapper.selectById(roomId);
        if (room == null) {
            throw exception(SCENE_ROOM_NOT_EXISTS);
        }
        int days = ttlDays == null || ttlDays <= 0 ? miniAppProperties.getRoomSceneTtlDays() : Math.min(ttlDays, 3650);
        PrintScene ps = insertRoomScene(roomId, days, remark);
        MiniSceneDO s = ps.row();
        String scene = ps.scene();
        SceneView v = view(s, room.getRoomNo());
        fillCodes(v, scene);
        return v;
    }

    /** 贴纸用的包房码：库里的行 + scene 明文 */
    public record PrintScene(MiniSceneDO row, String scene) {
    }

    /** 贴纸上的包房码有效期（天）：贴在墙上的码不能到期自己失效，换码靠"更换包房码" */
    static final int STICKER_TTL_DAYS = 3650;
    /** 剩余有效期不足这么多天的码不再印到新贴纸上，另生成长期码（旧码到期前照常可用） */
    static final int STICKER_MIN_REMAINING_DAYS = 366;

    /**
     * 打印贴纸用的包房码（可重复调用）：本包房已有可重新打印的长期码就返回同一个，没有才生成，
     * 所以打开打印页、重打贴纸不会产生新码，已贴的贴纸不受影响。锁包房行，两人同时打开也只生成一个。
     */
    @Transactional(rollbackFor = Exception.class)
    public PrintScene ensureStickerScene(Long roomId) {
        if (roomMapper.selectByIdForUpdate(roomId) == null) {
            throw exception(SCENE_ROOM_NOT_EXISTS);
        }
        for (MiniSceneDO s : miniSceneMapper.selectPrintable(List.of(roomId), stickerValidAfter())) {
            String scene = openScene(s);
            if (scene != null) {
                return new PrintScene(s, scene);
            }
        }
        return insertRoomScene(roomId, STICKER_TTL_DAYS, "贴纸");
    }

    /** 各包房当前印在贴纸上的包房码（不生成、不返回明文），用来判断贴纸是否需要重打：包房 → 码编号 */
    public Map<Long, Long> currentStickerScenes(Collection<Long> roomIds) {
        Map<Long, Long> out = new LinkedHashMap<>();
        if (!roomIds.isEmpty()) {
            miniSceneMapper.selectPrintable(roomIds, stickerValidAfter()).forEach(s -> out.putIfAbsent(s.getRoomId(), s.getId()));
        }
        return out;
    }

    /** 作废本包房所有包房码和已扫旧码的顾客令牌（换码的前半步；新码由 {@link #ensureStickerScene} 生成，不依赖微信接口可用） */
    @Transactional(rollbackFor = Exception.class)
    public void revokeRoomCodes(Long roomId) {
        if (roomMapper.selectByIdForUpdate(roomId) == null) {
            throw exception(SCENE_ROOM_NOT_EXISTS);
        }
        miniSceneMapper.revokeRoomScenes(roomId, miniTokenService.nowUtc());
        miniRoomTokenMapper.revokeByRoom(roomId);
    }

    private LocalDateTime stickerValidAfter() {
        return miniTokenService.nowUtc().plusDays(STICKER_MIN_REMAINING_DAYS);
    }

    private PrintScene insertRoomScene(Long roomId, int days, String remark) {
        String scene = MiniCodes.newScene(TenantContextHolder.getRequiredTenantId(), StoreContextHolder.getRequiredStoreId());
        MiniSceneDO s = new MiniSceneDO();
        s.setCodeHash(MiniCodes.sha256(scene));
        s.setSceneType(MiniSceneDO.TYPE_ROOM);
        s.setRoomId(roomId);
        s.setExpiresAtUtc(miniTokenService.nowUtc().plusDays(days));
        s.setRevoked(0);
        s.setUseCount(0);
        s.setRemark(StrUtil.maxLength(remark, 250));
        s.setCodeCipher(moozuPaySecretCrypto.encrypt(scene, sceneAad(roomId)));
        miniSceneMapper.insert(s);
        return new PrintScene(s, scene);
    }

    /** 解出 scene 明文；密钥换过 / 密文不对返回 null（当作没有可重打的码，另生成） */
    private String openScene(MiniSceneDO s) {
        try {
            String scene = moozuPaySecretCrypto.decrypt(s.getCodeCipher(), sceneAad(s.getRoomId()));
            return MiniCodes.sha256(scene).equals(s.getCodeHash()) ? scene : null;
        } catch (IllegalStateException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String sceneAad(Long roomId) {
        return "app-room-scene|" + TenantContextHolder.getRequiredTenantId() + "|" + StoreContextHolder.getRequiredStoreId()
                + "|" + roomId;
    }

    /**
     * 加钟确认码：技师发起加钟拿到一次性令牌后调用。校验令牌对应的加钟请求属于本门店且待确认；
     * 同时给本会话扫过码、授权过订阅的顾客发"加钟待确认"订阅消息。
     */
    public SceneView createClockExtensionScene(String extensionToken) {
        return createClockExtensionScene(extensionToken, null);
    }

    /**
     * 同上；note 为订阅消息第 4 栏文字（为空时"技师 X 号请您确认加钟"）。超时转加钟（E4）由系统发起时传"服务已超时，是否加钟？"。
     */
    public SceneView createClockExtensionScene(String extensionToken, String note) {
        ClockOrderService.ExtensionPreview p = clockOrderService.previewByToken(extensionToken);
        Long storeId = StoreContextHolder.getRequiredStoreId();
        if (!storeId.equals(p.storeId()) || !"PENDING".equals(p.status())) {
            throw exception(SCENE_EXTENSION_INVALID);
        }
        String scene = MiniCodes.newScene(TenantContextHolder.getRequiredTenantId(), storeId);
        MiniSceneDO s = new MiniSceneDO();
        s.setCodeHash(MiniCodes.sha256(scene));
        s.setSceneType(MiniSceneDO.TYPE_CLOCK_EXT);
        s.setRoomId(p.roomId());
        s.setRefId(p.extensionId());
        s.setSecretCipher(MiniCodes.sealWithScene(scene, extensionToken.trim()));
        s.setExpiresAtUtc(p.expiresAtUtc());
        s.setRevoked(0);
        s.setUseCount(0);
        miniSceneMapper.insert(s);
        SceneView v = view(s, null);
        fillCodes(v, scene);
        Map<String, String> data = new LinkedHashMap<>();
        data.put("thing1", StrUtil.maxLength(p.itemName(), 20));
        data.put("number2", String.valueOf(p.units()));
        data.put("amount3", String.format("%.2f", p.amount() / 100.0));
        data.put("thing4", StrUtil.isNotBlank(note) ? StrUtil.maxLength(note, 20)
                : "技师 " + StrUtil.nullToEmpty(p.techNo()) + " 号请您确认加钟");
        v.setNotified(miniMessageService.sendToSession(p.sessionId(), MiniMessageService.CLOCK_EXTENSION_PENDING,
                entryPage(scene), data, "ext:" + p.extensionId()));
        return v;
    }

    public List<SceneView> list(String sceneType, Long roomId) {
        Map<Long, String> roomNos = new LinkedHashMap<>();
        return miniSceneMapper.selectListByType(StrUtil.blankToDefault(sceneType, MiniSceneDO.TYPE_ROOM), roomId).stream()
                .map(s -> view(s, s.getRoomId() == null ? null : roomNos.computeIfAbsent(s.getRoomId(), id -> {
                    RoomDO r = roomMapper.selectById(id);
                    return r == null ? null : r.getRoomNo();
                })))
                .toList();
    }

    /**
     * 换码（替代原 service 模块"包房二维码版本轮换"）：吊销本包房所有旧包房码，并让已扫旧码拿到的顾客令牌立即失效，再生成新码。
     * 用于桌贴外泄、怀疑有人在包房外用旧码下单等情况。
     */
    @Transactional(rollbackFor = Exception.class)
    public SceneView rotateRoomScene(Long roomId, Integer ttlDays, String remark) {
        if (roomMapper.selectById(roomId) == null) {
            throw exception(SCENE_ROOM_NOT_EXISTS);
        }
        miniSceneMapper.revokeRoomScenes(roomId, miniTokenService.nowUtc());
        miniRoomTokenMapper.revokeByRoom(roomId);
        return createRoomScene(roomId, ttlDays, remark);
    }

    public void revoke(Long id) {
        MiniSceneDO s = miniSceneMapper.selectById(id);
        if (s == null) {
            throw exception(SCENE_INVALID);
        }
        miniSceneMapper.revoke(id, miniTokenService.nowUtc());
    }

    // ==================== 解析（顾客扫码，租户来自请求头） ====================

    /**
     * 解析 scene：格式 → 租户必须与请求头一致 → 切到 scene 里的门店上下文按摘要查 → 过期 / 吊销校验 → 计数。
     * 别的租户的 scene：租户不一致直接拒绝；伪造门店编号：该门店下查不到摘要。
     */
    public Resolved resolve(String scene) {
        MiniCodes.Scene parsed = MiniCodes.parseScene(scene == null ? null : scene.trim());
        if (parsed == null) {
            throw exception(SCENE_INVALID);
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        if (parsed.tenantId() != tenantId) {
            throw exception(TOKEN_TENANT_MISMATCH);
        }
        String code = scene.trim();
        return StoreUtils.execute(parsed.storeId(), () -> {
            MiniSceneDO s = miniSceneMapper.selectByCodeHash(MiniCodes.sha256(code));
            if (s == null) {
                throw exception(SCENE_INVALID);
            }
            if (Integer.valueOf(1).equals(s.getRevoked())) {
                throw exception(SCENE_REVOKED);
            }
            LocalDateTime now = miniTokenService.nowUtc();
            if (!now.isBefore(s.getExpiresAtUtc())) {
                throw exception(SCENE_EXPIRED);
            }
            miniSceneMapper.markUsed(s.getId(), now);
            String secret = s.getSecretCipher() == null ? null : MiniCodes.openWithScene(code, s.getSecretCipher());
            return new Resolved(s.getId(), s.getSceneType(), tenantId, parsed.storeId(), s.getRoomId(), s.getRefId(), secret);
        });
    }

    // ==================== 内部 ====================

    /** H5 入口链接；没配 moozu.app.h5-entry-url 返回 null */
    String h5Url(String scene) {
        String h5 = miniAppProperties.getH5EntryUrl();
        return StrUtil.isBlank(h5) ? null : h5 + (h5.contains("?") ? "&" : "?") + "scene=" + scene;
    }

    private String entryPage(String scene) {
        return miniAppProperties.getWechat().getEntryPage() + "?scene=" + scene;
    }

    private void fillCodes(SceneView v, String scene) {
        v.setScene(scene);
        v.setH5Url(h5Url(scene));
        byte[] png = miniWxClient.getUnlimitedQrCode(scene, miniAppProperties.getWechat().getEntryPage(), 430);
        v.setWxacodeBase64(Base64.getEncoder().encodeToString(png));
    }

    private static SceneView view(MiniSceneDO s, String roomNo) {
        SceneView v = new SceneView();
        v.setId(s.getId());
        v.setSceneType(s.getSceneType());
        v.setRoomId(s.getRoomId());
        v.setRoomNo(roomNo);
        v.setRefId(s.getRefId());
        v.setExpiresAtUtc(s.getExpiresAtUtc());
        v.setRevoked(Integer.valueOf(1).equals(s.getRevoked()));
        v.setUseCount(s.getUseCount());
        v.setLastUsedAtUtc(s.getLastUsedAtUtc());
        v.setRemark(s.getRemark());
        return v;
    }

}
