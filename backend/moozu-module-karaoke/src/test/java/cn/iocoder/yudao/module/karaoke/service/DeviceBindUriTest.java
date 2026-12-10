package cn.iocoder.yudao.module.karaoke.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 登记二维码内容：与播放盒外壳 BoxConfig.parseBindCode（BoxConfigTest 用同一个字符串）一致 */
class DeviceBindUriTest {

    @Test
    void encodesAllFieldsAndSkipsBlank() {
        assertEquals("moozubox://bind?base=http%3A%2F%2F192.168.1.10%3A48080&tenant=101&store=202&device=BOX-V301"
                        + "&secret=abcdef0123456789abcdef0123456789&room=V%20301",
                KaraokeDeviceService.bindUri("http://192.168.1.10:48080", 101L, 202L, "BOX-V301",
                        "abcdef0123456789abcdef0123456789", "V 301"));
        assertEquals("moozubox://bind?tenant=1&store=2&device=B1&secret=ab",
                KaraokeDeviceService.bindUri(null, 1L, 2L, "B1", "ab", " "));
    }

}
