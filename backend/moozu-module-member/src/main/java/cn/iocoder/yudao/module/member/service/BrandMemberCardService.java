package cn.iocoder.yudao.module.member.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.member.dal.dataobject.*;
import cn.iocoder.yudao.module.member.dal.mysql.*;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.*;

/**
 * 次卡 / 套餐卡（品牌级）。
 * <ul>
 *     <li>卡种：一个或多个次数池（entries），每个池有适用明细名称（"*" 为任意酒水 / 服务明细）和次数；有效期按天；适用门店</li>
 *     <li>持卡：购卡 / 导入时按卡种快照生成次数池余额行；次数只经条件原子更新（remaining >= n）增减，每次变动写只追加流水</li>
 *     <li>核销 / 归还 / 退卡必须在调用方事务内执行（与账单明细同一事务）；流水幂等键唯一，重放返回已有流水</li>
 *     <li>退卡与核销并发：退卡按读到的剩余次数条件清零，期间被核销则清零失败整体回滚；核销在清零后扣减必然失败</li>
 * </ul>
 * 本模块不依赖交易：收款、账单抵扣由营销模块（moozu-module-marketing）编排。
 */
@Service
public class BrandMemberCardService {

    public static final String ANY_ITEM = "*";
    /** 适用项可按编号登记的对象（与账单明细 ref_type 一致）：包房服务商品、钟房服务项目 */
    public static final String REF_SVC_PRODUCT = "SVC_PRODUCT";
    public static final String REF_CLOCK_ITEM = "CLOCK_ITEM";
    private static final Set<String> REF_TYPES = Set.of(REF_SVC_PRODUCT, REF_CLOCK_ITEM);

    @Resource
    private BrandMemberCardTypeMapper cardTypeMapper;
    @Resource
    private BrandMemberCardMapper cardMapper;
    @Resource
    private BrandMemberCardBalanceMapper cardBalanceMapper;
    @Resource
    private BrandMemberCardLedgerMapper cardLedgerMapper;
    @Resource
    private BrandMemberService memberService;
    @Resource
    private TransactionTemplate transactionTemplate;

    /** 次数池定义（卡种 entries JSON 的元素） */
    @Data
    public static class Entry {
        /** 适用明细名称（"*" 为任意）；按编号登记时可为空 */
        private List<String> items;
        /** 按编号登记的适用项（商品 / 服务项目），匹配时优先 */
        private List<ItemRef> refs;
        private Integer times;
    }

    /** 适用项编号：refType + refId 与账单明细的 ref_type / ref_id 对应；code、name 是登记时的商品 / 项目编码与名称（展示用） */
    @Data
    public static class ItemRef {
        private String refType;
        private Long refId;
        private String code;
        private String name;

        String key() {
            return refType + ":" + refId;
        }
    }

    @Data
    public static class CardTypeSave {
        private String code;
        private String name;
        private String cardKind;
        private List<Entry> entries;
        private Integer validDays;
        private Long price;
        private String currency;
        private List<Long> storeIds;
        private Integer status;
    }

    /** 卡 + 次数池 */
    @Data
    public static class CardDetail {
        private BrandMemberCardDO card;
        private List<BrandMemberCardBalanceDO> balances;
        private int remainingTimes;
        private int totalTimes;
        /** 建议退款：实收 × 剩余次数 / 总次数（向下取整），仅供参考，以操作员填写为准 */
        private long suggestedRefund;
    }

    /** 核销匹配结果 */
    public record Match(BrandMemberCardDO card, BrandMemberCardBalanceDO balance) {
    }

    // ==================== 卡种 ====================

