package cn.iocoder.yudao.module.marketing.service;

import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.marketing.controller.admin.vo.MktCouponPageItemVO;
import cn.iocoder.yudao.module.marketing.controller.admin.vo.MktCouponPageReqVO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponDO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponTemplateDO;
import cn.iocoder.yudao.module.marketing.dal.mysql.MktCouponMapper;
import cn.iocoder.yudao.module.marketing.dal.mysql.MktCouponTemplateMapper;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberMapper;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.*;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.MEMBER_DISABLED;

/**
 * 优惠券（品牌级）：模板、发券（活动 / 领取 / 积分兑换 / 充值送 / 手工）、核销与归还、过期。
 * <ul>
 *     <li>发券：模板行条件原子累加已发数量（不超过总量，同时持有模板行锁）→ 锁内校验每人限领 → 写券；幂等键唯一</li>
 *     <li>核销：券行条件原子更新 UNUSED → USED（未过期），与账单折扣明细同一事务（见 MemberBenefitCheckoutService）</li>
 *     <li>归还：只归还由该账单核销的券（USED → UNUSED）；已过了有效期的券归还后由过期任务处理</li>
 * </ul>
 */
@Service
public class MktCouponService {

    public static final String SOURCE_CAMPAIGN = "CAMPAIGN";
    public static final String SOURCE_CLAIM = "CLAIM";
    public static final String SOURCE_POINTS = "POINTS";
    public static final String SOURCE_RECHARGE = "RECHARGE";
    public static final String SOURCE_MANUAL = "MANUAL";

    @Resource
    private MktCouponTemplateMapper mktCouponTemplateMapper;
    @Resource
    private MktCouponMapper mktCouponMapper;
    @Resource
    private BrandMemberService memberService;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private BrandMemberMapper mktCouponMemberMapper;

    @Data
    public static class TemplateSave {
        private String code;
        private String name;
        private String couponType;
        private Long faceValue;
        private Long minSpend;
        private Long maxDiscount;
        private String currency;
        private Integer validDays;
        private List<Long> storeIds;
        private Integer totalQuota;
        private Integer perMemberLimit;
        private Boolean claimable;
        private Long exchangePoints;
        private Integer status;
    }

    // ==================== 模板 ====================

    public MktCouponTemplateDO saveTemplate(TemplateSave req) {
        String code = StrUtil.trimToEmpty(req.getCode());
        if (code.isEmpty() || code.length() > 32 || StrUtil.isBlank(req.getName())) {
            throw exception(COUPON_TEMPLATE_INVALID, "编码 / 名称必填");
        }
        String type = req.getCouponType();
        if (!MktCouponTemplateDO.CASH.equals(type) && !MktCouponTemplateDO.DISCOUNT.equals(type)) {
            throw exception(COUPON_TEMPLATE_INVALID, "类型只能是 CASH / DISCOUNT");
        }
        long face = req.getFaceValue() == null ? 0 : req.getFaceValue();
        if (face <= 0 || (MktCouponTemplateDO.DISCOUNT.equals(type) && face >= 10000)) {
            throw exception(COUPON_TEMPLATE_INVALID, "立减金额必须 > 0；折扣为实付万分比 1–9999");
        }
        if (req.getValidDays() == null || req.getValidDays() <= 0 || req.getValidDays() > 3650) {
            throw exception(COUPON_TEMPLATE_INVALID, "有效天数 1–3650");
        }
        if (req.getCurrency() == null || !req.getCurrency().matches("^[A-Z]{3}$")) {
            throw exception(COUPON_TEMPLATE_INVALID, "币种必须是 ISO 4217 三位大写字母");
        }
        MktCouponTemplateDO existing = mktCouponTemplateMapper.selectByCode(code);
        MktCouponTemplateDO row = new MktCouponTemplateDO();
        row.setCode(code);
        row.setName(req.getName().trim());
        row.setCouponType(type);
        row.setFaceValue(face);
        row.setMinSpend(nonNegative(req.getMinSpend(), "门槛"));
        row.setMaxDiscount(nonNegative(req.getMaxDiscount(), "最多抵扣"));
        row.setCurrency(req.getCurrency());
        row.setValidDays(req.getValidDays());
        row.setStoreIds(req.getStoreIds() == null || req.getStoreIds().isEmpty() ? null : JsonUtils.toJsonString(req.getStoreIds()));
        row.setTotalQuota(Math.toIntExact(nonNegative(req.getTotalQuota() == null ? null : req.getTotalQuota().longValue(), "总量")));
        row.setPerMemberLimit(Math.toIntExact(nonNegative(req.getPerMemberLimit() == null ? null : req.getPerMemberLimit().longValue(), "每人限领")));
        row.setClaimable(Boolean.TRUE.equals(req.getClaimable()));
        row.setExchangePoints(nonNegative(req.getExchangePoints(), "兑换积分"));
        row.setStatus(req.getStatus() == null ? 0 : req.getStatus());
        if (existing != null) {
            if (row.getTotalQuota() != 0 && row.getTotalQuota() < existing.getIssuedCount()) {
                throw exception(COUPON_TEMPLATE_INVALID, "总量不能小于已发数量 " + existing.getIssuedCount());
            }
            row.setId(existing.getId());
            mktCouponTemplateMapper.updateById(row);
            return mktCouponTemplateMapper.selectById(existing.getId());
        }
        row.setIssuedCount(0);
        try {
            mktCouponTemplateMapper.insert(row);
        } catch (DuplicateKeyException e) {
            throw exception(COUPON_TEMPLATE_CODE_EXISTS);
        }
        return row;
    }

