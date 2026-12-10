package cn.iocoder.yudao.module.trade.service.sv;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** 储值扣款拆分三种策略 */
class SvSplitStrategyTest {

    @Test
    void proportional() {
        // 本金 10000 / 赠送 2000，扣 6000：赠送 6000*2000/12000 = 1000，本金 5000
        assertArrayEquals(new long[]{5000, 1000}, SvSplitStrategy.PROPORTIONAL.split(10000, 2000, 6000));
        // 赠送金向下取整，余数记本金：本金 5 / 赠送 3 扣 7，赠送 7*3/8 = 2.625 → 2
        assertArrayEquals(new long[]{5, 2}, SvSplitStrategy.PROPORTIONAL.split(5, 3, 7));
        assertArrayEquals(new long[]{1, 0}, SvSplitStrategy.PROPORTIONAL.split(2, 1, 1));
        // 扣光
        assertArrayEquals(new long[]{10000, 2000}, SvSplitStrategy.PROPORTIONAL.split(10000, 2000, 12000));
        // 大额：中间乘积超 long
        assertArrayEquals(new long[]{Long.MAX_VALUE / 2, Long.MAX_VALUE / 2},
                SvSplitStrategy.PROPORTIONAL.split(Long.MAX_VALUE / 2, Long.MAX_VALUE / 2, Long.MAX_VALUE - 1));
    }

    @Test
    void principalFirst() {
        assertArrayEquals(new long[]{6000, 0}, SvSplitStrategy.PRINCIPAL_FIRST.split(10000, 2000, 6000));
        assertArrayEquals(new long[]{10000, 1500}, SvSplitStrategy.PRINCIPAL_FIRST.split(10000, 2000, 11500));
        assertArrayEquals(new long[]{0, 300}, SvSplitStrategy.PRINCIPAL_FIRST.split(0, 2000, 300));
    }

    @Test
    void bonusFirst() {
        assertArrayEquals(new long[]{4000, 2000}, SvSplitStrategy.BONUS_FIRST.split(10000, 2000, 6000));
        assertArrayEquals(new long[]{0, 1500}, SvSplitStrategy.BONUS_FIRST.split(10000, 2000, 1500));
        assertArrayEquals(new long[]{300, 0}, SvSplitStrategy.BONUS_FIRST.split(10000, 0, 300));
    }

    @Test
    void invariantsHoldForAllStrategies() {
        Random r = new Random(42);
        for (int i = 0; i < 20_000; i++) {
            long p = r.nextInt(100_000);
            long b = r.nextInt(100_000);
            if (p + b == 0) {
                continue;
            }
            long amount = 1 + (long) (r.nextDouble() * (p + b - 1));
            for (SvSplitStrategy s : SvSplitStrategy.values()) {
                long[] parts = s.split(p, b, amount);
                assertEquals(amount, parts[0] + parts[1], s + " 合计");
                assertTrue(parts[0] >= 0 && parts[0] <= p, s + " 本金部分越界 " + p + "/" + b + "/" + amount);
                assertTrue(parts[1] >= 0 && parts[1] <= b, s + " 赠送部分越界 " + p + "/" + b + "/" + amount);
            }
        }
    }

    @Test
    void rejectsOutOfRange() {
        for (SvSplitStrategy s : SvSplitStrategy.values()) {
            assertThrows(IllegalArgumentException.class, () -> s.split(100, 0, 101));
            assertThrows(IllegalArgumentException.class, () -> s.split(100, 0, 0));
        }
    }
}