    public BrandMemberCardTypeDO saveType(CardTypeSave req) {
        String code = StrUtil.trimToEmpty(req.getCode());
        if (code.isEmpty() || code.length() > 32 || StrUtil.isBlank(req.getName())) {
            throw exception(CARD_TYPE_INVALID, "编码 / 名称必填");
        }
        List<Entry> entries = normalizeEntries(req.getEntries());
        String kind = StrUtil.blankToDefault(req.getCardKind(), entries.size() == 1
                ? BrandMemberCardTypeDO.KIND_COUNT : BrandMemberCardTypeDO.KIND_PACKAGE);
        if (!BrandMemberCardTypeDO.KIND_COUNT.equals(kind) && !BrandMemberCardTypeDO.KIND_PACKAGE.equals(kind)) {
            throw exception(CARD_TYPE_INVALID, "cardKind 只能是 COUNT / PACKAGE");
        }
        if (BrandMemberCardTypeDO.KIND_COUNT.equals(kind) && entries.size() != 1) {
            throw exception(CARD_TYPE_INVALID, "次卡只能有一个次数池");
        }
        if (req.getValidDays() == null || req.getValidDays() <= 0 || req.getValidDays() > 3650) {
            throw exception(CARD_TYPE_INVALID, "有效天数 1–3650");
        }
        if (req.getPrice() == null || req.getPrice() < 0) {
            throw exception(CARD_TYPE_INVALID, "售价不能为负");
        }
        if (req.getCurrency() == null || !req.getCurrency().matches("^[A-Z]{3}$")) {
            throw exception(CARD_TYPE_INVALID, "币种必须是 ISO 4217 三位大写字母");
        }
        BrandMemberCardTypeDO existing = cardTypeMapper.selectByCode(code);
        BrandMemberCardTypeDO row = existing != null ? existing : new BrandMemberCardTypeDO();
        row.setCode(code);
        row.setName(req.getName().trim());
        row.setCardKind(kind);
        row.setEntries(JsonUtils.toJsonString(entries));
        row.setValidDays(req.getValidDays());
        row.setPrice(req.getPrice());
        row.setCurrency(req.getCurrency());
        row.setStoreIds(req.getStoreIds() == null || req.getStoreIds().isEmpty() ? null : JsonUtils.toJsonString(req.getStoreIds()));
        row.setStatus(req.getStatus() == null ? 0 : req.getStatus());
        if (existing != null) {
            // 已售出的卡按购卡时的快照生效，改卡种只影响之后售出的卡
            cardTypeMapper.updateById(row);
        } else {
            try {
                cardTypeMapper.insert(row);
            } catch (DuplicateKeyException e) {
                throw exception(CARD_TYPE_CODE_EXISTS);
            }
        }
        return row;
    }

    public List<BrandMemberCardTypeDO> listTypes() {
        return cardTypeMapper.selectListOrdered();
    }

    public BrandMemberCardTypeDO validateType(Long id) {
        BrandMemberCardTypeDO type = id == null ? null : cardTypeMapper.selectById(id);
        if (type == null) {
            throw exception(CARD_TYPE_NOT_EXISTS);
        }
        return type;
    }

    public BrandMemberCardTypeDO getTypeByCode(String code) {
        return code == null ? null : cardTypeMapper.selectByCode(code);
    }

    public List<Entry> entries(BrandMemberCardTypeDO type) {
        return JsonUtils.parseArray(type.getEntries(), Entry.class);
    }

    // ==================== 持卡 ====================

