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

}
