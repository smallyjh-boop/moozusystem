package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcGuestTokenDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcRoomQrDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcGuestTokenMapper;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcRoomQrMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.function.Supplier;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 包房二维码与顾客会话令牌。
 *
 * <h3>二维码</h3>
 * 码内容 {@code v1.<租户>.<门店>.<包房>.<版本>.<签名>}，签名 = HMAC-SHA256(moozu.service.qr-secret, "v1|租户|门店|包房|版本")
 * 取前 16 字节（base64url）。只有当前版本有效：轮换（版本 +1）即作废旧码（贴纸被拍走、外泄时用）。二维码长期有效，不含会话信息。
 *
 * <h3>顾客会话令牌</h3>
 * 扫码时包房必须已开台：签发 192 位随机令牌（库里只存 SHA-256），绑定当时的开台会话；有效期见 service.guest.tokenTtlMinutes，
 * 会话结账 / 进入结账 / 取消后立即失效（每次请求都检查写账会话仍在消费中）。令牌只能看、只能写这一个会话，免登录。
 */
@Service
public class SvcGuestService {

    @Resource
    private SvcRoomQrMapper svcRoomQrMapper;
    @Resource
    private SvcGuestTokenMapper svcGuestTokenMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private SvcSessionResolver svcSessionResolver;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private SvcContext svcContext;

    @Value("${moozu.service.qr-secret:}")
    private String qrSecret;

    // ==================== 二维码（员工，门店上下文） ====================

    public record QrView(Long roomId, String roomNo, int version, String code) {}

    /** 取包房二维码（没有则建版本 1） */
    public QrView qr(Long roomId) {
        RoomDO room = validateRoom(roomId);
        SvcRoomQrDO qr = ensureQr(roomId);
        return new QrView(roomId, room.getRoomNo(), qr.getQrVersion(), sign(TenantContextHolder.getRequiredTenantId(),
                svcContext.storeId(), roomId, qr.getQrVersion()));
    }

    /** 轮换二维码：版本 +1，旧码立即失效（已签发的会话令牌不受影响） */
    public QrView rotate(Long roomId) {
        validateRoom(roomId);
        SvcRoomQrDO qr = ensureQr(roomId);
        svcRoomQrMapper.rotate(qr.getId(), svcContext.nowUtc());
        return qr(roomId);
    }

    private RoomDO validateRoom(Long roomId) {
        RoomDO room = roomMapper.selectById(roomId);
        if (room == null) {
            throw exception(ROOM_NOT_EXISTS);
        }
        return room;
    }

    private SvcRoomQrDO ensureQr(Long roomId) {
        SvcRoomQrDO qr = svcRoomQrMapper.selectByRoomId(roomId);
        if (qr != null) {
            return qr;
        }
        SvcRoomQrDO created = new SvcRoomQrDO();
        created.setRoomId(roomId);
        created.setQrVersion(1);
        try {
            svcRoomQrMapper.insert(created);
        } catch (DuplicateKeyException e) {
            // 并发生成：用先到的那条
        }
        return svcRoomQrMapper.selectByRoomId(roomId);
    }

    String sign(long tenantId, long storeId, long roomId, int version) {
        String payload = "v1|" + tenantId + "|" + storeId + "|" + roomId + "|" + version;
        return "v1." + tenantId + "." + storeId + "." + roomId + "." + version + "." + mac(payload);
    }

