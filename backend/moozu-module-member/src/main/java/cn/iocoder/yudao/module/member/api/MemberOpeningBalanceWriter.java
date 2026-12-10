package cn.iocoder.yudao.module.member.api;

/**
 * 扩展点：老系统导入时写储值期初流水（会员模块不依赖交易，由交易模块实现）。
 * 在调用方事务内执行，门店上下文为导入批次的目标门店（币种取该门店）。
 */
public interface MemberOpeningBalanceWriter {

    /**
     * 写期初流水（幂等：同一幂等键只入账一次）。
     *
     * @return 储值流水编号
     */
    Long writeOpeningInTransaction(Long memberId, long principal, long bonus, String idempotencyKey);

}
