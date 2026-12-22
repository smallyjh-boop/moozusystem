package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.*;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 企业挂账（品牌级单位、额度全品牌门店共用）：
 * <ul>
 *     <li>结账挂账：交易模块扩展收款方式 CORPORATE_CREDIT（{@link BillService#payWithExtension}），与现金同一套防超付 / 幂等 / 结清；
 *     本模块在收款事务内：单位有效、币种一致、签单人有效、（配置）无逾期对账单 → 额度条件原子扣减
 *     （used + 金额 ≤ 额度才成功，并发不超额）→ 挂账记录（按收款编号唯一）</li>
 *     <li>月结对账单：按营业日归月汇总未入单的挂账（重复生成只并入新挂账，幂等）；到期日 = 月末 + 账期</li>
 *     <li>还款核销：锁单位行（释放额度的条件更新）→ 按挂账先后核销 → 对账单已核销累加，结清即 SETTLED（幂等键）</li>
 * </ul>
 * 锁顺序：账单头（交易）→ 单位行；还款只锁单位行 → 挂账行 → 对账单行，不会与挂账互相等待成环。
 */
@Service
public class CorpCreditService {

    public static final String PAY_METHOD_CORPORATE_CREDIT = "CORPORATE_CREDIT";

    @Resource
    private CorpCustomerMapper corpCustomerMapper;
    @Resource
    private CorpSignerMapper corpSignerMapper;
    @Resource
    private CorpChargeMapper corpChargeMapper;
    @Resource
    private CorpStatementMapper corpStatementMapper;
    @Resource
    private CorpRepaymentMapper corpRepaymentMapper;
    @Resource
    private CorpRepaymentAllocMapper corpRepaymentAllocMapper;
    @Resource
    private SvcContext svcContext;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private BillService billService;
    @Resource
    private TransactionTemplate transactionTemplate;

    // ==================== 单位与签单人（品牌级） ====================

    public record CustomerCmd(String code, String name, long creditLimit, String currency, int termDays, String contactName,
                              String contactCountryCode, String contactMobile, int status, String remark) {}

    @Data
    public static class CustomerView {
        private CorpCustomerDO customer;
        private long available;
        private String contactMobileMasked;
        private List<SignerView> signers = new ArrayList<>();
    }

    public record SignerView(Long id, String name, String mobileMasked, int status) {}

    public CustomerView saveCustomer(Long id, CustomerCmd cmd) {
        CorpCustomerDO same = corpCustomerMapper.selectByCode(cmd.code());
        if (same != null && !same.getId().equals(id)) {
            throw exception(CORP_CODE_EXISTS, cmd.code());
        }
        CorpCustomerDO c = id == null ? new CorpCustomerDO() : corpCustomerMapper.selectById(id);
        if (c == null) {
            throw exception(CORP_NOT_EXISTS);
        }
        c.setCode(cmd.code());
        c.setName(cmd.name());
        c.setCurrency(cmd.currency());
        c.setTermDays(cmd.termDays());
        c.setContactName(cmd.contactName());
        if (StrUtil.isNotBlank(cmd.contactMobile())) {
            c.setContactAccountId(svcContext.accountIdOf(cmd.contactCountryCode(), cmd.contactMobile()));
        }
        c.setStatus(cmd.status());
        c.setRemark(cmd.remark());
        if (id == null) {
            c.setCreditLimit(cmd.creditLimit());
            c.setUsedAmount(0L);
            corpCustomerMapper.insert(c);
        } else {
            // 已用额度只由挂账 / 还款原子更新，这里不写；额度调低不得低于当前已用
            corpCustomerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<CorpCustomerDO>()
                    .eq(CorpCustomerDO::getId, id)
                    .set(CorpCustomerDO::getName, c.getName()).set(CorpCustomerDO::getCode, c.getCode())
                    .set(CorpCustomerDO::getTermDays, c.getTermDays()).set(CorpCustomerDO::getContactName, c.getContactName())
                    .set(CorpCustomerDO::getContactAccountId, c.getContactAccountId()).set(CorpCustomerDO::getStatus, c.getStatus())
                    .set(CorpCustomerDO::getRemark, c.getRemark()));
            if (corpCustomerMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<CorpCustomerDO>()
                    .eq(CorpCustomerDO::getId, id).le(CorpCustomerDO::getUsedAmount, cmd.creditLimit())
                    .set(CorpCustomerDO::getCreditLimit, cmd.creditLimit())) != 1) {
                throw exception(CORP_LIMIT_BELOW_USED, cmd.creditLimit(), corpCustomerMapper.selectById(id).getUsedAmount());
            }
        }
        return customer(c.getId());
    }

    public CustomerView customer(Long id) {
        CorpCustomerDO c = validateCustomer(id);
        CustomerView v = new CustomerView();
        v.setCustomer(c);
        v.setAvailable(Math.max(0, c.getCreditLimit() - c.getUsedAmount()));
        v.setContactMobileMasked(svcContext.maskedMobile(c.getContactAccountId()));
        v.setSigners(corpSignerMapper.selectListByCustomerId(id).stream()
                .map(s -> new SignerView(s.getId(), s.getName(), svcContext.maskedMobile(s.getAccountId()), s.getStatus())).toList());
        return v;
    }

    public List<CustomerView> listCustomers() {
        return corpCustomerMapper.selectListOrdered().stream().map(c -> customer(c.getId())).toList();
    }

    public SignerView saveSigner(Long id, Long customerId, String name, String countryCode, String mobile, int status) {
        validateCustomer(customerId);
        CorpSignerDO s = id == null ? new CorpSignerDO() : corpSignerMapper.selectById(id);
        if (s == null || (id != null && !s.getCustomerId().equals(customerId))) {
            throw exception(CORP_SIGNER_INVALID);
        }
        s.setCustomerId(customerId);
        s.setName(name);
        if (StrUtil.isNotBlank(mobile)) {
            s.setAccountId(svcContext.accountIdOf(countryCode, mobile));
        }
        s.setStatus(status);
        if (id == null) {
            corpSignerMapper.insert(s);
        } else {
            corpSignerMapper.updateById(s);
        }
        return new SignerView(s.getId(), s.getName(), svcContext.maskedMobile(s.getAccountId()), s.getStatus());
    }

    // ==================== 结账挂账（门店上下文） ====================

    /** 挂账收款的业务参数（交易扩展点 payload） */
    public record ChargePayload(Long customerId, Long signerId, Long operator) {}

    /** 结账挂账：经交易模块收款（幂等键同收款），返回收款记录 */
    public BillPaymentDO chargeBill(Long billId, Long customerId, Long signerId, long amount, Long operator, String idempotencyKey) {
        if (customerId == null || signerId == null) {
            throw exception(CORP_PAYLOAD_INVALID);
        }
        return billService.payWithExtension(billId, PAY_METHOD_CORPORATE_CREDIT, amount,
                new ChargePayload(customerId, signerId, operator), idempotencyKey);
    }

    /** 收款事务内回调（{@link SvcPaymentMethods}）：校验 → 额度条件原子扣减 → 挂账记录 */
    void onCharge(BillDO bill, BillPaymentDO payment, ChargePayload p) {
        CorpCustomerDO c = validateCustomer(p.customerId());
        if (c.getStatus() != 0) {
            throw exception(CORP_DISABLED);
        }
        if (!c.getCurrency().equals(bill.getCurrency())) {
            throw exception(CORP_CURRENCY_MISMATCH, c.getCurrency(), bill.getCurrency());
        }
        CorpSignerDO signer = corpSignerMapper.selectById(p.signerId());
        if (signer == null || !signer.getCustomerId().equals(c.getId()) || signer.getStatus() != 0) {
            throw exception(CORP_SIGNER_INVALID);
        }
        if (configService.getBool(SvcConfigKeys.CORP_BLOCK_WHEN_OVERDUE)) {
            List<CorpStatementDO> overdue = corpStatementMapper.selectOverdue(c.getId(), svcContext.businessDate());
            if (!overdue.isEmpty()) {
                throw exception(CORP_OVERDUE, overdue.stream().map(CorpStatementDO::getPeriod).collect(Collectors.joining("、")));
            }
        }
        long amount = payment.getAmount();
        if (corpCustomerMapper.occupy(c.getId(), amount) != 1) {
            CorpCustomerDO latest = corpCustomerMapper.selectById(c.getId());
            if (latest.getStatus() != 0) {
                throw exception(CORP_DISABLED);
            }
            throw exception(CORP_CREDIT_EXCEEDED, latest.getCreditLimit(), latest.getUsedAmount(), amount);
        }
        CorpChargeDO charge = new CorpChargeDO();
        charge.setCustomerId(c.getId());
        charge.setSignerId(signer.getId());
        charge.setOccurredStoreId(StoreContextHolder.getRequiredStoreId());
        charge.setBillId(bill.getId());
        charge.setPaymentId(payment.getId());
        charge.setAmount(amount);
        charge.setSettledAmount(0L);
        charge.setCurrency(bill.getCurrency());
        charge.setBusinessDate(bill.getBusinessDate());
        charge.setChargedAtUtc(svcContext.nowUtc());
        charge.setOperatorUserId(p.operator());
        charge.setIdempotencyKey(payment.getIdempotencyKey());
        corpChargeMapper.insert(charge);
    }

    public List<CorpChargeDO> charges(Long customerId, LocalDate from, LocalDate to) {
        validateCustomer(customerId);
        return corpChargeMapper.selectListByCustomer(customerId, from, to);
    }

    // ==================== 月结对账单 ====================

    @Data
    public static class StatementView {
        private CorpStatementDO statement;
        private List<CorpChargeDO> charges = new ArrayList<>();
    }

    /** 生成 / 刷新月结对账单（幂等：已存在则只并入该月新的、未入单的挂账） */
    public StatementView generateStatement(Long customerId, String period) {
        CorpCustomerDO c = validateCustomer(customerId);
        YearMonth ym;
        try {
            ym = YearMonth.parse(period);
        } catch (DateTimeParseException | NullPointerException e) {
            throw exception(CORP_PERIOD_INVALID, period);
        }
        LocalDate start = ym.atDay(1);
        LocalDate end = ym.atEndOfMonth();
        CorpStatementDO st = corpStatementMapper.selectByPeriod(customerId, ym.toString());
        if (st == null) {
            CorpStatementDO created = new CorpStatementDO();
            created.setCustomerId(customerId);
            created.setPeriod(ym.toString());
            created.setPeriodStart(start);
            created.setPeriodEnd(end);
            created.setChargeCount(0);
            created.setChargeAmount(0L);
            created.setSettledAmount(0L);
            created.setCurrency(c.getCurrency());
            created.setDueDate(end.plusDays(c.getTermDays()));
            created.setStatus(CorpStatementDO.SETTLED);
            created.setGeneratedAtUtc(svcContext.nowUtc());
            try {
                corpStatementMapper.insert(created);
            } catch (DuplicateKeyException ignored) {
                // 并发生成：用先到的那张
            }
            st = corpStatementMapper.selectByPeriod(customerId, ym.toString());
        }
        Long statementId = st.getId();
        transactionTemplate.executeWithoutResult(tx -> {
            int count = 0;
            long amount = 0;
            long settled = 0;
            for (CorpChargeDO ch : corpChargeMapper.selectUnstatementedInPeriod(customerId, start, end)) {
                if (corpChargeMapper.attachStatement(ch.getId(), statementId) == 1) {
                    count++;
                    amount += ch.getAmount();
                    settled += ch.getSettledAmount();
                }
            }
            if (count > 0) {
                corpStatementMapper.addCharges(statementId, count, amount, settled);
            }
        });
        return statement(statementId);
    }

    public StatementView statement(Long statementId) {
        CorpStatementDO st = corpStatementMapper.selectById(statementId);
        if (st == null) {
            throw exception(CORP_NOT_EXISTS);
        }
        StatementView v = new StatementView();
        v.setStatement(st);
        v.setCharges(corpChargeMapper.selectListByStatementId(statementId));
        return v;
    }

    public List<CorpStatementDO> statements(Long customerId) {
        validateCustomer(customerId);
        return corpStatementMapper.selectListByCustomerId(customerId);
    }

    // ==================== 还款核销 ====================

    @Data
    public static class RepaymentView {
        private CorpRepaymentDO repayment;
        private List<CorpRepaymentAllocDO> allocations = new ArrayList<>();
        private CustomerView customer;
    }

    /** 登记还款（幂等）：释放额度 + 按挂账先后核销 */
    public RepaymentView repay(Long customerId, long amount, String method, String reference, String remark, Long operator,
                               String idempotencyKey) {
        CorpRepaymentDO existing = corpRepaymentMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return repaymentView(sameRepayment(existing, customerId, amount));
        }
        CorpCustomerDO c = validateCustomer(customerId);
        if (amount <= 0) {
            throw exception(cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.AMOUNT_INVALID);
        }
        LocalDateTime now = svcContext.nowUtc();
        CorpRepaymentDO r = new CorpRepaymentDO();
        r.setCustomerId(customerId);
        r.setAmount(amount);
        r.setCurrency(c.getCurrency());
        r.setMethod(StrUtil.blankToDefault(method, "TRANSFER").toUpperCase());
        r.setReference(reference);
        r.setReceivedAtUtc(now);
        r.setOperatorUserId(operator);
        r.setRemark(remark);
        r.setIdempotencyKey(idempotencyKey);
        try {
            transactionTemplate.executeWithoutResult(tx -> {
                // 先插还款（同一幂等键并发时在唯一键上排队），再锁单位行释放额度（不会减成负数 = 不能超还）
                corpRepaymentMapper.insert(r);
                if (corpCustomerMapper.release(customerId, amount) != 1) {
                    throw exception(CORP_REPAY_EXCEEDED, amount, corpCustomerMapper.selectById(customerId).getUsedAmount());
                }
                long left = amount;
                for (CorpChargeDO ch : corpChargeMapper.selectUnsettled(customerId)) {
                    if (left == 0) {
                        break;
                    }
                    long take = Math.min(left, ch.getAmount() - ch.getSettledAmount());
                    if (take <= 0 || corpChargeMapper.settle(ch.getId(), take) != 1) {
                        continue;
                    }
                    CorpRepaymentAllocDO alloc = new CorpRepaymentAllocDO();
                    alloc.setRepaymentId(r.getId());
                    alloc.setChargeId(ch.getId());
                    alloc.setAmount(take);
                    corpRepaymentAllocMapper.insert(alloc);
                    if (ch.getStatementId() != null) {
                        corpStatementMapper.settle(ch.getStatementId(), take);
                    }
                    left -= take;
                }
                if (left != 0) {
                    // 已用额度与未核销挂账不一致（不应发生）：整体回滚
                    throw new IllegalStateException("还款核销不平：剩余 " + left);
                }
            });
        } catch (DuplicateKeyException e) {
            CorpRepaymentDO winner = corpRepaymentMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return repaymentView(sameRepayment(winner, customerId, amount));
            }
            throw exception(CORP_IDEMPOTENCY_CONFLICT);
        }
        return repaymentView(corpRepaymentMapper.selectById(r.getId()));
    }

    public List<CorpRepaymentDO> repayments(Long customerId) {
        validateCustomer(customerId);
        return corpRepaymentMapper.selectListByCustomerId(customerId);
    }

    private RepaymentView repaymentView(CorpRepaymentDO r) {
        RepaymentView v = new RepaymentView();
        v.setRepayment(r);
        v.setAllocations(corpRepaymentAllocMapper.selectListByRepaymentId(r.getId()));
        v.setCustomer(customer(r.getCustomerId()));
        return v;
    }

    private CorpCustomerDO validateCustomer(Long id) {
        CorpCustomerDO c = id == null ? null : corpCustomerMapper.selectById(id);
        if (c == null) {
            throw exception(CORP_NOT_EXISTS);
        }
        return c;
    }

    private static CorpRepaymentDO sameRepayment(CorpRepaymentDO found, Long customerId, long amount) {
        if (!found.getCustomerId().equals(customerId) || found.getAmount() != amount) {
            throw exception(CORP_IDEMPOTENCY_CONFLICT);
        }
        return found;
    }

}
