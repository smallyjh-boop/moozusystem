package cn.iocoder.yudao.module.roomsvc.service.deposit;

/**
 * 线上定金（顾客小程序经收银统一支付通道付的）整笔原路退款扩展点，由顾客侧聚合模块接到收银模块；本模块不依赖收银。
 */
public interface OnlineDepositRefunder {

    /** 是否由它收的（预订的 deposit_method，如 WECHAT） */
    boolean supports(String depositMethod);

    /** 第一步：在预订状态变更的同一事务里登记退款（幂等） */
    void begin(String paymentRef, String reason);

    /** 第二步：事务提交后真正调通道；失败由定时任务重试，不抛异常 */
    void run(String paymentRef);

}
