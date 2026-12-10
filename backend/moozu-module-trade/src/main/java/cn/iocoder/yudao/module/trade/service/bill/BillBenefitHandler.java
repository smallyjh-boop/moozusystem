package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;

/**
 * 账单权益抵扣的归还扩展点：权益明细（次卡 CARD、优惠券 COUPON、积分 POINTS）被撤销或随"取消结账"冲销时，
 * 在同一事务内调用对应类型的实现，归还次数 / 券 / 积分。
 *
 * 实现必须幂等（同一权益明细只归还一次，例如按 "release:" + 明细幂等键记流水）。
 */
public interface BillBenefitHandler {

    /** 处理的明细类型：CARD / COUPON / POINTS */
    String benefitType();

    /**
     * @param benefitItem 被冲销的权益明细（负数行）
     */
    void release(BillItemDO benefitItem);

}
