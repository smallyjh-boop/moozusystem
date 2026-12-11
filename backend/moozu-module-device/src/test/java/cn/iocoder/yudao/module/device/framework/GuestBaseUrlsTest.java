package cn.iocoder.yudao.module.device.framework;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 网关店内访问地址（G2）：只接受 / 只下发私网 IPv4 字面地址 */
class GuestBaseUrlsTest {

    @Test
    void onlyPrivateIpv4() {
        assertEquals("http://192.168.1.2:8090", GuestBaseUrls.normalize("http://192.168.1.2:8090"));
        assertEquals("http://192.168.1.2:8090", GuestBaseUrls.normalize(" http://192.168.1.2:8090/ "));
        assertEquals("http://10.0.0.5", GuestBaseUrls.normalize("HTTP://10.0.0.5"));
        assertEquals("https://172.16.0.1:443", GuestBaseUrls.normalize("https://172.16.0.1:443"));
        assertEquals("http://172.31.255.255:1", GuestBaseUrls.normalize("http://172.31.255.255:1"));
        for (String bad : new String[]{null, "", "http://172.32.0.1:8090", "http://172.15.0.1", "http://8.8.8.8:8090",
                "http://127.0.0.1:8090", "http://192.0.2.2:48196", "http://169.254.1.1", "http://gw.local:8090",
                "http://192.168.1.2.evil.com", "ftp://192.168.1.2", "javascript:alert(1)", "http://192.168.1.2:8090/x",
                "http://u:p@192.168.1.2", "http://192.168.1.2/?a=1", "http://192.168.1.2/#x", "http://192.168.1.256",
                "http://[fd00::1]:8090", "http://192.168.1.2:0", "http://" + "1".repeat(130)}) {
            assertNull(GuestBaseUrls.normalize(bad), "应拒绝：" + bad);
        }
    }

}
