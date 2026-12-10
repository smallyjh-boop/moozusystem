package cn.iocoder.yudao.module.roomsvc.service.deposit;

/**
 * 预订定金的线上支付通道（扩展点）。正式实现由收银 / 支付模块提供（微信 / 支付宝服务商模式），本模块只依赖接口；
 * 本地与端到端用 {@link MockDepositPaymentGateway}（仅 moozu.debug.mock-payment-enabled=true 时加载）。
 *
 * 支付成功由通道回调（验签后）调用 {@code ReservationService#onDepositPaid(支付单号, 金额)}，按支付单号幂等。
 */
public interface DepositPaymentGateway {

    /** 下单结果：支付单号 + 给顾客的支付链接 / 二维码内容 */
    record Intent(String paymentRef, String payUrl) {}

    /** 通道编码（写入预订 deposit_method），如 ONLINE */
    String channel();

    Intent create(long tenantId, long storeId, long reservationId, String reservationNo, long amount, String currency);

    /**
     * 退款（取消预订退定金）。
     *
     * @return true = 已退成功（同步）；false = 已受理，结果异步通知（本期按已退处理并记录）
     */
    boolean refund(String paymentRef, long amount, String currency);

}
