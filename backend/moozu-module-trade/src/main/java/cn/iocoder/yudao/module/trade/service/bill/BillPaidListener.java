package cn.iocoder.yudao.module.trade.service.bill;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 账单结清扩展点：账单刚变为 PAID（markPaidIfFull 成功，每张账单只会发生一次）时，在结账同一事务内调用。
 * 例：会员积分按账单获得、营销触达的到店转化归因。
 *
 * 实现必须幂等（按账单编号）、无外部 IO；抛异常会让整笔收款回滚，只在数据错误时抛。
 * 锁顺序：调用时已持有账单行锁，实现里如需锁会员行，必须在账单之后锁（与到店统计一致）。
 */
public interface BillPaidListener {

    /**
     * @param memberId 会话绑定的会员（可空：散客）
     * @param svAmount 其中储值支付的金额
     */
    record Event(Long billId, Long sessionId, Long memberId, Long storeId, LocalDate businessDate, long amountDue,
                 long svAmount, String currency, LocalDateTime paidAtUtc) {
    }

    void onBillPaid(Event event);

}
