package cn.iocoder.yudao.module.audit.service.auth;

import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.OpType;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import java.util.stream.Collectors;

/** 授权码生成与摘要、操作类型解析（纯函数，便于单元测试） */
public final class AuthCodes {

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Map<OpType, String> LABELS = Map.of(
            OpType.DISCOUNT, "折扣", OpType.GIFT, "赠送", OpType.VOID_ITEM, "冲销", OpType.FREE_BILL, "免单",
            OpType.PRICE_CHANGE, "改价", OpType.SESSION_CANCEL, "误开台超时取消", OpType.CLOCK_REFUND, "超时退钟");

    private AuthCodes() {
    }

    /** 随机数字授权码（定长，允许前导 0） */
    public static String newCode(int digits) {
        StringBuilder sb = new StringBuilder(digits);
        for (int i = 0; i < digits; i++) {
            sb.append(RANDOM.nextInt(10));
        }
        return sb.toString();
    }

    /** 授权码摘要：HMAC-SHA256(pepper, tenant:store:code)，小写十六进制 64 位 */
    public static String digest(String pepper, Long tenantId, Long storeId, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] out = mac.doFinal((tenantId + ":" + storeId + ":" + code.trim()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String label(OpType op) {
        return LABELS.getOrDefault(op, op.name());
    }

    /** "DISCOUNT,GIFT" → 集合；空串返回空集；非法值抛 IllegalArgumentException */
    public static Set<OpType> parse(String opTypes) {
        if (opTypes == null || opTypes.isBlank()) {
            return EnumSet.noneOf(OpType.class);
        }
        return Arrays.stream(opTypes.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(OpType::valueOf).collect(Collectors.toCollection(() -> EnumSet.noneOf(OpType.class)));
    }

    public static String join(Collection<OpType> ops) {
        return ops.stream().sorted().map(Enum::name).collect(Collectors.joining(","));
    }

    /** 金额展示：按币种小数位（CNY 12.50，JPY 1250） */
    public static String money(long amount, String currency) {
        int digits = 2;
        try {
            if (currency != null) {
                digits = Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
            }
        } catch (IllegalArgumentException ignored) {
            // 未知币种按 2 位
        }
        if (digits == 0) {
            return String.valueOf(amount);
        }
        java.math.BigDecimal v = java.math.BigDecimal.valueOf(amount, digits);
        return v.toPlainString();
    }

}
