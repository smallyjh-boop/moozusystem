package cn.iocoder.yudao.module.app.framework;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WifiQrTest {

    @Test
    void textAndEscape() {
        assertEquals("WIFI:T:WPA;S:MOOZU-Guest;P:12345678;;", WifiQr.text("MOOZU-Guest", "12345678", false));
        assertEquals("WIFI:T:nopass;S:免费 WiFi;H:true;;", WifiQr.text("免费 WiFi", "", true));
        assertEquals("WIFI:T:WPA;S:a\\;b\\,c\\:d;P:\\\\p\\\"w;x\\:1".replace("w;x", "w\\;x") + ";;",
                WifiQr.text("a;b,c:d", "\\p\"w;x:1", false));
    }

    @Test
    void validation() {
        assertTrue(WifiQr.validSsid("一二三四五六七八九十"));
        assertFalse(WifiQr.validSsid("一二三四五六七八九十一"), "33 字节");
        assertFalse(WifiQr.validSsid(" "));
        assertFalse(WifiQr.validSsid("a\nb"));
        assertTrue(WifiQr.validWpaPassword("a b;c\\d\""));
        assertFalse(WifiQr.validWpaPassword("1234567"));
        assertFalse(WifiQr.validWpaPassword("密码密码密码密码"));
        assertFalse(WifiQr.validWpaPassword(null));
    }

}
