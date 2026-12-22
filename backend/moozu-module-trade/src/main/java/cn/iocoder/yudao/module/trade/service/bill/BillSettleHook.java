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

    /** 取消结账事务内、检查"已有收款不能取消"之前调用 */
    default void beforeCancelSettle(BillDO bill) {
    }

}
