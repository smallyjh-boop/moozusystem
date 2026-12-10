package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderLineDO;
import cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes;
import cn.iocoder.yudao.module.roomsvc.service.deposit.MockDepositPaymentGateway;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 包房服务纯逻辑：二维码签名与验签、令牌、手机号脱敏、出品单文本、排他约束翻译、模拟支付回调验签 */
class SvcRulesTest {

    private SvcGuestService guest(String secret) {
        SvcGuestService s = new SvcGuestService();
        ReflectionTestUtils.setField(s, "qrSecret", secret);
        return s;
    }

    @Test
    void qrSignAndVerify() {
        SvcGuestService s = guest("k1");
        String code = s.sign(7, 11, 300, 2);
        assertTrue(code.startsWith("v1.7.11.300.2."));
        SvcGuestService.ParsedQr p = s.parse(code);
        assertNotNull(p);
        assertEquals(300, p.roomId());
        assertEquals(2, p.version());
        // 改任何一段都验签失败
        assertNull(s.parse(code.replace("v1.7.11.300.", "v1.7.11.301.")));
        assertNull(s.parse(code.replace("v1.7.", "v1.8.")));
        assertNull(s.parse(code.replace(".300.2.", ".300.3.")));
        assertNull(s.parse(code + "x"));
        assertNull(s.parse("garbage"));
        assertNull(s.parse(null));
        // 换密钥 = 所有旧码作废
        assertNull(guest("k2").parse(code));
        // 没配密钥：拒绝一切
        assertNull(guest("").parse(code));
        assertThrows(IllegalStateException.class, () -> guest("").sign(1, 1, 1, 1));
    }

    @Test
    void tokensAndHashes() {
        String a = SvcContext.newToken();
        String b = SvcContext.newToken();
        assertNotEquals(a, b);
        assertEquals(32, a.length(), "24 字节 base64url = 32 字符（192 位）");
        assertEquals(64, SvcContext.sha256(a).length());
        assertEquals(SvcContext.sha256(a), SvcContext.sha256(a));
        assertTrue(SvcContext.newNo("R", java.time.LocalDate.of(2026, 12, 10)).matches("R20261210\\d{6}"));
    }

    @Test
    void mobileMask() {
        assertEquals("139****1111", SvcContext.mask("86-13900001111"));
        assertEquals("+66 081****5678", SvcContext.mask("66-0812345678"));
        assertEquals("1***45", SvcContext.mask("86-12345"));
        assertNull(SvcContext.mask(null));
    }

    @Test
    void ticketContent() {
        RoomDO room = new RoomDO();
        room.setRoomNo("A08");
        SvcOrderDO o = new SvcOrderDO();
        o.setId(42L);
        o.setRoomId(1L);
        o.setChannel(SvcOrderDO.CHANNEL_GUEST);
        o.setRemark("少冰");
        SvcOrderLineDO l = new SvcOrderLineDO();
        l.setProductName("啤酒");
        l.setSpecName("单瓶");
        l.setQuantity(2);
        String text = SvcOrderService.ticketContent(room, o, List.of(l));
        assertTrue(text.contains("包房 A08") && text.contains("扫码") && text.contains("啤酒（单瓶） × 2") && text.contains("备注：少冰"), text);
    }

    @Test
    void exclusionViolationTranslated() {
        DataIntegrityViolationException e = new DataIntegrityViolationException("x", new SQLException("conflict", "23P01"));
        RuntimeException r = ReservationService.translateExclusion(e);
        assertInstanceOf(ServiceException.class, r);
        assertEquals(SvcErrorCodes.RESERVATION_ROOM_CONFLICT.getCode(), ((ServiceException) r).getCode());
        DataIntegrityViolationException other = new DataIntegrityViolationException("x", new SQLException("dup", "23505"));
        assertSame(other, ReservationService.translateExclusion(other));
    }

    @Test
    void localUtcConversion() {
        StoreDO store = new StoreDO();
        store.setTimezone("Asia/Shanghai");
        LocalDateTime local = LocalDateTime.of(2026, 12, 10, 20, 0);
        LocalDateTime utc = SvcContext.toUtc(store, local);
        assertEquals(LocalDateTime.of(2026, 12, 10, 12, 0), utc);
        assertEquals(local, SvcContext.toLocal(store, utc));
    }

    @Test
    void mockPayCallbackSignature() throws Exception {
        MockDepositPaymentGateway g = new MockDepositPaymentGateway();
        ReflectionTestUtils.setField(g, "mockPaySecret", "s3");
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("s3".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sign = HexFormat.of().formatHex(mac.doFinal("MOCK-1|10000".getBytes(StandardCharsets.UTF_8)));
        assertTrue(g.verify("MOCK-1", 10000, sign));
        assertFalse(g.verify("MOCK-1", 9999, sign), "金额被改");
        assertFalse(g.verify("MOCK-2", 10000, sign), "单号被改");
        assertFalse(g.verify("MOCK-1", 10000, "00"));
        ReflectionTestUtils.setField(g, "mockPaySecret", "");
        assertFalse(g.verify("MOCK-1", 10000, sign), "没配密钥拒绝一切");
        assertTrue(g.create(1, 2, 3, "R1", 100, "CNY").paymentRef().startsWith("MOCK-"));
    }

}
