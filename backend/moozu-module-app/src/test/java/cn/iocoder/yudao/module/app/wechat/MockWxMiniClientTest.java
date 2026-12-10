package cn.iocoder.yudao.module.app.wechat;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MockWxMiniClientTest {

    final MockWxMiniClient client = new MockWxMiniClient(new MiniAppProperties());

    @Test
    void sameCodePersonGivesSameOpenId() {
        WxMiniClient.Session a = client.code2Session("u:alice");
        WxMiniClient.Session b = client.code2Session("u:alice");
        WxMiniClient.Session c = client.code2Session("u:bob");
        assertEquals(a, b);
        assertNotEquals(a.openId(), c.openId());
        assertTrue(a.openId().startsWith("mock-o-"));
        assertNotNull(a.unionId());
        assertThrows(ServiceException.class, () -> client.code2Session("invalid-x"));
        assertThrows(ServiceException.class, () -> client.code2Session(" "));
    }

    @Test
    void phoneCode() {
        assertEquals(new WxMiniClient.Phone("86", "13800000001"), client.getPhoneNumber("phone:13800000001"));
        assertEquals(new WxMiniClient.Phone("66", "812345678"), client.getPhoneNumber("phone:+66-812345678"));
        WxMiniClient.Phone p = client.getPhoneNumber("anything");
        assertTrue(p.purePhoneNumber().matches("139\\d{8}"), p.purePhoneNumber());
        assertThrows(ServiceException.class, () -> client.getPhoneNumber("invalid"));
    }

    @Test
    void qrPlaceholderIsPng() {
        byte[] png = client.getUnlimitedQrCode("1.2.abcdefghijklmnopqrstu", "pages/index/index", 430);
        assertEquals((byte) 0x89, png[0]);
        assertEquals('P', png[1]);
    }

}
