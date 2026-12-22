package cn.iocoder.yudao.module.trade.dal.mysql;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 断网收银重放用的账单头条件更新（表 moozu_bill，租户 / 门店拦截器照常生效）。单独成一个 Mapper，见 OfflineBillService。
 */
@Mapper
public interface OfflineBillMapper {

    /** 占号并把应收改为店内实际结算的金额：只在结账中、且不低于已收时成功 */
    @Update("UPDATE moozu_bill SET item_seq = item_seq + 1, amount_due = #{due} WHERE id = #{id} AND status = 'SETTLING' "
            + "AND paid_amount <= #{due}")
    int adjustDue(@Param("id") Long id, @Param("due") long due);

    /** 占号并锁账单头：结账中或已结清（断网期间店内已收的现金补记） */
    @Update("UPDATE moozu_bill SET item_seq = item_seq + 1 WHERE id = #{id} AND status IN ('SETTLING', 'PAID')")
    int lockForOfflineCash(@Param("id") Long id);

    /** 补记现金（已持有行锁）：应收同时增加多收的部分，保持"实收不超过应收" */
    @Update("UPDATE moozu_bill SET amount_due = amount_due + #{extra}, paid_amount = paid_amount + #{amount} "
            + "WHERE id = #{id} AND status IN ('SETTLING', 'PAID') AND paid_amount + #{amount} <= amount_due + #{extra}")
    int addOfflineCash(@Param("id") Long id, @Param("amount") long amount, @Param("extra") long extra);

}
