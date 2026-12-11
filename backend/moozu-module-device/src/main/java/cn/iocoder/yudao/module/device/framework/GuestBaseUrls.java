package cn.iocoder.yudao.module.device.framework;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

/**
 * 网关店内访问地址（G2）：网关随设备通道轮询上报，顾客扫包房码时随断网点单凭证下发。
 * 只接受 / 只下发私网 IPv4 字面地址（10/8、172.16/12、192.168/16）：顾客手机连店内 Wi-Fi 访问，
 * 微信小程序局域网通信也只允许与手机同网段的 IP（不校验域名白名单、可用 http）。主机名、公网、回环、带路径的一律不要。
 */
public final class GuestBaseUrls {

    private static final Pattern IPV4 = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
    public static final int MAX_LEN = 128;

    private GuestBaseUrls() {
    }

    /** 规范化为 scheme://ip[:port]；不是私网 IPv4 的 http(s) 地址返回 null */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_LEN) {
            return null;
        }
        URI u;
        try {
            u = new URI(raw.trim());
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = u.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return null;
        }
        if (u.getRawUserInfo() != null || u.getRawQuery() != null || u.getRawFragment() != null
                || (u.getRawPath() != null && !u.getRawPath().isEmpty() && !"/".equals(u.getRawPath()))) {
            return null;
        }
        String host = u.getHost();
        if (host == null || !isPrivateIpv4(host)) {
            return null;
        }
        int port = u.getPort();
        if (port == 0 || port > 65535) {
            return null;
        }
        return scheme.toLowerCase() + "://" + host + (port > 0 ? ":" + port : "");
    }

    public static boolean isPrivateIpv4(String host) {
        var m = IPV4.matcher(host);
        if (!m.matches()) {
            return false;
        }
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            o[i] = Integer.parseInt(m.group(i + 1));
            if (o[i] > 255) {
                return false;
            }
        }
        return o[0] == 10 || (o[0] == 172 && o[1] >= 16 && o[1] <= 31) || (o[0] == 192 && o[1] == 168);
    }

}
