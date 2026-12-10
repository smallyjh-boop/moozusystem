package cn.iocoder.yudao.module.trade.service.sv;

import java.math.BigInteger;

/**
 * 储值消费时本金 / 赠送金的拆分策略（品牌配置 trade.sv.splitStrategy，默认 PROPORTIONAL）。
 * 前提：0 < amount <= principal + bonus；结果两部分都不超过对应余额、之和等于 amount。
 */
public enum SvSplitStrategy {

    /** 按当前本金 / 赠送金余额比例拆分，赠送金部分向下取整（余数记本金） */
    PROPORTIONAL,
    /** 先扣本金，不足部分扣赠送金 */
    PRINCIPAL_FIRST,
    /** 先扣赠送金，不足部分扣本金 */
    BONUS_FIRST;

    /** @return {本金部分, 赠送金部分} */
    public long[] split(long principal, long bonus, long amount) {
        long total = Math.addExact(principal, bonus);
        if (amount <= 0 || principal < 0 || bonus < 0 || amount > total) {
            throw new IllegalArgumentException("amount out of range");
        }
        long bonusPart = switch (this) {
            case PROPORTIONAL -> BigInteger.valueOf(amount).multiply(BigInteger.valueOf(bonus))
                    .divide(BigInteger.valueOf(total)).longValueExact();
            case PRINCIPAL_FIRST -> amount - Math.min(amount, principal);
            case BONUS_FIRST -> Math.min(amount, bonus);
        };
        return new long[]{amount - bonusPart, bonusPart};
    }

}
