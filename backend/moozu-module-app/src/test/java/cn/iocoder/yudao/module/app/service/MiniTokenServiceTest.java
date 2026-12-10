package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.framework.MiniCodes;
import cn.iocoder.yudao.module.app.isolation.MiniAppIsolationDbTestConfiguration;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.function.Supplier;

import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 顾客令牌越权测试（H2，真实租户 / 门店拦截器）：
 * 会话令牌只能用于签发时的那个会话；会话结束（结账 / 取消 / 并房）后失效并被吊销；
 * 伪造门店编号、换租户、过期、吊销都拒绝；登录令牌同样受租户隔离。
 */
@Import({MiniAppIsolationDbTestConfiguration.class, MiniTokenService.class, MiniAppProperties.class, TradeClock.class})
class MiniTokenServiceTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final long STORE_A = 101L;
    static final long STORE_B = 102L;
    static final long ROOM_A = 1001L;

    @Resource
    private MiniTokenService tokenService;
    @Resource
    private RoomSessionMapper roomSessionMapper;
    @Resource
    private TradeClock tradeClock;

    private Long sessionA;
    private Long sessionB;

    @BeforeEach
    void seed() {
        tradeClock.reset();
        sessionA = in(T1, STORE_A, () -> session("a"));
        sessionB = in(T1, STORE_B, () -> session("b"));
    }

    @AfterEach
    void clear() {
        tradeClock.reset();
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private Long session(String key) {
        RoomSessionDO s = new RoomSessionDO();
        s.setBusinessDate(LocalDate.of(2026, 12, 10));
        s.setStatus("OPEN");
        s.setGuestCount(2);
        s.setOpenedAtUtc(LocalDateTime.now());
        s.setIdempotencyKey(key);
        s.setOrigin("CLOUD");
        roomSessionMapper.insert(s);
        return s.getId();
    }

    private <R> R in(long tenant, long store, Supplier<R> supplier) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, supplier));
    }

    private <R> R tenant(long tenant, Supplier<R> supplier) {
        return TenantUtils.execute(tenant, supplier::get);
    }

    private static void assertCode(int code, Runnable r) {
        ServiceException e = assertThrows(ServiceException.class, r::run);
        assertEquals(code, e.getCode(), e.getMessage());
    }

    @Test
    void roomTokenOnlyGrantsItsOwnSession() {
        String token = tenant(T1, () -> tokenService.issueRoomToken(STORE_A, ROOM_A, sessionA, null, null)).token();
        MiniTokenService.RoomPrincipal p = tenant(T1, () -> tokenService.requireRoom(token));
        assertEquals(sessionA, p.sessionId(), "令牌只指向签发时的会话");
        assertEquals(ROOM_A, p.roomId());
        assertEquals(STORE_A, p.storeId());
        assertNotEquals(sessionB, p.sessionId());
    }

    @Test
    void forgedStoreInTokenIsRejected() {
        String token = tenant(T1, () -> tokenService.issueRoomToken(STORE_A, ROOM_A, sessionA, null, null)).token();
        String[] parts = token.split("\\.");
        String forged = parts[0] + "." + MiniCodes.base62(STORE_B) + "." + parts[2];
        assertCode(ROOM_TOKEN_INVALID.getCode(), () -> tenant(T1, () -> tokenService.requireRoom(forged)));
        assertCode(ROOM_TOKEN_INVALID.getCode(), () -> tenant(T1, () -> tokenService.requireRoom("r.x.y")));
        assertCode(ROOM_TOKEN_MISSING.getCode(), () -> tenant(T1, () -> tokenService.requireRoom(" ")));
    }

    @Test
    void otherTenantCannotUseToken() {
        String token = tenant(T1, () -> tokenService.issueRoomToken(STORE_A, ROOM_A, sessionA, null, null)).token();
        assertCode(ROOM_TOKEN_INVALID.getCode(), () -> tenant(T2, () -> tokenService.requireRoom(token)));
    }

    @Test
    void sessionEndedInvalidatesAndRevokesToken() {
        String token = tenant(T1, () -> tokenService.issueRoomToken(STORE_A, ROOM_A, sessionA, null, null)).token();
        in(T1, STORE_A, () -> roomSessionMapper.updateStatus(sessionA, "OPEN", "SETTLING"));
        assertEquals(sessionA, tenant(T1, () -> tokenService.requireRoom(token)).sessionId(), "结账中仍有效（顾客要看账单、付款）");
        in(T1, STORE_A, () -> roomSessionMapper.updateStatus(sessionA, "SETTLING", "CLOSED"));
        assertCode(ROOM_TOKEN_SESSION_ENDED.getCode(), () -> tenant(T1, () -> tokenService.requireRoom(token)));
        // 已吊销：即使会话"恢复"（不可能，但防御）也不再有效
        in(T1, STORE_A, () -> roomSessionMapper.updateStatus(sessionA, "CLOSED", "OPEN"));
        assertCode(ROOM_TOKEN_INVALID.getCode(), () -> tenant(T1, () -> tokenService.requireRoom(token)));
    }

    @Test
    void mergedOrCancelledSessionEndsToken() {
        String token = tenant(T1, () -> tokenService.issueRoomToken(STORE_B, 2002L, sessionB, null, null)).token();
        in(T1, STORE_B, () -> roomSessionMapper.updateStatus(sessionB, "OPEN", "MERGED"));
        assertCode(ROOM_TOKEN_SESSION_ENDED.getCode(), () -> tenant(T1, () -> tokenService.requireRoom(token)));
    }

    @Test
    void expiredTokenRejected() {
        String token = tenant(T1, () -> tokenService.issueRoomToken(STORE_A, ROOM_A, sessionA, null, null)).token();
        tradeClock.advance(Duration.ofHours(13));
        assertCode(ROOM_TOKEN_INVALID.getCode(), () -> tenant(T1, () -> tokenService.requireRoom(token)));
    }

    @Test
    void memberTokenTenantIsolatedAndRevocable() {
        String token = tenant(T1, () -> tokenService.issueMemberToken("wx", "o1", null, null, null)).token();
        MiniTokenService.MemberPrincipal p = tenant(T1, () -> tokenService.requireMember(token));
        assertEquals("o1", p.openId());
        assertCode(MEMBER_TOKEN_INVALID.getCode(), () -> tenant(T2, () -> tokenService.requireMember(token)));
        assertCode(MEMBER_TOKEN_INVALID.getCode(), () -> tenant(T1, () -> tokenService.requireMember("m.bad")));
        assertNull(tenant(T1, () -> tokenService.optionalMember(null)));
        tenant(T1, () -> {
            tokenService.revokeMember(p.tokenId());
            return null;
        });
        assertCode(MEMBER_TOKEN_INVALID.getCode(), () -> tenant(T1, () -> tokenService.requireMember(token)));
    }

    @Test
    void memberLinkedToRoomToken() {
        MiniTokenService.MemberPrincipal member = new MiniTokenService.MemberPrincipal(T1, 7L, "wx", "open-1", null, 8L, 9L);
        String token = tenant(T1, () -> tokenService.issueRoomToken(STORE_A, ROOM_A, sessionA, null, member)).token();
        MiniTokenService.RoomPrincipal p = tenant(T1, () -> tokenService.requireRoom(token));
        assertEquals(9L, p.memberId());
        assertEquals("open-1", p.openId());
    }

}
