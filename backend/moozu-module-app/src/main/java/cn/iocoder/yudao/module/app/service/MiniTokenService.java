package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniMemberTokenDO;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniRoomTokenDO;
import cn.iocoder.yudao.module.app.dal.mysql.MiniMemberTokenMapper;
import cn.iocoder.yudao.module.app.dal.mysql.MiniRoomTokenMapper;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.framework.MiniCodes;
import cn.iocoder.yudao.module.trade.api.CustomerRoomTokenApi;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.function.Supplier;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 顾客令牌：签发与校验。
 * <ul>
 *     <li>会话令牌（请求头 room-token）：扫包房码签发，只能操作签发时的开台会话；会话结束（不再是 OPEN / SETTLING）立即失效（并吊销）；
 *     令牌里带门店编号，校验时切到该门店上下文按摘要查（同时受租户拦截器 + RLS 约束：别的租户的令牌查不到）</li>
 *     <li>登录令牌（请求头 member-token）：小程序登录签发，品牌级</li>
 * </ul>
 * 令牌只存 SHA-256；明文只在签发时返回一次。
 */
@Service
public class MiniTokenService implements CustomerRoomTokenApi {

    public static final String HEADER_ROOM = CustomerRoomTokenApi.HEADER;
    public static final String HEADER_MEMBER = "member-token";

    /** 顾客会话（经校验的会话令牌） */
    public record RoomPrincipal(Long tenantId, Long storeId, Long tokenId, Long roomId, Long sessionId, Long memberId,
                                String openId) {

        /** 在令牌所属门店上下文里执行 */
        public <T> T inStore(Supplier<T> supplier) {
            return StoreUtils.execute(storeId, supplier);
        }

        public void inStore(Runnable runnable) {
            StoreUtils.execute(storeId, runnable);
        }
    }

    public record MemberPrincipal(Long tenantId, Long tokenId, String appId, String openId, String unionId,
                                  Long accountId, Long memberId) {
    }

    public record Issued(String token, LocalDateTime expiresAtUtc) {
    }

    @Resource
    private MiniRoomTokenMapper miniRoomTokenMapper;
    @Resource
    private MiniMemberTokenMapper miniMemberTokenMapper;
    @Resource
    private RoomSessionMapper roomSessionMapper;
    @Resource
    private MiniAppProperties miniAppProperties;
    @Resource
    private TradeClock tradeClock;

    LocalDateTime nowUtc() {
        return LocalDateTime.ofInstant(tradeClock.now(), java.time.ZoneOffset.UTC);
    }

    // ==================== 会话令牌 ====================

    /** 签发会话令牌（调用方已在门店上下文、已校验会话 OPEN） */
    public Issued issueRoomToken(Long storeId, Long roomId, Long sessionId, Long sceneId, MemberPrincipal member) {
        String token = MiniCodes.newRoomToken(storeId);
        MiniRoomTokenDO t = new MiniRoomTokenDO();
        t.setTokenHash(MiniCodes.sha256(token));
        t.setRoomId(roomId);
        t.setSessionId(sessionId);
        t.setSceneId(sceneId);
        if (member != null) {
            t.setMemberTokenId(member.tokenId());
            t.setMemberId(member.memberId());
            t.setOpenId(member.openId());
        }
        t.setExpiresAtUtc(nowUtc().plusHours(miniAppProperties.getRoomTokenTtlHours()));
        t.setRevoked(0);
        StoreUtils.execute(storeId, () -> miniRoomTokenMapper.insert(t));
        return new Issued(token, t.getExpiresAtUtc());
    }

