package cn.iocoder.yudao.module.trade.service.sv;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.member.api.BrandMemberTradeApi;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvAccountDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvLedgerDO;
import cn.iocoder.yudao.module.trade.dal.mysql.SvAccountMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.SvLedgerMapper;
import cn.iocoder.yudao.module.trade.framework.TradeConfigKeys;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 储值账本：余额行条件原子更新 + 同一事务写流水（记变动后余额）+ 幂等键唯一索引。
 *
 * 消费拆分规则：品牌配置 trade.sv.splitStrategy（默认 PROPORTIONAL 按余额比例，赠送金向下取整；
 * 可选 PRINCIPAL_FIRST / BONUS_FIRST），见 {@link SvSplitStrategy}。
 */
@Service
public class StoredValueService {

    public static final String ENTRY_RECHARGE = "RECHARGE";
    public static final String ENTRY_CONSUME = "CONSUME";
    /** 老系统导入的期初余额 */
    public static final String ENTRY_OPENING = "OPENING";
    public static final String ENTRY_REFUND = "REFUND";

    @Resource
    private SvAccountMapper accountMapper;
    @Resource
    private SvLedgerMapper ledgerMapper;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private TradeClock clock;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private BrandMemberTradeApi memberApi;

    public SvAccountDO getAccount(Long memberId) {
        return accountMapper.selectByMember(memberId, currentStore().getCurrency());
    }

    public SvAccountDO getAccountById(Long id) {
        return accountMapper.selectById(id);
    }

    public SvLedgerDO getLedger(Long id) {
        return id == null ? null : ledgerMapper.selectById(id);
    }

