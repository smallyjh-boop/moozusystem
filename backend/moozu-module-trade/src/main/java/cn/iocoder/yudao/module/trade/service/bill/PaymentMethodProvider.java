package cn.iocoder.yudao.module.trade.service.bill;

import java.util.Set;

/**
 * 收款方式提供者（扩展点）：交易模块只内置现金、储值；微信、支付宝、团购、挂账等由各自模块实现本接口登记方式编码，
 * 再经 {@link BillService#payExternal} 写入账单收款。交易模块不依赖实现模块。
 *
 * 调用 payExternal 的模块负责确认款项真实到账（通道回调验签 / 主动查询成功、平台核销成功等），交易模块只做
 * 账单侧的防超付、幂等与状态流转。方式编码不超过 16 个字符（moozu_bill_payment.method）。
 */
public interface PaymentMethodProvider {

    /** 本模块登记的收款方式编码，如 WECHAT、ALIPAY、GROUPON_MT */
    Set<String> methods();

}
