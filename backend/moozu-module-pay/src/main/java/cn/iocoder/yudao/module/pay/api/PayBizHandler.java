package cn.iocoder.yudao.module.pay.api;

/**
 * 业务收款扩展点：没有账单的收款（如预订定金）由业务模块实现，与账单收款用同一张支付单、同一套下单 / 回调验签 / 补单 / 对账。
 * 调用时已在支付单所属租户、门店上下文，不在事务里（实现自己开事务）。
 */
public interface PayBizHandler {

    /** 业务类型（moozu_pay_order.biz_type） */
    String bizType();

    /**
     * 通道已确认收款（金额 = 支付单金额）：记业务到账。必须按支付单号幂等（回调重放、补单会重复调用）。
     * 业务已不能接受这笔钱时抛 {@link cn.iocoder.yudao.framework.common.exception.ServiceException}，支付模块原路全额退款；
     * 其他异常视为临时失败，由补单重试。
     */
    void onPaid(Long bizId, String orderNo, String channel, long amount);

    /** 每日对账：已入账的支付单与业务记录是否一致；一致返回 null，否则返回原因 */
    String reconcile(Long bizId, String orderNo, long amount, String refundStatus);

}
