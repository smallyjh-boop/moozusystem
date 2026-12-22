package cn.iocoder.yudao.module.device.framework;

import cn.hutool.core.util.StrUtil;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/** 两个外网出口地址是不是同一个地点：IPv4 完全相同，IPv6 前 64 位相同（同一局域网各设备后半段不同）。只用于体验判断，不作鉴权 */
public final class SameSite {

    private SameSite() {
    }

    public static boolean same(String a, String b) {
        byte[] x = parse(a);
        byte[] y = parse(b);
        if (x == null || y == null) {
            return false;
        }
        if (loopback(a) && loopback(b)) {
            return true;
        }
        return x.length == y.length && Arrays.equals(Arrays.copyOf(x, x.length == 16 ? 8 : 4), Arrays.copyOf(y, y.length == 16 ? 8 : 4));
    }

    private static boolean loopback(String ip) {
        try {
            return InetAddress.getByName(ip).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    private static byte[] parse(String ip) {
        // 只接受字面地址，避免把主机名拿去做域名解析
        if (StrUtil.isBlank(ip) || !ip.matches("[0-9a-fA-F:.]+") || !(ip.contains(":") || ip.matches("(\\d{1,3}\\.){3}\\d{1,3}"))) {
            return null;
        }
        try {
            return InetAddress.getByName(ip).getAddress();
        } catch (UnknownHostException e) {
            return null;
        }
    }

}
