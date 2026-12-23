package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;

import java.util.List;

/**
 * 开始结账 / 取消结账扩展点（交易模块不依赖实现方）。例：包房服务在开始结账后自动抵扣预订定金，取消结账前自动退回抵扣。
 */
public interface BillSettleHook {

    /**
     * 应收已冻结之后调用（门店上下文）。实现只做"能做就做"的事，条件不满足直接返回；抛异常只记日志、不影响结账。
     *
     * @param sessionIds 结账会话及并入它的会话
     */
    void afterSettleStarted(BillDO bill, List<Long> sessionIds);

    /**
     * 取消结账、抵扣 / 撤销权益（次卡、券、积分）的事务内、检查"已有收款"之前调用，已持有账单行锁：
     * 把自动记上的收款（如预订定金）先撤回。权益变动提交后会再调一次 {@link #afterSettleStarted} 重新抵上。
     */
    default void beforeUnpaidChange(BillDO bill) {
    }

}
