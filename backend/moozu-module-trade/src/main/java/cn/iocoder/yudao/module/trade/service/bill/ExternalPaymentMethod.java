package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;

/**
 * 收款方式扩展点：交易模块之外的模块提供的收款方式（如企业挂账 CORPORATE_CREDIT、预订定金抵扣 RSV_DEPOSIT），
 * 经 {@link BillService#payWithExtension} 收款。交易模块不依赖提供方模块。
 *
 * 调用时机：在收款事务内，账单已付金额已条件原子累加（防超付）、收款记录已插入之后，"账单结清"判断之前。
 * 实现抛出任何异常（如额度不足）即整个收款回滚。实现必须用条件原子更新扣减自己的额度 / 余额，并按收款幂等键去重。
 */
public interface ExternalPaymentMethod {

    /** 收款方式编码（写入 moozu_bill_payment.method，varchar(16)，最长 16 个字符），不得与 CASH / STORED_VALUE 重复 */
    String method();

    /**
     * @param bill    账单（已加行锁）
     * @param payment 刚插入的收款记录（含 id、金额、幂等键、营业日）
     * @param payload 调用方传入的业务参数（由实现自行解释，如挂账单位 + 签单人）
     */
    void onPay(BillDO bill, BillPaymentDO payment, Object payload);

}
