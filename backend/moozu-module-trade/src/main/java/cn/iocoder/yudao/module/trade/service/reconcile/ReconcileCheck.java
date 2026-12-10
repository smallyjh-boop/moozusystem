package cn.iocoder.yudao.module.trade.service.reconcile;

import java.time.LocalDate;
import java.util.List;

/**
 * 每日对账的扩展检查（扩展点）：{@link ReconcileService#daily} 在交易自身的检查之后依次调用，
 * 实现把发现的不一致追加到 mismatches（如支付模块：通道已收款未入账、团购已核销未入账、退款累计超过原收款）。
 * 调用时处于门店上下文；实现只读。
 */
public interface ReconcileCheck {

    void check(LocalDate businessDate, List<String> mismatches);

}
