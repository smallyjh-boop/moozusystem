package cn.iocoder.yudao.framework.rules;

import java.math.BigInteger;

/**
 * 金额运算：一律 long（最小货币单位），禁止浮点。
 * 乘除使用大数中间值，避免 price*minutes、amount*bps 这类中间乘积溢出 int64；
 * 最终结果超出 int64 时报 OVERFLOW，绝不回绕。
 */
public final class Money {
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private Money() {}

    /** round_half_up(a * b / c)，要求 a,b >= 0, c > 0。 */
    public static long mulDivHalfUp(long a, long b, long c) {
        if (a < 0 || b < 0 || c <= 0) {
            throw new RuleException("INVALID_INPUT", "mulDivHalfUp requires a,b >= 0 and c > 0");
        }
        BigInteger num = BigInteger.valueOf(a).multiply(BigInteger.valueOf(b));
        BigInteger bc = BigInteger.valueOf(c);
        BigInteger q = num.add(bc.shiftRight(1)).divide(bc); // c/2 向下取整：c 为偶数时即"恰好 .5 进位"
        if (q.compareTo(LONG_MAX) > 0) {
            throw new RuleException("OVERFLOW", "amount exceeds int64");
        }
        return q.longValueExact();
    }

    public static long add(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException e) {
            throw new RuleException("OVERFLOW", "amount exceeds int64", e);
        }
    }

    public static long sub(long a, long b) {
        try {
            return Math.subtractExact(a, b);
        } catch (ArithmeticException e) {
            throw new RuleException("OVERFLOW", "amount exceeds int64", e);
        }
    }
}
