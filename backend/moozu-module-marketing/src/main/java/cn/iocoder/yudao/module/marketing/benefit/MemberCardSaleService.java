package cn.iocoder.yudao.module.marketing.benefit;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.marketing.service.MarketingTime;
import cn.iocoder.yudao.module.member.api.BrandMemberTradeApi;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberCardDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberCardTypeDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvAccountDO;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.SV_ACCOUNT_NOT_MEMBER;
import static cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.*;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.MEMBER_DISABLED;

/**
 * 售卡 / 退卡（门店级）：
 * <ul>
 *     <li>售卡：卡种在售、币种与门店一致、适用本店 → 同一事务内收款（{@link CardSalePaymentProvider}）+ 生成卡与次数池 + 流水；幂等</li>
 *     <li>有效期：从售卡营业日起 validDays 天（含当天），到期时刻为第 validDays 天后的营业日切换点</li>
 *     <li>退卡：次数清零（与核销互斥，见 BrandMemberCardService）+ 退款：CASH 只登记，STORED_VALUE 退回储值（本金）</li>
 * </ul>
 */
@Service
public class MemberCardSaleService {

    public static final String PAY_CASH = "CASH";
    public static final String PAY_STORED_VALUE = "STORED_VALUE";

    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberService memberService;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private StoredValueService storedValueService;
    @Resource
    private ObjectProvider<CardSalePaymentProvider> cardSalePaymentProviders;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private MarketingTime marketingTime;

    public BrandMemberCardDO sell(Long memberId, Long cardTypeId, String payMethod, String payRef, String idempotencyKey) {
        String key = "sale:" + idempotencyKey;
        BrandMemberCardTypeDO type = brandMemberCardService.validateType(cardTypeId);
        BrandMemberDO member = memberService.validateMember(memberId);
        if (member.getStatus() != BrandMemberDO.STATUS_NORMAL) {
            throw exception(MEMBER_DISABLED);
        }
        if (type.getStatus() != 0) {
            throw exception(CARD_TYPE_DISABLED);
        }
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        if (!type.getCurrency().equals(store.getCurrency())) {
            throw exception(CARD_CURRENCY_MISMATCH);
        }
        if (!BrandMemberCardService.storeAllowed(type.getStoreIds(), store.getId())) {
            throw exception(CARD_STORE_DENIED);
        }
        CardSalePaymentProvider provider = type.getPrice() == 0 ? null : cardSalePaymentProviders.orderedStream()
                .filter(p -> p.method().equals(payMethod)).findFirst()
                .orElseThrow(() -> exception(CARD_PAY_METHOD_INVALID, payMethod));
        LocalDateTime nowUtc = marketingTime.nowUtc();
        LocalDateTime expires = expiresAt(store, nowUtc, type.getValidDays());
        try {
            return transactionTemplate.execute(s -> {
                // 重放：卡已存在直接返回（不重复收款）
                BrandMemberCardDO existing = brandMemberCardService.getCardByKey(key);
                if (existing != null) {
                    return existing;
                }
                String ref = provider == null ? null : provider.collect(memberId, type.getPrice(), payRef, key);
                return brandMemberCardService.createCardInTransaction(memberId, type, BrandMemberCardDO.SOURCE_PURCHASE, store.getId(),
                        type.getPrice(), provider == null ? null : provider.method(), ref, expires, null, key, nowUtc);
            });
        } catch (DuplicateKeyException e) {
            BrandMemberCardDO winner = brandMemberCardService.getCardByKey(key);
            if (winner != null) {
                return winner;
            }
            throw e;
        }
    }

    public BrandMemberCardDO refund(Long cardId, long refundAmount, String refundMethod, String reason, String idempotencyKey) {
        if (!PAY_CASH.equals(refundMethod) && !PAY_STORED_VALUE.equals(refundMethod)) {
            throw exception(CARD_PAY_METHOD_INVALID, refundMethod);
        }
        Long storeId = StoreContextHolder.getRequiredStoreId();
        LocalDateTime nowUtc = marketingTime.nowUtc();
        String key = "refund:" + idempotencyKey;
        try {
            return transactionTemplate.execute(s -> {
                BrandMemberCardDO card = brandMemberCardService.refundInTransaction(cardId, refundAmount,
                        StrUtil.blankToDefault(reason, "退卡") + "（" + refundMethod + "）", storeId, key, nowUtc);
                if (PAY_STORED_VALUE.equals(refundMethod) && refundAmount > 0) {
                    storedValueService.creditInTransaction(card.getMemberId(), refundAmount, 0, StoredValueService.ENTRY_REFUND,
                            "CARD_REFUND", cardId, "card-" + key);
                }
                return card;
            });
        } catch (DuplicateKeyException e) {
            return brandMemberCardService.validateCard(cardId);
        }
    }

    /** 到期时刻：售卡营业日 + validDays 天的营业日切换点（门店时区）→ UTC */
    static LocalDateTime expiresAt(StoreDO store, LocalDateTime nowUtc, int validDays) {
        LocalDate businessDate = BusinessDayUtils.businessDate(store, nowUtc.toInstant(ZoneOffset.UTC));
        return businessDate.plusDays(validDays).atTime(store.getBusinessDayCutover()).atZone(ZoneId.of(store.getTimezone()))
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    // ==================== 本模块提供的收款方式 ====================

    /** 现金：只登记（钱进收银台现金，交班对账另行处理） */
    @Component
    public static class CashCardSalePayment implements CardSalePaymentProvider {
        @Override
        public String method() {
            return PAY_CASH;
        }

        @Override
        public String collect(Long memberId, long amount, String payRef, String idempotencyKey) {
            return "CASH";
        }
    }

    /** 储值：payRef 为储值账户编号，账户须属于该会员且在本店可用；与售卡同一事务扣款 */
    @Component
    public static class StoredValueCardSalePayment implements CardSalePaymentProvider {
        @Resource
        private StoredValueService storedValueService;
        @Resource
        private BrandMemberTradeApi brandMemberTradeApi;

        @Override
        public String method() {
            return PAY_STORED_VALUE;
        }

        @Override
        public String collect(Long memberId, long amount, String payRef, String idempotencyKey) {
            Long accountId;
            try {
                accountId = Long.valueOf(payRef);
            } catch (RuntimeException e) {
                throw exception(SV_ACCOUNT_NOT_MEMBER);
            }
            SvAccountDO account = storedValueService.getAccountById(accountId);
            if (account == null || !Objects.equals(account.getMemberId(), memberId)) {
                throw exception(SV_ACCOUNT_NOT_MEMBER);
            }
            brandMemberTradeApi.checkStoredValueUsable(memberId, StoreContextHolder.getRequiredStoreId());
            return String.valueOf(storedValueService.consumeInTransaction(accountId, amount, "card-" + idempotencyKey,
                    "CARD_SALE", null).getId());
        }
    }

}
