package cn.iocoder.yudao.module.trade.dal.mysql;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/**
 * 账单头：所有状态和金额变化都是条件原子更新，返回 0 表示条件不满足（状态已变或会超付）。
 */
@Mapper
public interface BillMapper extends BaseMapperX<BillDO> {

    default BillDO selectBySessionId(Long sessionId) {
        return selectOne(BillDO::getSessionId, sessionId);
    }

    default List<BillDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(BillDO::getBusinessDate, businessDate);
    }

    /**
     * 本店按营业日分页列账单（只读，B2）：可选状态、限定会话（按包房筛选时由调用方先查出该包房的会话）；新开的在前。
     * sessionIds 为空集合表示"没有匹配会话"，直接返回空页。
     */
    default PageResult<BillDO> selectPageByBusinessDate(PageParam page, LocalDate businessDate, String status,
                                                        Collection<Long> sessionIds) {
        if (sessionIds != null && sessionIds.isEmpty()) {
            return PageResult.empty();
        }
        return selectPage(page, new LambdaQueryWrapperX<BillDO>()
                .eq(BillDO::getBusinessDate, businessDate)
                .eqIfPresent(BillDO::getStatus, status)
                .inIfPresent(BillDO::getSessionId, sessionIds)
                .orderByDesc(BillDO::getId));
    }

    /** 只锁账单行，不改内容（事务内） */
    @Select("SELECT id FROM moozu_bill WHERE id = #{id} FOR UPDATE")
    Long lockRow(@Param("id") Long id);

    /** 加明细前占号：只在 OPEN 时成功，与结账互斥（同一行锁） */
    @Update("UPDATE moozu_bill SET item_seq = item_seq + 1 WHERE id = #{id} AND status = 'OPEN'")
    int nextItemSeqIfOpen(@Param("id") Long id);

    /** 只取行锁不改数据：只在 OPEN 时成功（钟房派钟 / 下钟先锁账单头，与结账互斥） */
    @Update("UPDATE moozu_bill SET item_seq = item_seq WHERE id = #{id} AND status = 'OPEN'")
    int lockIfOpen(@Param("id") Long id);

    /** 内部占号（结账流程内追加房费、冲销行），不校验状态，调用方已持有行锁 */
    @Update("UPDATE moozu_bill SET item_seq = item_seq + 1 WHERE id = #{id}")
    int nextItemSeq(@Param("id") Long id);

    @Update("UPDATE moozu_bill SET status = 'SETTLING', settle_started_at_utc = #{now} WHERE id = #{id} AND status = 'OPEN'")
    int lockForSettle(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_bill SET amount_due = #{amountDue} WHERE id = #{id} AND status = 'SETTLING'")
    int setAmountDue(@Param("id") Long id, @Param("amountDue") long amountDue);

    @Update("UPDATE moozu_bill SET pricing_rule_id = #{ruleId}, pricing_rule_version = #{version}, pricing_detail = #{detail} "
            + "WHERE id = #{id} AND status = 'SETTLING'")
    int setPricing(@Param("id") Long id, @Param("ruleId") String ruleId, @Param("version") long version,
                   @Param("detail") String detail);

    /** 收款：不允许超付 */
    @Update("UPDATE moozu_bill SET paid_amount = paid_amount + #{amount} "
            + "WHERE id = #{id} AND status = 'SETTLING' AND paid_amount + #{amount} <= amount_due")
    int addPaid(@Param("id") Long id, @Param("amount") long amount);

    @Update("UPDATE moozu_bill SET status = 'PAID', paid_at_utc = #{now} "
            + "WHERE id = #{id} AND status = 'SETTLING' AND paid_amount = amount_due")
    int markPaidIfFull(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_bill SET status = 'OPEN', amount_due = 0, settle_started_at_utc = NULL "
            + "WHERE id = #{id} AND status = 'SETTLING' AND paid_amount = 0")
    int cancelSettle(@Param("id") Long id);

    /** 误开台取消：只在 OPEN 时成功，与加单、结账互斥（同一行锁）；不计费，应收保持 0 */
    @Update("UPDATE moozu_bill SET status = 'CANCELLED', amount_due = 0 WHERE id = #{id} AND status = 'OPEN' AND paid_amount = 0")
    int markCancelled(@Param("id") Long id);

    @Update("UPDATE moozu_bill SET status = 'MERGED' WHERE id = #{id} AND status = 'OPEN'")
    int markMerged(@Param("id") Long id);

    /** 撤销收款（结账中、未结清）：已收减回，不会减成负数 */
    @Update("UPDATE moozu_bill SET paid_amount = paid_amount - #{amount} "
            + "WHERE id = #{id} AND status = 'SETTLING' AND paid_amount >= #{amount}")
    int subtractPaid(@Param("id") Long id, @Param("amount") long amount);

}