    /**
     * 生成会员的卡（调用方事务内）：按卡种快照生成次数池余额行，写 PURCHASE / IMPORT 流水。幂等：同一幂等键返回已有的卡。
     *
     * @param timesOverride 导入时指定剩余次数（只支持单一次数池的卡种）；null 按卡种次数
     */
    public BrandMemberCardDO createCardInTransaction(Long memberId, BrandMemberCardTypeDO type, String source,
                                                     Long saleStoreId, long pricePaid, String payMethod, String payRef,
                                                     LocalDateTime expiresAtUtc, Integer timesOverride,
                                                     String idempotencyKey, LocalDateTime nowUtc) {
        BrandMemberCardDO existing = cardMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        List<Entry> entries = entries(type);
        if (timesOverride != null && (entries.size() != 1 || timesOverride <= 0)) {
            throw exception(CARD_TYPE_INVALID, "指定剩余次数只支持单一次数池的卡种，且次数必须为正");
        }
        BrandMemberCardDO card = new BrandMemberCardDO();
        card.setMemberId(memberId);
        card.setCardTypeId(type.getId());
        card.setCardName(type.getName());
        card.setStatus(BrandMemberCardDO.ACTIVE);
        card.setSource(source);
        card.setSaleStoreId(saleStoreId);
        card.setPricePaid(pricePaid);
        card.setCurrency(type.getCurrency());
        card.setPayMethod(payMethod);
        card.setPayRef(payRef);
        card.setRefundAmount(0L);
        card.setStoreIds(type.getStoreIds());
        card.setExpiresAtUtc(expiresAtUtc);
        card.setCreatedAtUtc(nowUtc);
        card.setIdempotencyKey(idempotencyKey);
        cardMapper.insert(card);
        String entryType = BrandMemberCardDO.SOURCE_IMPORT.equals(source)
                ? BrandMemberCardLedgerDO.IMPORT : BrandMemberCardLedgerDO.PURCHASE;
        for (int i = 0; i < entries.size(); i++) {
            int times = timesOverride != null ? timesOverride : entries.get(i).getTimes();
            BrandMemberCardBalanceDO balance = new BrandMemberCardBalanceDO();
            balance.setCardId(card.getId());
            balance.setMemberId(memberId);
            balance.setEntryNo(i);
            // 名称：登记的名称 + 按编号登记项的名称（展示用；也让没带编号的明细，如网关离线加单，能按名称兼容匹配）
            List<ItemRef> refs = entries.get(i).getRefs();
            LinkedHashSet<String> names = new LinkedHashSet<>(entries.get(i).getItems() == null ? List.of() : entries.get(i).getItems());
            if (refs != null) {
                refs.stream().map(ItemRef::getName).filter(StrUtil::isNotBlank).forEach(names::add);
            }
            balance.setItems(JsonUtils.toJsonString(names));
            balance.setItemRefs(refs == null || refs.isEmpty() ? null
                    : JsonUtils.toJsonString(refs.stream().map(ItemRef::key).toList()));
            balance.setTotalTimes(times);
            balance.setRemainingTimes(times);
            cardBalanceMapper.insert(balance);
            insertLedger(card, balance.getId(), entryType, times, times, saleStoreId, null, null,
                    i == 0 ? pricePaid : 0, null, idempotencyKey + ":" + i, nowUtc);
        }
        return card;
    }

    public BrandMemberCardDO getCard(Long id) {
        return id == null ? null : cardMapper.selectById(id);
    }

    public BrandMemberCardDO getCardByKey(String idempotencyKey) {
        return cardMapper.selectByIdempotencyKey(idempotencyKey);
    }

    public BrandMemberCardDO validateCard(Long id) {
        BrandMemberCardDO card = getCard(id);
        if (card == null) {
            throw exception(CARD_NOT_EXISTS);
        }
        return card;
    }

    public CardDetail detail(Long id) {
        return toDetail(validateCard(id), null);
    }

    public List<CardDetail> listByMember(Long memberId) {
        memberService.validateMember(memberId);
        List<BrandMemberCardDO> cards = cardMapper.selectListByMember(memberId);
        if (cards.isEmpty()) {
            return List.of();
        }
        Map<Long, List<BrandMemberCardBalanceDO>> balances = new HashMap<>();
        cardBalanceMapper.selectListByCards(cards.stream().map(BrandMemberCardDO::getId).toList())
                .forEach(b -> balances.computeIfAbsent(b.getCardId(), k -> new ArrayList<>()).add(b));
        return cards.stream().map(c -> toDetail(c, balances.getOrDefault(c.getId(), List.of()))).toList();
    }

    public List<BrandMemberCardLedgerDO> ledger(Long cardId) {
        validateCard(cardId);
        return cardLedgerMapper.selectListByCard(cardId);
    }

    // ==================== 核销 / 归还 ====================

    /**
     * 明细名称去掉末尾的全角括号说明：钟房写账的服务明细是"项目名（工号 号，点钟）"，卡种登记的是项目名。
     * 账单明细带商品 / 服务项目编号（ref_type / ref_id）时优先按编号匹配，名称匹配作兼容（老卡、老明细、离线明细）。
     */
    static String baseItemName(String itemName) {
        if (itemName == null) {
            return null;
        }
        String s = itemName.strip();
        int i = s.lastIndexOf('（');
        return i > 0 && s.endsWith("）") ? s.substring(0, i).strip() : s;
    }

    /**
     * 核销前校验（只读）：卡属于该会员、可用、未过期、适用本店，且有覆盖该明细名称、剩余次数足够的次数池（多个时取剩余最少的先用）。
     */
    public Match match(Long cardId, Long memberId, Long storeId, String itemName, int times, LocalDateTime nowUtc) {
        return match(cardId, memberId, storeId, itemName, null, null, times, nowUtc);
    }