    private String mac(String payload) {
        if (StrUtil.isBlank(qrSecret)) {
            throw new IllegalStateException("未配置 moozu.service.qr-secret，包房二维码不可用");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(qrSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] full = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            byte[] head = new byte[16];
            System.arraycopy(full, 0, head, 0, 16);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(head);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 解析并验签（不查库）；失败返回 null */
    record ParsedQr(long tenantId, long storeId, long roomId, int version) {}

    ParsedQr parse(String code) {
        if (StrUtil.isBlank(code) || StrUtil.isBlank(qrSecret)) {
            return null;
        }
        String[] parts = code.trim().split("\\.");
        if (parts.length != 6 || !"v1".equals(parts[0])) {
            return null;
        }
        try {
            ParsedQr p = new ParsedQr(Long.parseLong(parts[1]), Long.parseLong(parts[2]), Long.parseLong(parts[3]),
                    Integer.parseInt(parts[4]));
            String expected = sign(p.tenantId(), p.storeId(), p.roomId(), p.version());
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), code.trim().getBytes(StandardCharsets.UTF_8))
                    ? p : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ==================== 顾客扫码（免登录，带 tenant-id 请求头） ====================

    public record ScanResult(String guestToken, String storeName, String roomNo, LocalDateTime expiresAtUtc) {}

    /**
     * 扫码：验签 → 码的租户必须是请求头租户 → 进入码里的门店上下文 → 版本必须是当前版本 → 包房必须已开台 → 签发会话令牌。
     */
    public ScanResult scan(String code) {
        ParsedQr p = parse(code);
        if (p == null || p.tenantId() != TenantContextHolder.getRequiredTenantId()) {
            throw exception(QR_INVALID);
        }
        return StoreUtils.execute(p.storeId(), () -> {
            SvcRoomQrDO qr = svcRoomQrMapper.selectByRoomId(p.roomId());
            RoomDO room = roomMapper.selectById(p.roomId());
            if (qr == null || room == null || qr.getQrVersion() != p.version()) {
                throw exception(QR_INVALID);
            }
            RoomSessionDO occupying = svcSessionResolver.occupyingSession(p.roomId());
            RoomSessionDO billing = occupying == null ? null : svcSessionResolver.openBillingSession(occupying.getId());
            if (billing == null) {
                throw exception(ROOM_NOT_IN_USE);
            }
            String token = SvcContext.newToken();
            LocalDateTime now = svcContext.nowUtc();
            SvcGuestTokenDO t = new SvcGuestTokenDO();
            t.setTokenHash(SvcContext.sha256(token));
            t.setSessionId(occupying.getId());
            t.setRoomId(p.roomId());
            t.setIssuedAtUtc(now);
            t.setExpiresAtUtc(now.plusMinutes(configService.getInt(SvcConfigKeys.GUEST_TOKEN_TTL_MINUTES)));
            svcGuestTokenMapper.insert(t);
            StoreDO store = svcContext.store();
            return new ScanResult(token, store.getName(), room.getRoomNo(), t.getExpiresAtUtc());
        });
    }

    /** 顾客请求的上下文：令牌 → 门店、会话 */
    public record GuestContext(Long tokenId, Long storeId, Long sessionId, Long roomId) {}

    /**
     * 校验顾客令牌后在它的门店上下文里执行。令牌按摘要跨门店定位（StoreUtils.executeIgnore，仍受租户隔离与行级安全），
     * 过期或会话已不在消费中即拒绝。
     */
    public <T> T withGuest(String token, java.util.function.Function<GuestContext, T> action) {
        if (StrUtil.isBlank(token)) {
            throw exception(GUEST_TOKEN_INVALID);
        }
        String hash = SvcContext.sha256(token.trim());
        SvcGuestTokenDO t = StoreUtils.executeIgnore((Supplier<SvcGuestTokenDO>) () -> svcGuestTokenMapper.selectByTokenHashAcrossStores(hash));
        if (t == null) {
            throw exception(GUEST_TOKEN_INVALID);
        }
        return StoreUtils.execute(t.getStoreId(), () -> {
            if (!svcContext.nowUtc().isBefore(t.getExpiresAtUtc())) {
                throw exception(GUEST_TOKEN_INVALID);
            }
            if (svcSessionResolver.openBillingSession(t.getSessionId()) == null) {
                throw exception(GUEST_SESSION_CLOSED);
            }
            return action.apply(new GuestContext(t.getId(), t.getStoreId(), t.getSessionId(), t.getRoomId()));
        });
    }

}
