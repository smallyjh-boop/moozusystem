package cn.iocoder.yudao.module.member.service;

/**
 * 手机号脱敏：界面默认只显示脱敏号码（138****0000）。输入为 MobileCrypto 规范化后的"区号-号码"。
 * 中国大陆号码不带区号前缀；其他地区加 "+区号 " 前缀。
 */
public final class MobileMasker {

    private MobileMasker() {
    }

    public static String mask(String normalized) {
        if (normalized == null) {
            return null;
        }
        int dash = normalized.indexOf('-');
        String cc = dash > 0 ? normalized.substring(0, dash) : "";
        String number = dash >= 0 ? normalized.substring(dash + 1) : normalized;
        String masked;
        if (number.length() >= 7) {
            masked = number.substring(0, 3) + "****" + number.substring(number.length() - 4);
        } else if (number.length() >= 3) {
            masked = number.charAt(0) + "***" + number.substring(number.length() - 2);
        } else {
            masked = "****";
        }
        return cc.isEmpty() || "86".equals(cc) ? masked : "+" + cc + " " + masked;
    }

}