    /** 充值（幂等）：同一幂等键重复调用只入账一次 */
    public SvLedgerDO recharge(Long memberId, long principal, long bonus, String idempotencyKey) {
        if (principal < 0 || bonus < 0 || principal + bonus <= 0) {
            throw exception(AMOUNT_INVALID);
        }
        SvLedgerDO existing = ledgerMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return sameRecharge(existing, memberId, principal, bonus);
        }
        StoreDO store = currentStore();
        // 会员通用范围（member.scope）：仅开卡门店时，其他门店不能给该会员充值
        memberApi.checkStoredValueUsable(memberId, store.getId());
        SvAccountDO account = findOrCreate(memberId, store.getCurrency());
        try {
            return transactionTemplate.execute(status -> {
                accountMapper.add(account.getId(), principal, bonus);
                SvAccountDO after = accountMapper.selectByIdForUpdate(account.getId());
                return insertLedger(after, ENTRY_RECHARGE, principal, bonus, "RECHARGE", null, idempotencyKey,
                        store.getId());
            });
        } catch (DuplicateKeyException e) {
            return sameRecharge(ledgerMapper.selectByIdempotencyKey(idempotencyKey), memberId, principal, bonus);
        }
    }

    /**
     * 消费扣款：必须在调用方事务内执行。加锁读 → 按品牌配置的策略拆分 → 条件扣减（兜底）→ 写流水。
     */
    public SvLedgerDO consumeInTransaction(Long accountId, long amount, String idempotencyKey,
                                           String refType, Long refId) {
        if (amount <= 0) {
            throw exception(AMOUNT_INVALID);
        }
        SvAccountDO account = accountMapper.selectByIdForUpdate(accountId);
        if (account == null) {
            throw exception(SV_ACCOUNT_NOT_EXISTS);
        }
        if (!account.getCurrency().equals(currentStore().getCurrency())) {
            throw exception(SV_CURRENCY_MISMATCH);
        }
        long total = Math.addExact(account.getPrincipalBalance(), account.getBonusBalance());
        if (total < amount) {
            throw exception(SV_BALANCE_NOT_ENOUGH);
        }
        SvSplitStrategy strategy = moozuConfigService.getEnum(TradeConfigKeys.SV_SPLIT_STRATEGY, SvSplitStrategy.class);
        long[] parts = strategy.split(account.getPrincipalBalance(), account.getBonusBalance(), amount);
        long principalPart = parts[0];
        long bonusPart = parts[1];
        if (accountMapper.deduct(accountId, principalPart, bonusPart) != 1) {
            // 已持有行锁，正常不会发生；兜底防止扣成负数
            throw exception(SV_BALANCE_NOT_ENOUGH);
        }
        account.setPrincipalBalance(account.getPrincipalBalance() - principalPart);
        account.setBonusBalance(account.getBonusBalance() - bonusPart);
        return insertLedger(account, ENTRY_CONSUME, -principalPart, -bonusPart, refType, refId, idempotencyKey,
                StoreContextHolder.getStoreId());
    }

    /**
     * 退款退回储值（只追加流水 REFUND，正数）：必须在调用方事务内执行，幂等键唯一（重复时抛 DuplicateKeyException，
     * 由调用方按幂等键处理）。本金 / 赠送金由调用方按原消费流水的拆分计算后传入。
     */
    public SvLedgerDO refundInTransaction(Long accountId, long principal, long bonus, String idempotencyKey,
                                          String refType, Long refId) {
        if (principal < 0 || bonus < 0 || principal + bonus <= 0) {
            throw exception(AMOUNT_INVALID);
        }
        if (accountMapper.add(accountId, principal, bonus) != 1) {
            throw exception(SV_ACCOUNT_NOT_EXISTS);
        }
        SvAccountDO after = accountMapper.selectByIdForUpdate(accountId);
        return insertLedger(after, ENTRY_REFUND, principal, bonus, refType, refId, idempotencyKey,
                StoreContextHolder.getStoreId());
    }

    /** 按幂等键查流水（退款时找原消费流水的本金 / 赠送金拆分） */
    public SvLedgerDO getLedgerByIdempotencyKey(String idempotencyKey) {
        return ledgerMapper.selectByIdempotencyKey(idempotencyKey);
    }

    /**
     * 入账（调用方事务内，幂等）：老系统导入的期初余额（OPENING）、退卡退回储值（REFUND）等非充值入账。
     * 不校验会员通用范围（期初余额以老系统为准）；账户按当前门店币种查找或创建。
     */
    public SvLedgerDO creditInTransaction(Long memberId, long principal, long bonus, String entryType, String refType,
                                          Long refId, String idempotencyKey) {
        if (principal < 0 || bonus < 0 || principal + bonus <= 0) {
            throw exception(AMOUNT_INVALID);
        }
        SvLedgerDO existing = ledgerMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        StoreDO store = currentStore();
        SvAccountDO account = accountMapper.selectByMember(memberId, store.getCurrency());
        if (account == null) {
            account = new SvAccountDO();
            account.setMemberId(memberId);
            account.setCurrency(store.getCurrency());
            account.setPrincipalBalance(0L);
            account.setBonusBalance(0L);
            account.setStatus(0);
            accountMapper.insert(account);
        }
        accountMapper.add(account.getId(), principal, bonus);
        SvAccountDO after = accountMapper.selectByIdForUpdate(account.getId());
        return insertLedger(after, entryType, principal, bonus, refType, refId, idempotencyKey, store.getId());
    }

    private SvLedgerDO insertLedger(SvAccountDO after, String type, long principalDelta, long bonusDelta,
                                    String refType, Long refId, String key, Long storeId) {
        SvLedgerDO ledger = new SvLedgerDO();
        ledger.setAccountId(after.getId());
        ledger.setOccurredStoreId(storeId);
        ledger.setEntryType(type);
        ledger.setPrincipalDelta(principalDelta);
        ledger.setBonusDelta(bonusDelta);
        ledger.setPrincipalAfter(after.getPrincipalBalance());
        ledger.setBonusAfter(after.getBonusBalance());
        ledger.setRefType(refType);
        ledger.setRefId(refId);
        ledger.setIdempotencyKey(key);
        ledger.setCreatedAtUtc(BusinessDayUtils.utc(clock.now()));
        ledgerMapper.insert(ledger);
        return ledger;
    }

    private SvAccountDO findOrCreate(Long memberId, String currency) {
        SvAccountDO account = accountMapper.selectByMember(memberId, currency);
        if (account != null) {
            return account;
        }
        account = new SvAccountDO();
        account.setMemberId(memberId);
        account.setCurrency(currency);
        account.setPrincipalBalance(0L);
        account.setBonusBalance(0L);
        account.setStatus(0);
        try {
            accountMapper.insert(account);
            return account;
        } catch (DuplicateKeyException e) {
            return accountMapper.selectByMember(memberId, currency);
        }
    }

    private StoreDO currentStore() {
        return storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
    }

    /** 充值重放必须是同一会员、同一金额，否则拒绝 */
    private SvLedgerDO sameRecharge(SvLedgerDO found, Long memberId, long principal, long bonus) {
        SvAccountDO account = accountMapper.selectById(found.getAccountId());
        if (account == null || !account.getMemberId().equals(memberId) || !ENTRY_RECHARGE.equals(found.getEntryType())
                || found.getPrincipalDelta() != principal || found.getBonusDelta() != bonus) {
            throw exception(IDEMPOTENCY_CONFLICT);
        }
        return found;
    }

}