    /**
     * 同上，明细带关联对象（refType + refId）时优先用按编号登记的次数池：有编号命中的次数池就只在这些池里选；
     * 没有再按名称（含 "*"）匹配。
     */
    public Match match(Long cardId, Long memberId, Long storeId, String itemName, String refType, Long refId, int times,
                       LocalDateTime nowUtc) {
        BrandMemberCardDO card = validateCard(cardId);
        if (!Objects.equals(card.getMemberId(), memberId)) {
            throw exception(CARD_NOT_EXISTS);
        }
        checkUsable(card, storeId, nowUtc);
        List<BrandMemberCardBalanceDO> all = cardBalanceMapper.selectListByCard(cardId);
        List<BrandMemberCardBalanceDO> candidates = new ArrayList<>();
        if (refType != null && refId != null) {
            String key = refType + ":" + refId;
            for (BrandMemberCardBalanceDO b : all) {
                if (b.getItemRefs() != null && JsonUtils.parseArray(b.getItemRefs(), String.class).contains(key)) {
                    candidates.add(b);
                }
            }
        }
        if (candidates.isEmpty()) {
            for (BrandMemberCardBalanceDO b : all) {
                List<String> items = JsonUtils.parseArray(b.getItems(), String.class);
                if (items.contains(ANY_ITEM) || items.contains(itemName) || items.contains(baseItemName(itemName))) {
                    candidates.add(b);
                }
            }
        }
        BrandMemberCardBalanceDO best = null;
        boolean applicable = !candidates.isEmpty();
        for (BrandMemberCardBalanceDO b : candidates) {
            if (b.getRemainingTimes() >= times && (best == null || b.getRemainingTimes() < best.getRemainingTimes())) {
                best = b;
            }
        }
        if (!applicable) {
            throw exception(CARD_ITEM_NOT_APPLICABLE, itemName);
        }
        if (best == null) {
            throw exception(CARD_TIMES_NOT_ENOUGH);
        }
        return new Match(card, best);
    }

    /**
     * 核销（调用方事务内）：条件原子扣减次数 → 写 REDEEM 流水；全部次数用完时卡变 USED_UP。幂等键重复返回已有流水。
     */
    public BrandMemberCardLedgerDO redeemInTransaction(Match match, int times, Long billId, Long billItemId, long amount,
                                                       Long storeId, String idempotencyKey, LocalDateTime nowUtc) {
        BrandMemberCardLedgerDO existing = cardLedgerMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        BrandMemberCardDO card = match.card();
        if (cardBalanceMapper.deduct(match.balance().getId(), times) != 1) {
            throw exception(CARD_TIMES_NOT_ENOUGH);
        }
        BrandMemberCardBalanceDO after = cardBalanceMapper.selectById(match.balance().getId());
        BrandMemberCardLedgerDO ledger = insertLedger(card, after.getId(), BrandMemberCardLedgerDO.REDEEM, -times,
                after.getRemainingTimes(), storeId, billId, billItemId, amount, null, idempotencyKey, nowUtc);
        if (cardBalanceMapper.selectListByCard(card.getId()).stream().allMatch(b -> b.getRemainingTimes() == 0)) {
            cardMapper.updateStatusIf(card.getId(), BrandMemberCardDO.ACTIVE, BrandMemberCardDO.USED_UP, nowUtc, 0);
        }
        return ledger;
    }

    /**
     * 归还（调用方事务内，取消结账 / 撤销抵扣）：按核销流水的幂等键找到核销记录，条件原子加回次数，写 RELEASE 流水；
     * 卡若因此从 USED_UP 恢复为 ACTIVE。没有对应核销或已归还过则什么都不做。
     */
    public void releaseInTransaction(String redeemKey, String releaseKey, Long storeId, LocalDateTime nowUtc) {
        BrandMemberCardLedgerDO redeem = cardLedgerMapper.selectByIdempotencyKey(redeemKey);
        if (redeem == null || cardLedgerMapper.selectByIdempotencyKey(releaseKey) != null) {
            return;
        }
        int times = -redeem.getTimesDelta();
        if (cardBalanceMapper.restore(redeem.getBalanceId(), times) != 1) {
            throw exception(CARD_NOT_ACTIVE, "次数池异常");
        }
        BrandMemberCardDO card = cardMapper.selectById(redeem.getCardId());
        BrandMemberCardBalanceDO after = cardBalanceMapper.selectById(redeem.getBalanceId());
        insertLedger(card, after.getId(), BrandMemberCardLedgerDO.RELEASE, times, after.getRemainingTimes(), storeId,
                redeem.getBillId(), redeem.getBillItemId(), redeem.getAmount(), null, releaseKey, nowUtc);
        cardMapper.updateStatusIf(card.getId(), BrandMemberCardDO.USED_UP, BrandMemberCardDO.ACTIVE, null, 0);
    }

