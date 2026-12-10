package cn.iocoder.yudao.module.marketing.benefit;

/**
 * 售卡收款扩展点：CASH（现金，只登记）、STORED_VALUE（储值扣款）由本模块实现；
 * 微信 / 支付宝等支付通道接入后（收银补全）新增实现即可，方法在售卡事务内调用。
 */
public interface CardSalePaymentProvider {

    /** 收款方式编码，如 CASH / STORED_VALUE */
    String method();

    /**
     * 收款（售卡事务内；失败抛业务异常整体回滚）。
     *
     * @param payRef 调用方传入的凭证（如外部支付单号、储值账户编号）
     * @return 收款凭证（写到卡上，便于对账）
     */
    String collect(Long memberId, long amount, String payRef, String idempotencyKey);

}
