package cn.iocoder.yudao.module.app.framework;

import java.nio.charset.StandardCharsets;

/** 扫码连 Wi-Fi 的二维码内容（手机相机通用格式）：WIFI:T:WPA;S:名称;P:密码;H:true;; */
public final class WifiQr {

    private WifiQr() {
    }

    /** @param password 空 = 无密码网络 */
    public static String text(String ssid, String password, boolean hidden) {
        boolean open = password == null || password.isEmpty();
        return "WIFI:T:" + (open ? "nopass" : "WPA") + ";S:" + escape(ssid) + ";"
                + (open ? "" : "P:" + escape(password) + ";") + (hidden ? "H:true;" : "") + ";";
    }

    /** 反斜杠、分号、逗号、冒号、双引号前加反斜杠 */
    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (char c : s.toCharArray()) {
            if ("\\;,:\"".indexOf(c) >= 0) {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 名称 1–32 字节（802.11 限制），不含控制字符 */
    public static boolean validSsid(String ssid) {
        return ssid != null && !ssid.isBlank() && ssid.getBytes(StandardCharsets.UTF_8).length <= 32
                && ssid.chars().noneMatch(Character::isISOControl);
    }

    /** WPA 口令：8–63 位可打印 ASCII */
    public static boolean validWpaPassword(String password) {
        return password != null && password.length() >= 8 && password.length() <= 63
                && password.chars().allMatch(c -> c >= 32 && c <= 126);
    }

}