    public List<MktCouponTemplateDO> listTemplates() {
        return mktCouponTemplateMapper.selectListOrdered();
    }

    public MktCouponTemplateDO validateTemplate(Long id) {
        MktCouponTemplateDO t = id == null ? null : mktCouponTemplateMapper.selectById(id);
        if (t == null) {
            throw exception(COUPON_TEMPLATE_NOT_EXISTS);
        }
        return t;
    }

    public MktCouponTemplateDO getTemplate(Long id) {
        return id == null ? null : mktCouponTemplateMapper.selectById(id);
    }

    // ==================== 发券 ====================

    /**
     * 发券（调用方事务内）：幂等键已存在返回已有券；配额条件累加（持模板行锁）→ 每人限领 → 写券。
     */
    public MktCouponDO issueInTransaction(MktCouponTemplateDO template, Long memberId, String source, Long campaignId,
                                          String idempotencyKey, LocalDateTime nowUtc) {
        MktCouponDO existing = mktCouponMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return existing;
        }
        if (mktCouponTemplateMapper.takeQuota(template.getId()) != 1) {
            throw exception(COUPON_QUOTA_EXHAUSTED);
        }
        if (template.getPerMemberLimit() > 0
                && mktCouponMapper.countByTemplateAndMember(template.getId(), memberId) >= template.getPerMemberLimit()) {
            throw exception(COUPON_MEMBER_LIMIT);
        }
        MktCouponDO coupon = new MktCouponDO();
        coupon.setTemplateId(template.getId());
        coupon.setMemberId(memberId);
        coupon.setCouponNo("C" + nowUtc.toLocalDate().toString().replace("-", "").substring(2)
                + RandomUtil.randomNumbers(10));
        coupon.setStatus(MktCouponDO.UNUSED);
        coupon.setSource(source);
        coupon.setCampaignId(campaignId);
        coupon.setIssuedAtUtc(nowUtc);
        coupon.setExpiresAtUtc(nowUtc.plusDays(template.getValidDays()));
        coupon.setDiscountAmount(0L);
        coupon.setIdempotencyKey(idempotencyKey);
        mktCouponMapper.insert(coupon);
        return coupon;
    }

    /** 发券（自带事务；并发重放同一幂等键时返回先到的那张） */
    public MktCouponDO issue(Long templateId, Long memberId, String source, Long campaignId, String idempotencyKey,
                             LocalDateTime nowUtc) {
        MktCouponTemplateDO template = validateTemplate(templateId);
        BrandMemberDO member = memberService.validateMember(memberId);
        if (member.getStatus() != BrandMemberDO.STATUS_NORMAL) {
            throw exception(MEMBER_DISABLED);
        }
        try {
            return transactionTemplate.execute(s -> issueInTransaction(template, memberId, source, campaignId,
                    idempotencyKey, nowUtc));
        } catch (DuplicateKeyException e) {
            MktCouponDO winner = mktCouponMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return winner;
            }
            throw e;
        }
    }

    /** 会员领取（模板须允许领取；每人限领由模板控制） */
    public MktCouponDO claim(Long templateId, Long memberId, String idempotencyKey, LocalDateTime nowUtc) {
        MktCouponTemplateDO template = validateTemplate(templateId);
        if (!Boolean.TRUE.equals(template.getClaimable())) {
            throw exception(COUPON_NOT_CLAIMABLE);
        }
        return issue(templateId, memberId, SOURCE_CLAIM, null, "claim:" + idempotencyKey, nowUtc);
    }

    public List<MktCouponDO> listByMember(Long memberId) {
        return mktCouponMapper.selectListByMember(memberId);
    }

    /** 券记录分页（全品牌）：附模板名称、会员昵称（不含手机号）与实际状态 */
    public PageResult<MktCouponPageItemVO> page(MktCouponPageReqVO req, LocalDateTime nowUtc) {
        String status = null;
        if (StrUtil.isNotBlank(req.getStatus())) {
            status = req.getStatus().trim().toUpperCase(Locale.ROOT);
            if (!Set.of(MktCouponDO.UNUSED, MktCouponDO.USED, MktCouponDO.EXPIRED, MktCouponDO.REVOKED).contains(status)) {
                throw exception(COUPON_STATUS_INVALID, req.getStatus());
            }
        }
        PageResult<MktCouponDO> page = mktCouponMapper.selectPage(req, req.getTemplateId(), status, req.getMemberId(),
                StrUtil.emptyToNull(req.getSource()), req.getCampaignId(), req.getUsedStoreId(),
                StrUtil.emptyToNull(StrUtil.trim(req.getCouponNo())), nowUtc);
        if (page.getList().isEmpty()) {
            return new PageResult<>(List.of(), page.getTotal());
        }
        Map<Long, String> templateNames = new HashMap<>();
        mktCouponTemplateMapper.selectByIds(page.getList().stream().map(MktCouponDO::getTemplateId).collect(Collectors.toSet()))
                .forEach(t -> templateNames.put(t.getId(), t.getName()));
        Map<Long, String> nicknames = new HashMap<>();
        mktCouponMemberMapper.selectByIds(page.getList().stream().map(MktCouponDO::getMemberId).collect(Collectors.toSet()))
                .forEach(m -> nicknames.put(m.getId(), m.getNickname()));
        List<MktCouponPageItemVO> items = new ArrayList<>(page.getList().size());
        for (MktCouponDO c : page.getList()) {
            MktCouponPageItemVO vo = BeanUtils.toBean(c, MktCouponPageItemVO.class);
            vo.setTemplateName(templateNames.get(c.getTemplateId()));
            vo.setMemberNickname(nicknames.get(c.getMemberId()));
            vo.setEffectiveStatus(MktCouponDO.UNUSED.equals(c.getStatus()) && c.getExpiresAtUtc() != null
                    && !c.getExpiresAtUtc().isAfter(nowUtc) ? MktCouponDO.EXPIRED : c.getStatus());
            items.add(vo);
        }
        return new PageResult<>(items, page.getTotal());
    }

    public MktCouponDO validateCouponByKey(String idempotencyKey) {
        MktCouponDO c = mktCouponMapper.selectByIdempotencyKey(idempotencyKey);
        if (c == null) {
            throw exception(COUPON_NOT_EXISTS);
        }
        return c;
    }

    public MktCouponDO validateCoupon(Long id) {
        MktCouponDO c = id == null ? null : mktCouponMapper.selectById(id);
        if (c == null) {
            throw exception(COUPON_NOT_EXISTS);
        }
        return c;
    }

    // ==================== 核销 / 归还 / 过期 ====================

    /**
     * 计算抵扣金额（只读）：校验状态、有效期、门店、币种、门槛；返回不超过应收的抵扣额。
     *
     * @param due 当前应收（核销前）
     */
    public long discountFor(MktCouponDO coupon, Long storeId, String storeCurrency, long due, LocalDateTime nowUtc) {
        if (!MktCouponDO.UNUSED.equals(coupon.getStatus())) {
            throw exception(COUPON_NOT_USABLE, coupon.getStatus());
        }
        if (!coupon.getExpiresAtUtc().isAfter(nowUtc)) {
            throw exception(COUPON_NOT_USABLE, "已过期");
        }
        MktCouponTemplateDO t = validateTemplate(coupon.getTemplateId());
        if (!BrandMemberCardService.storeAllowed(t.getStoreIds(), storeId)) {
            throw exception(COUPON_STORE_DENIED);
        }
        if (!t.getCurrency().equals(storeCurrency)) {
            throw exception(COUPON_CURRENCY_MISMATCH);
        }
        if (due < t.getMinSpend()) {
            throw exception(COUPON_MIN_SPEND, t.getMinSpend());
        }
        long amount;
        if (MktCouponTemplateDO.CASH.equals(t.getCouponType())) {
            amount = t.getFaceValue();
        } else {
            amount = Math.multiplyExact(due, 10000 - t.getFaceValue()) / 10000;
            if (t.getMaxDiscount() > 0) {
                amount = Math.min(amount, t.getMaxDiscount());
            }
        }
        return Math.min(amount, due);
    }

    /** 核销（调用方事务内）：条件原子更新，失败说明已被用 / 过期 */
    public void useInTransaction(Long couponId, Long billId, Long storeId, long amount, LocalDateTime nowUtc) {
        if (mktCouponMapper.use(couponId, billId, storeId, nowUtc, amount) != 1) {
            throw exception(COUPON_NOT_USABLE, "已被使用或已过期");
        }
    }

    /** 归还（调用方事务内） */
    public void releaseInTransaction(Long couponId, Long billId) {
        mktCouponMapper.release(couponId, billId);
    }

    /** 作废未使用的券 */
    public void revoke(Long couponId) {
        validateCoupon(couponId);
        if (mktCouponMapper.revoke(couponId) != 1) {
            throw exception(COUPON_NOT_USABLE, "只能作废未使用的券");
        }
    }

    /** 过期任务：到期未使用的券置为 EXPIRED，返回张数 */
    public int expireDue(LocalDateTime nowUtc) {
        int n = 0;
        List<MktCouponDO> batch;
        do {
            batch = mktCouponMapper.selectExpired(nowUtc);
            for (MktCouponDO c : batch) {
                n += mktCouponMapper.expire(c.getId(), nowUtc);
            }
        } while (batch.size() >= 500);
        return n;
    }

    private static long nonNegative(Long v, String label) {
        if (v == null) {
            return 0;
        }
        if (v < 0) {
            throw exception(COUPON_TEMPLATE_INVALID, label + "不能为负");
        }
        return v;
    }

}
