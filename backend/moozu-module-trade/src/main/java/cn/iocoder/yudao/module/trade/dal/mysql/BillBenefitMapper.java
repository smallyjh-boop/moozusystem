package cn.iocoder.yudao.module.trade.dal.mysql;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 账单权益抵扣用的账单头条件更新（表 moozu_bill，实体 BillDO，租户 / 门店拦截器照常生效）。
 * 单独成一个 Mapper，避免与 BillMapper 的其他改动冲突。
 */
@Mapper
public interface BillBenefitMapper {

    /** 占号并锁账单：只有结账中且尚未收款的账单可以抵扣 / 撤销抵扣 */
    @Update("UPDATE moozu_bill SET item_seq = item_seq + 1 WHERE id = #{id} AND status = 'SETTLING' AND paid_amount = 0")
    int lockForBenefit(@Param("id") Long id);

    /** 应收扣减（已持有行锁）：不能扣成负数 */
    @Update("UPDATE moozu_bill SET amount_due = amount_due - #{amount} WHERE id = #{id} AND status = 'SETTLING' "
            + "AND paid_amount = 0 AND amount_due >= #{amount}")
    int subtractDue(@Param("id") Long id, @Param("amount") long amount);

    /** 撤销抵扣：应收加回 */
    @Update("UPDATE moozu_bill SET amount_due = amount_due + #{amount} WHERE id = #{id} AND status = 'SETTLING' AND paid_amount = 0")
    int addDue(@Param("id") Long id, @Param("amount") long amount);

}
