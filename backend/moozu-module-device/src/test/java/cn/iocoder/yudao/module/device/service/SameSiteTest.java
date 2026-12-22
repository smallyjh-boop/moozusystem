package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.module.device.framework.SameSite;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SameSiteTest {

    @Test
    void sameEgressMeansInStore() {
        assertTrue(SameSite.same("203.0.113.5", "203.0.113.5"));
        assertFalse(SameSite.same("203.0.113.5", "203.0.113.6"));
        assertTrue(SameSite.same("2001:db8:1:2::1", "2001:db8:1:2:aaaa::9"));
        assertFalse(SameSite.same("2001:db8:1:2::1", "2001:db8:1:3::1"));
        assertTrue(SameSite.same("127.0.0.1", "0:0:0:0:0:0:0:1"));
        assertFalse(SameSite.same(null, "203.0.113.5"));
        assertFalse(SameSite.same("example.com", "example.com"));
        assertFalse(SameSite.same("unknown", "unknown"));
    }

}
