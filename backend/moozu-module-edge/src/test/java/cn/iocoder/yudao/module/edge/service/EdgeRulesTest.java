package cn.iocoder.yudao.module.edge.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes;
import cn.iocoder.yudao.module.edge.framework.GatewayAuthenticator;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** 不依赖数据库的规则：网关签名（与 Go 网关、Python 演练脚本同一算法）、离线白名单、重放时钟 */
class EdgeRulesTest {

    @Test
    void signatureMatchesKnownVector() {
        // 向量由 Python hmac 独立计算，Go 网关原型 gateway-poc 的测试用同一向量
        assertEquals("72f13ce24c92d57710e6772208fb8796227e5a34a3fe966f5c5120882ab43bbd",
                GatewayAuthenticator.sign("k", "gw-01", 123L, "7", 1_700_000_000_000L, "post",
                        "/admin-api/trade/session/open"));
    }

    private static EdgeSyncService.Command cmd(String type) {
        EdgeSyncService.Command c = new EdgeSyncService.Command();
        c.setType(type);
        return c;
    }

    @Test
    void offlineWhitelist() {
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(cmd("OPEN")));
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(cmd("SETTLE")));
        EdgeSyncService.Command item = cmd("ADD_ITEM");
        item.setItemType("PRODUCT");
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(item));
        item.setItemType("ADJUST");
        assertNotAllowed(item);
        EdgeSyncService.Command pay = cmd("PAY");
        pay.setMethod("CASH");
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(pay));
        pay.setMethod("STORED_VALUE");
        assertNotAllowed(pay);
        assertNotAllowed(cmd("COUPON_REDEEM"));
        assertNotAllowed(cmd("TRANSFER"));
    }

    private static void assertNotAllowed(EdgeSyncService.Command c) {
        ServiceException e = assertThrows(ServiceException.class, () -> EdgeSyncService.checkWhitelist(c));
        assertEquals(EdgeErrorCodes.OFFLINE_COMMAND_NOT_ALLOWED.getCode(), e.getCode());
    }

    @Test
    void replayClockIsScopedToCall() {
        TradeClock clock = new TradeClock();
        Instant at = Instant.parse("2026-12-10T12:00:00.123Z");
        assertEquals(at, clock.callAt(at, clock::now));
        assertNotEquals(at, clock.now());
    }

    @Test
    void offlineWhitelistClockAndService() {
        EdgeSyncService.Command dispatch = cmd("CLOCK_DISPATCH");
        dispatch.setIdempotencyKey("c1");
        dispatch.setClockRef("c1");
        dispatch.setTechnicianId(1L);
        dispatch.setSeatId(2L);
        dispatch.setItemId(3L);
        dispatch.setDispatchType("ROTATION");
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(dispatch));
        dispatch.setDispatchType("VIP");
        assertInvalid(dispatch);
        dispatch.setDispatchType("REQUESTED");
        dispatch.setClockRef("other");
        assertInvalid(dispatch); // 派钟幂等键必须 = clockRef（在线 / 离线派的钟都按它定位）

        EdgeSyncService.Command ext = cmd("CLOCK_EXTEND");
        ext.setIdempotencyKey("e1");
        ext.setExtensionRef("e1");
        ext.setUnits(1);
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(ext));
        ext.setUnits(11);
        assertInvalid(ext);
        assertInvalid(cmd("CLOCK_CONFIRM")); // 缺 extensionRef

        EdgeSyncService.Command order = cmd("SVC_ORDER");
        order.setIdempotencyKey("o1");
        assertInvalid(order); // 缺 lines
        EdgeSyncService.Line line = new EdgeSyncService.Line();
        line.setSkuId(9L);
        order.setLines(java.util.List.of(line));
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(order));
        order.setChannel("WECHAT");
        assertInvalid(order);
        order.setChannel("GUEST");
        order.setIdempotencyKey("g:1:x");
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(order)); // G2：顾客断网点单沿用云端顾客点单的键（按键去重）
        order.setIdempotencyKey("g:L:client-key_1");
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(order)); // 断网期间本地开台的会话
        order.setIdempotencyKey("g:1:bad key");
        assertInvalid(order);
        order.setIdempotencyKey("g:x:k");
        assertInvalid(order);
        order.setChannel("STAFF");
        order.setIdempotencyKey("g:1:x");
        assertInvalid(order); // 员工点单不能用顾客点单的键

        EdgeSyncService.Command work = cmd("CLOCK_WORK");
        work.setTechnicianId(1L);
        work.setWorkStatus("BUSY");
        assertInvalid(work);
        work.setWorkStatus("OFF");
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(work));

        // 退钟、撤回加钟等不在离线白名单
        assertNotAllowed(cmd("CLOCK_CANCEL"));
        assertNotAllowed(cmd("SVC_WINE_TAKE"));
    }

    private static void assertInvalid(EdgeSyncService.Command c) {
        ServiceException e = assertThrows(ServiceException.class, () -> EdgeSyncService.checkWhitelist(c));
        assertEquals(EdgeErrorCodes.COMMAND_INVALID.getCode(), e.getCode());
    }


    @Test
    void depositPayAndMirrorRef() {
        EdgeSyncService.Command pay = cmd("PAY");
        pay.setMethod("RSV_DEPOSIT");
        assertInvalid(pay); // 缺 reservationId
        pay.setReservationId(7L);
        assertDoesNotThrow(() -> EdgeSyncService.checkWhitelist(pay));

        EdgeSyncService.Command open = cmd("OPEN");
        open.setSessionRef("c123");
        assertInvalid(open); // c<编号> 只表示云端已有的会话，不能拿来开台
    }

    @Test
    void sessionRefResolution() {
        cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper mapper =
                org.mockito.Mockito.mock(cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper.class);
        cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO byId = new cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO();
        byId.setId(123L);
        cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO byKey = new cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO();
        byKey.setId(456L);
        org.mockito.Mockito.when(mapper.selectById(123L)).thenReturn(byId);
        org.mockito.Mockito.when(mapper.selectByIdempotencyKey("uuid")).thenReturn(byKey);
        // 有人把开台幂等键取成 c123 也不会把别的会话指过去：c<编号> 永远按编号
        org.mockito.Mockito.when(mapper.selectByIdempotencyKey("c123")).thenReturn(byKey);

        EdgeSyncService.Command c = cmd("PAY");
        c.setSessionRef("c123");
        assertEquals(123L, EdgeSyncService.resolveSession(mapper, c));
        c.setSessionId(999L);
        assertThrows(ServiceException.class, () -> EdgeSyncService.resolveSession(mapper, c)); // 编号不一致
        c.setSessionId(null);
        c.setSessionRef("c124"); // 不存在 / 别的门店（被租户、门店拦截器过滤掉）
        assertThrows(ServiceException.class, () -> EdgeSyncService.resolveSession(mapper, c));
        c.setSessionRef("uuid");
        assertEquals(456L, EdgeSyncService.resolveSession(mapper, c));
    }

}