    // ==================== 退卡 / 过期 ====================

    /**
     * 退卡（调用方事务内）：ACTIVE / USED_UP → REFUNDED，各次数池按读到的剩余条件清零（期间被核销则失败回滚），写 REFUND 流水。
     * 退款金额由操作员填写（不超过实收），资金退回由调用方处理（营销模块：现金登记或退回储值）。
     */
    public BrandMemberCardDO refundInTransaction(Long cardId, long refundAmount, String reason, Long storeId,
                                                 String idempotencyKey, LocalDateTime nowUtc) {
        BrandMemberCardDO card = validateCard(cardId);
        if (cardLedgerMapper.selectByIdempotencyKey(idempotencyKey + ":0") != null) {
            return card; // 重放
        }
        if (refundAmount < 0 || refundAmount > card.getPricePaid()) {
            throw exception(CARD_REFUND_INVALID, "0 到实收 " + card.getPricePaid());
        }
        if (!(BrandMemberCardDO.ACTIVE.equals(card.getStatus()) || BrandMemberCardDO.USED_UP.equals(card.getStatus()))
                || cardMapper.updateStatusIf(cardId, card.getStatus(), BrandMemberCardDO.REFUNDED, nowUtc, refundAmount) != 1) {
            throw exception(CARD_NOT_ACTIVE, card.getStatus());
        }
        clearBalances(card, BrandMemberCardLedgerDO.REFUND, refundAmount, StrUtil.maxLength(reason, 250), storeId,
                idempotencyKey, nowUtc);
        return cardMapper.selectById(cardId);
    }

    /** 过期任务：到期仍 ACTIVE 的卡逐张（各自事务）置为 EXPIRED、次数清零、写 EXPIRE 流水。返回处理张数 */
    public int expireDue(LocalDateTime nowUtc) {
        int n = 0;
        for (BrandMemberCardDO card : cardMapper.selectExpired(nowUtc)) {
            Boolean done = transactionTemplate.execute(status -> {
                if (cardMapper.updateStatusIf(card.getId(), BrandMemberCardDO.ACTIVE, BrandMemberCardDO.EXPIRED, nowUtc, 0) != 1) {
                    return false;
                }
                clearBalances(card, BrandMemberCardLedgerDO.EXPIRE, 0, null, null, "expire:" + card.getId(), nowUtc);
                return true;
            });
            if (Boolean.TRUE.equals(done)) {
                n++;
            }
        }
        return n;
    }

    // ==================== 内部 ====================

    public void checkUsable(BrandMemberCardDO card, Long storeId, LocalDateTime nowUtc) {
        if (!BrandMemberCardDO.ACTIVE.equals(card.getStatus())) {
            throw exception(CARD_NOT_ACTIVE, card.getStatus());
        }
        if (!card.getExpiresAtUtc().isAfter(nowUtc)) {
            throw exception(CARD_EXPIRED);
        }
        if (!storeAllowed(card.getStoreIds(), storeId)) {
            throw exception(CARD_STORE_DENIED);
        }
    }

    public static boolean storeAllowed(String storeIdsJson, Long storeId) {
        if (StrUtil.isBlank(storeIdsJson)) {
            return true;
        }
        return JsonUtils.parseArray(storeIdsJson, Long.class).contains(storeId);
    }

    private void clearBalances(BrandMemberCardDO card, String entryType, long amount, String note, Long storeId,
                               String keyPrefix, LocalDateTime nowUtc) {
        boolean first = true;
        for (BrandMemberCardBalanceDO b : cardBalanceMapper.selectListByCard(card.getId())) {
            int remaining = b.getRemainingTimes();
            if (cardBalanceMapper.clear(b.getId(), remaining) != 1) {
                throw exception(CARD_NOT_ACTIVE, "次数刚刚发生变动，请重试");
            }
            insertLedger(card, b.getId(), entryType, -remaining, 0, storeId, null, null, first ? amount : 0, note,
                    keyPrefix + ":" + b.getEntryNo(), nowUtc);
            first = false;
        }
    }