    /** 校验会话令牌：格式、租户、门店、过期、吊销、会话仍在进行 */
    public RoomPrincipal requireRoom(String token) {
        if (StrUtil.isBlank(token)) {
            throw exception(ROOM_TOKEN_MISSING);
        }
        Long storeId = MiniCodes.roomTokenStore(token.trim());
        if (storeId == null) {
            throw exception(ROOM_TOKEN_INVALID);
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        String hash = MiniCodes.sha256(token.trim());
        return StoreUtils.execute(storeId, () -> {
            MiniRoomTokenDO t = miniRoomTokenMapper.selectByTokenHash(hash);
            LocalDateTime now = nowUtc();
            if (t == null || Integer.valueOf(1).equals(t.getRevoked()) || !now.isBefore(t.getExpiresAtUtc())) {
                throw exception(ROOM_TOKEN_INVALID);
            }
            RoomSessionDO session = roomSessionMapper.selectById(t.getSessionId());
            if (session == null || !isActive(session)) {
                miniRoomTokenMapper.revoke(t.getId());
                throw exception(ROOM_TOKEN_SESSION_ENDED);
            }
            if (t.getLastSeenAtUtc() == null || t.getLastSeenAtUtc().plusSeconds(60).isBefore(now)) {
                miniRoomTokenMapper.touch(t.getId(), now);
            }
            return new RoomPrincipal(tenantId, storeId, t.getId(), t.getRoomId(), t.getSessionId(), t.getMemberId(),
                    t.getOpenId());
        });
    }

    /** 供包房服务等模块鉴权顾客请求（{@link CustomerRoomTokenApi}） */
    @Override
    public CustomerRoomSession resolve(String roomToken) {
        RoomPrincipal p = requireRoom(roomToken);
        return new CustomerRoomSession(p.tenantId(), p.storeId(), p.tokenId(), p.roomId(), p.sessionId(), p.memberId(),
                p.openId());
    }

    /** 会话仍在进行：消费中或结账中（结账中顾客还要看账单、付款）；结清 / 取消 / 并房即结束 */
    public static boolean isActive(RoomSessionDO session) {
        return RoomSessionService.OPEN.equals(session.getStatus()) || RoomSessionService.SETTLING.equals(session.getStatus());
    }

    // ==================== 登录令牌 ====================

    public Issued issueMemberToken(String appId, String openId, String unionId, Long accountId, Long memberId) {
        String token = MiniCodes.newMemberToken();
        MiniMemberTokenDO t = new MiniMemberTokenDO();
        t.setTokenHash(MiniCodes.sha256(token));
        t.setAppId(appId);
        t.setOpenId(openId);
        t.setUnionId(unionId);
        t.setAccountId(accountId);
        t.setMemberId(memberId);
        t.setExpiresAtUtc(nowUtc().plusHours(miniAppProperties.getMemberTokenTtlHours()));
        t.setRevoked(0);
        miniMemberTokenMapper.insert(t);
        return new Issued(token, t.getExpiresAtUtc());
    }

    public MemberPrincipal requireMember(String token) {
        MemberPrincipal p = optionalMember(token);
        if (p == null) {
            throw exception(StrUtil.isBlank(token) ? MEMBER_TOKEN_MISSING : MEMBER_TOKEN_INVALID);
        }
        return p;
    }

    /** 可选登录：没带返回 null；带了但无效抛错（避免前端以为已登录） */
    public MemberPrincipal optionalMember(String token) {
        if (StrUtil.isBlank(token)) {
            return null;
        }
        if (!MiniCodes.isMemberToken(token.trim())) {
            throw exception(MEMBER_TOKEN_INVALID);
        }
        MiniMemberTokenDO t = miniMemberTokenMapper.selectByTokenHash(MiniCodes.sha256(token.trim()));
        LocalDateTime now = nowUtc();
        if (t == null || Integer.valueOf(1).equals(t.getRevoked()) || !now.isBefore(t.getExpiresAtUtc())) {
            throw exception(MEMBER_TOKEN_INVALID);
        }
        if (t.getLastSeenAtUtc() == null || t.getLastSeenAtUtc().plusSeconds(60).isBefore(now)) {
            miniMemberTokenMapper.touch(t.getId(), now);
        }
        return new MemberPrincipal(TenantContextHolder.getRequiredTenantId(), t.getId(), t.getAppId(), t.getOpenId(),
                t.getUnionId(), t.getAccountId(), t.getMemberId());
    }

    public void bindIdentity(Long memberTokenId, Long accountId, Long memberId) {
        miniMemberTokenMapper.updateIdentity(memberTokenId, accountId, memberId);
    }

    public void revokeMember(Long memberTokenId) {
        miniMemberTokenMapper.revoke(memberTokenId);
    }

}
