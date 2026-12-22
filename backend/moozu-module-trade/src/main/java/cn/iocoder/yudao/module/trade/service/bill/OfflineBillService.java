package cn.iocoder.yudao.module.trade.service.bill;

import cn.hutool.crypto.digest.DigestUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.BillPaymentMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.OfflineBillMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 断网收银重放（门店网关恢复联网后，由 edge 模块调用）。原则：断网时顾客已经按网关的应收付了现金、人已离店，
 * 云端不能因为"算出来不一样"而拒收或把账单挂着不结（挂着会一直占用包房，后面同一包房的离线单据全部重放失败）。
 * <ul>
 *   <li>应收不一致：以店内实际结算为准，差额写一条 ADJUST 明细（只追加），账单照常结清；由调用方标记差异进对账 / 异常</li>
 *   <li>现金超出未付金额（断网期间云端已有人付过、已结清）：现金原样入账，多出部分写一条 ADJUST 明细，由店长核实后退款</li>
 * </ul>
 * 对账等式"应收 = 明细合计 = 实收"始终成立。幂等：结账按差额明细键、收款按收款幂等键。
 */
@Service
public class OfflineBillService {

    private static final Set<String> SETTLED = Set.of(RoomSessionService.SETTLING, "PAID");

    @Resource
    private BillMapper billMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private BillPaymentMapper paymentMapper;
    @Resource
    private OfflineBillMapper offlineBillMapper;
    @Resource
    private BillService billService;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private TradeClock clock;

    /** 离线结账结果：cloudDue = 云端按正式规则算出的应收；adjusted = 已按店内应收写差额明细 */
    public record SettleResult(BillDO bill, long cloudDue, boolean adjusted) {
    }

    /** 离线收款结果：extra = 超出未付金额、已写差额明细的部分（0 = 正常） */
    public record CashResult(BillPaymentDO payment, long extra) {
    }

    /**
     * 离线结账。账单已进入结账 / 已结清（断网瞬间在线请求其实已成功，或重放中途崩溃）时按幂等处理，不重复结账。
     *
     * @param gatewayDue 店内网关算出并已向顾客收取的应收；null = 不核对
     */
    public SettleResult settle(Long sessionId, Long gatewayDue, String commandKey) {
        String adjustKey = key("offdue:", commandKey);
        return transactionTemplate.execute(status -> {
            BillDO bill = billService.getBillBySession(sessionId);
            if (bill == null) {
                throw exception(BILL_NOT_EXISTS);
            }
            if (billMapper.lockIfOpen(bill.getId()) == 1) {
                bill = billService.startSettle(sessionId);
            } else {
                // 已结账（并发重放时等对方提交后读到）：按幂等处理；已并房 / 已取消：由调用方登记人工处理
                bill = billMapper.selectById(bill.getId());
                if (!SETTLED.contains(bill.getStatus())) {
                    throw exception(BILL_NOT_OPEN);
                }
                BillItemDO done = itemMapper.selectByIdempotencyKey(adjustKey);
                if (done != null) {
                    return new SettleResult(bill, bill.getAmountDue() - done.getAmount(), true);
                }
            }
            long cloudDue = bill.getAmountDue();
            if (gatewayDue == null || gatewayDue < 0 || gatewayDue == cloudDue
                    || offlineBillMapper.adjustDue(bill.getId(), gatewayDue) != 1) {
                return new SettleResult(bill, cloudDue, false);
            }
            LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
            insertAdjust(bill.getId(), "断网收银差异（店内应收 " + gatewayDue + "，云端应收 " + cloudDue + "）",
                    gatewayDue - cloudDue, adjustKey, nowUtc);
            billService.completeIfFullyPaidInTransaction(bill.getId(), nowUtc);
            return new SettleResult(billMapper.selectById(bill.getId()), cloudDue, true);
        });
    }

    /** 断网期间店内已收的现金入账（幂等）：能正常收款就正常收，超出未付金额的部分也原样入账并返回 extra */
    public CashResult payCash(Long billId, long amount, String idempotencyKey) {
        String extraKey = key("offcash:", idempotencyKey);
        BillPaymentDO existing = paymentMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return new CashResult(existing, extraOf(extraKey));
        }
        try {
            return new CashResult(billService.pay(billId, BillService.PAY_CASH, amount, null, idempotencyKey), 0);
        } catch (ServiceException e) {
            if (!Objects.equals(e.getCode(), BILL_OVERPAY.getCode())) {
                throw e;
            }
        }
        try {
            return transactionTemplate.execute(status -> recordOverpaid(billId, amount, idempotencyKey, extraKey));
        } catch (DuplicateKeyException e) {
            BillPaymentDO winner = paymentMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return new CashResult(winner, extraOf(extraKey));
            }
            throw exception(IDEMPOTENCY_CONFLICT);
        }
    }

    private CashResult recordOverpaid(Long billId, long amount, String idempotencyKey, String extraKey) {
        if (offlineBillMapper.lockForOfflineCash(billId) != 1) {
            throw exception(BILL_NOT_SETTLING); // 账单已取消 / 并房 / 仍在消费中：没法入账，由调用方登记人工处理
        }
        BillPaymentDO existing = paymentMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return new CashResult(existing, extraOf(extraKey));
        }
        BillDO bill = billMapper.selectById(billId);
        long extra = Math.max(0, Math.addExact(bill.getPaidAmount(), amount) - bill.getAmountDue());
        LocalDateTime nowUtc = BusinessDayUtils.utc(clock.now());
        if (offlineBillMapper.addOfflineCash(billId, amount, extra) != 1) {
            throw exception(BILL_OVERPAY);
        }
        if (extra > 0) {
            insertAdjust(billId, "断网现金多收 " + extra + "（云端已有其他收款，待店长核实退款）", extra, extraKey, nowUtc);
        }
        BillPaymentDO payment = new BillPaymentDO();
        payment.setBillId(billId);
        payment.setMethod(BillService.PAY_CASH);
        payment.setAmount(amount);
        payment.setStatus("SUCCESS");
        payment.setBusinessDate(bill.getBusinessDate());
        payment.setIdempotencyKey(idempotencyKey);
        payment.setPaidAtUtc(nowUtc);
        payment.setOrigin(TradeOrigin.get());
        payment.setProxyPay(false);
        paymentMapper.insert(payment);
        billService.completeIfFullyPaidInTransaction(billId, nowUtc);
        return new CashResult(payment, extra);
    }

    private long extraOf(String extraKey) {
        BillItemDO item = itemMapper.selectByIdempotencyKey(extraKey);
        return item == null ? 0 : item.getAmount();
    }

    /** 调用方已占号（item_seq + 1）并持有账单行锁 */
    private void insertAdjust(Long billId, String name, long amount, String idempotencyKey, LocalDateTime nowUtc) {
        BillDO bill = billMapper.selectById(billId);
        BillItemDO item = new BillItemDO();
        item.setBillId(billId);
        item.setSeq(bill.getItemSeq());
        item.setItemType(BillService.TYPE_ADJUST);
        item.setName(name);
        item.setQuantity(1);
        item.setUnitPrice(amount);
        item.setAmount(amount);
        item.setBusinessDate(bill.getBusinessDate());
        item.setIdempotencyKey(idempotencyKey);
        item.setCreatedAtUtc(nowUtc);
        item.setOrigin(TradeOrigin.get());
        itemMapper.insert(item);
    }

    /** 明细幂等键最长 64：命令键本身可到 64 位，取摘要 */
    private static String key(String prefix, String commandKey) {
        return prefix + DigestUtil.sha256Hex(commandKey).substring(0, 48);
    }

}