    private BrandMemberCardLedgerDO insertLedger(BrandMemberCardDO card, Long balanceId, String type, int delta,
                                                 int remainingAfter, Long storeId, Long billId, Long billItemId,
                                                 long amount, String note, String key, LocalDateTime nowUtc) {
        BrandMemberCardLedgerDO ledger = new BrandMemberCardLedgerDO();
        ledger.setCardId(card.getId());
        ledger.setBalanceId(balanceId);
        ledger.setMemberId(card.getMemberId());
        ledger.setEntryType(type);
        ledger.setTimesDelta(delta);
        ledger.setRemainingAfter(remainingAfter);
        ledger.setOccurredStoreId(storeId);
        ledger.setBillId(billId);
        ledger.setBillItemId(billItemId);
        ledger.setAmount(amount);
        ledger.setNote(note);
        ledger.setIdempotencyKey(key);
        ledger.setCreatedAtUtc(nowUtc);
        cardLedgerMapper.insert(ledger);
        return ledger;
    }

    private CardDetail toDetail(BrandMemberCardDO card, List<BrandMemberCardBalanceDO> balances) {
        CardDetail d = new CardDetail();
        d.setCard(card);
        d.setBalances(balances != null ? balances : cardBalanceMapper.selectListByCard(card.getId()));
        d.setRemainingTimes(d.getBalances().stream().mapToInt(BrandMemberCardBalanceDO::getRemainingTimes).sum());
        d.setTotalTimes(d.getBalances().stream().mapToInt(BrandMemberCardBalanceDO::getTotalTimes).sum());
        d.setSuggestedRefund(d.getTotalTimes() == 0 ? 0
                : Math.multiplyExact(card.getPricePaid(), (long) d.getRemainingTimes()) / d.getTotalTimes());
        return d;
    }

    private static List<Entry> normalizeEntries(List<Entry> entries) {
        if (entries == null || entries.isEmpty() || entries.size() > 20) {
            throw exception(CARD_TYPE_INVALID, "至少一个、最多 20 个次数池");
        }
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e == null || e.getTimes() == null || e.getTimes() <= 0 || e.getTimes() > 10_000) {
                throw exception(CARD_TYPE_INVALID, "次数 1–10000");
            }
            List<String> items = e.getItems() == null ? List.of() : e.getItems().stream()
                    .filter(StrUtil::isNotBlank).map(String::trim).distinct().toList();
            List<ItemRef> refs = normalizeRefs(e.getRefs());
            if ((items.isEmpty() && refs.isEmpty()) || items.stream().anyMatch(s -> s.length() > 64)) {
                throw exception(CARD_TYPE_INVALID, "适用明细名称或适用商品 / 服务项目至少一项（\"*\" 为任意），名称每个不超过 64 字");
            }
            Entry n = new Entry();
            n.setItems(items);
            n.setRefs(refs.isEmpty() ? null : refs);
            n.setTimes(e.getTimes());
            out.add(n);
        }
        return out;
    }

    private static List<ItemRef> normalizeRefs(List<ItemRef> refs) {
        if (refs == null || refs.isEmpty()) {
            return List.of();
        }
        if (refs.size() > 200) {
            throw exception(CARD_TYPE_INVALID, "每个次数池最多 200 个适用商品 / 服务项目");
        }
        Map<String, ItemRef> out = new LinkedHashMap<>();
        for (ItemRef r : refs) {
            if (r == null || !REF_TYPES.contains(r.getRefType()) || r.getRefId() == null) {
                throw exception(CARD_TYPE_INVALID, "适用项类型只能是 SVC_PRODUCT（商品）/ CLOCK_ITEM（服务项目），且编号必填");
            }
            ItemRef n = new ItemRef();
            n.setRefType(r.getRefType());
            n.setRefId(r.getRefId());
            n.setCode(cut(StrUtil.trimToNull(r.getCode())));
            n.setName(cut(StrUtil.trimToNull(r.getName())));
            out.putIfAbsent(n.key(), n);
        }
        return new ArrayList<>(out.values());
    }

    private static String cut(String s) {
        return s == null || s.length() <= 64 ? s : s.substring(0, 64);
    }

}
