package cn.iocoder.yudao.module.marketing.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import cn.iocoder.yudao.module.marketing.dal.mysql.*;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvLedgerDO;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.MonthDay;
import java.util.*;
import java.util.function.Consumer;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.*;

/**
 * 营销活动（品牌级）：
 * <ul>
 *     <li>COUPON_PUSH 人群发券：按人群圈选，ONCE 只执行一次 / DAILY 每个营业日一次</li>
 *     <li>BIRTHDAY 生日关怀：每天圈"生日在今天起 daysBefore 天内"的会员，每人每年一次</li>
 *     <li>DORMANT 沉睡唤醒：每天圈"到过店且 dormantDays 天未到店"的会员，同一段沉睡只触达一次（按最近到店营业日去重）</li>
 *     <li>RECHARGE_BONUS 充值送：不主动触达；充值时按档位送赠送金 / 券（与储值充值同一事务）</li>
 * </ul>
 * 执行幂等：批次（活动 + ONCE / 营业日）唯一；每个会员每个去重周期一条触达记录（唯一键），中断后重跑只补没做完的会员；
 * 发券幂等键由活动 + 去重周期 + 会员派生。频控只拦消息不拦券；退订默认也只拦消息，配置 marketing.unsubscribe.blockCoupon=true 时连券也不发。
 */
@Slf4j
@Service
public class MktCampaignService {

    @Resource
    private MktCampaignMapper mktCampaignMapper;
    @Resource
    private MktCampaignRunMapper mktCampaignRunMapper;
    @Resource
    private MktTouchMapper mktTouchMapper;
    @Resource
    private MktCouponMapper mktCouponMapper;
    @Resource
    private MktRechargeGrantMapper mktRechargeGrantMapper;
    @Resource
    private MktSegmentService mktSegmentService;
    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private MktTouchService mktTouchService;
    @Resource
    private BrandMemberService memberService;
    @Resource
    private StoredValueService storedValueService;
    @Resource
    private TransactionTemplate transactionTemplate;

    @Data
    public static class CampaignSave {
        private Long id;
        private String name;
        private String campaignType;
        private Long segmentId;
        private Long couponTemplateId;
        private String channel;
        private String messageTemplate;
        private Params params;
        private String schedule;
        private LocalDateTime startAtUtc;
        private LocalDateTime endAtUtc;
    }

    @Data
    public static class Params {
        /** 生日关怀：提前几天（0 为当天） */
        private Integer daysBefore;
        /** 沉睡唤醒：多少天未到店 */
        private Integer dormantDays;
        /** 充值送档位 */
        private List<Tier> tiers;
    }

    @Data
    public static class Tier {
        /** 充值本金不低于 */
        private Long minPrincipal;
        /** 送赠送金 */
        private Long bonus;
        /** 送券（可空） */
        private Long couponTemplateId;
    }

    @Data
    public static class RechargeResult {
        private MktRechargeGrantDO grant;
        private SvLedgerDO ledger;
        private MktCouponDO coupon;
        /** 命中的活动（空为未命中，只充值） */
        private Long campaignId;
    }

    @Data
    public static class Stats {
        private Long campaignId;
        private String name;
        private String campaignType;
        private int touches;
        private int sent;
        private int failed;
        private int skippedFreq;
        private int skippedUnsub;
        private int skippedNoContact;
        private int couponOnly;
        private int couponsIssued;
        private int couponsUsed;
        private long couponDiscount;
        /** 到店：归因窗口内结清账单的触达数 */
        private int visits;
        /** 带来消费：这些账单应收合计 */
        private long revenue;
        private int recharges;
        private long rechargePrincipal;
        private long rechargeBonus;
        private List<MktCampaignRunDO> runs;
    }

    // ==================== 维护 ====================

    public MktCampaignDO save(CampaignSave req) {
        if (StrUtil.isBlank(req.getName()) || req.getName().length() > 64) {
            throw exception(CAMPAIGN_INVALID, "名称 1–64 字");
        }
        String type = StrUtil.nullToEmpty(req.getCampaignType());
        Params params = req.getParams() == null ? new Params() : req.getParams();
        String schedule = StrUtil.blankToDefault(req.getSchedule(), MktCampaignDO.ONCE);
        switch (type) {
            case MktCampaignDO.TYPE_COUPON_PUSH -> {
                mktSegmentService.validateSegment(req.getSegmentId());
                if (!MktCampaignDO.ONCE.equals(schedule) && !MktCampaignDO.DAILY.equals(schedule)) {
                    throw exception(CAMPAIGN_INVALID, "schedule 只能是 ONCE / DAILY");
                }
            }
            case MktCampaignDO.TYPE_BIRTHDAY -> {
                int d = params.getDaysBefore() == null ? 0 : params.getDaysBefore();
                if (d < 0 || d > 30) {
                    throw exception(CAMPAIGN_INVALID, "生日提前天数 0–30");
                }
                params.setDaysBefore(d);
                schedule = MktCampaignDO.DAILY;
            }
            case MktCampaignDO.TYPE_DORMANT -> {
                if (params.getDormantDays() == null || params.getDormantDays() < 1 || params.getDormantDays() > 3650) {
                    throw exception(CAMPAIGN_INVALID, "沉睡天数 1–3650");
                }
                schedule = MktCampaignDO.DAILY;
            }
            case MktCampaignDO.TYPE_RECHARGE_BONUS -> {
                if (params.getTiers() == null || params.getTiers().isEmpty()) {
                    throw exception(CAMPAIGN_INVALID, "充值送至少一个档位");
                }
                for (Tier t : params.getTiers()) {
                    if (t.getMinPrincipal() == null || t.getMinPrincipal() <= 0 || t.getBonus() == null || t.getBonus() < 0
                            || (t.getBonus() == 0 && t.getCouponTemplateId() == null)) {
                        throw exception(CAMPAIGN_INVALID, "档位：本金门槛 > 0，送赠送金 >= 0，赠送金与券至少一样");
                    }
                    if (t.getCouponTemplateId() != null) {
                        mktCouponService.validateTemplate(t.getCouponTemplateId());
                    }
                }
                schedule = MktCampaignDO.ONCE;
            }
            default -> throw exception(CAMPAIGN_INVALID, "类型只能是 COUPON_PUSH / BIRTHDAY / DORMANT / RECHARGE_BONUS");
        }
        if (req.getSegmentId() != null) {
            mktSegmentService.validateSegment(req.getSegmentId());
        }
        if (req.getCouponTemplateId() != null) {
            mktCouponService.validateTemplate(req.getCouponTemplateId());
        }
        if (req.getChannel() != null) {
            MktTouchService.validateChannel(req.getChannel(), false);
            if (StrUtil.isBlank(req.getMessageTemplate())) {
                throw exception(CAMPAIGN_INVALID, "有触达通道时必须填消息模板");
            }
        }
        if (!MktCampaignDO.TYPE_RECHARGE_BONUS.equals(type) && req.getChannel() == null && req.getCouponTemplateId() == null) {
            throw exception(CAMPAIGN_INVALID, "触达通道与券至少一样");
        }
        MktCampaignDO row = new MktCampaignDO();
        row.setName(req.getName().trim());
        row.setCampaignType(type);
        row.setSegmentId(req.getSegmentId());
        row.setCouponTemplateId(req.getCouponTemplateId());
        row.setChannel(req.getChannel());
        row.setMessageTemplate(StrUtil.maxLength(req.getMessageTemplate(), 500));
        row.setParams(JsonUtils.toJsonString(params));
        row.setSchedule(schedule);
        row.setStartAtUtc(req.getStartAtUtc());
        row.setEndAtUtc(req.getEndAtUtc());
        if (req.getId() != null) {
            MktCampaignDO existing = validateCampaign(req.getId());
            if (!MktCampaignDO.DRAFT.equals(existing.getStatus()) && !MktCampaignDO.PAUSED.equals(existing.getStatus())) {
                throw exception(CAMPAIGN_STATUS, existing.getStatus());
            }
            row.setId(existing.getId());
            mktCampaignMapper.updateById(row);
        } else {
            row.setStatus(MktCampaignDO.DRAFT);
            mktCampaignMapper.insert(row);
        }
        return mktCampaignMapper.selectById(row.getId());
    }

    public MktCampaignDO changeStatus(Long id, String action) {
        MktCampaignDO c = validateCampaign(id);
        String to = switch (StrUtil.nullToEmpty(action)) {
            case "activate" -> {
                if (!MktCampaignDO.DRAFT.equals(c.getStatus()) && !MktCampaignDO.PAUSED.equals(c.getStatus())) {
                    throw exception(CAMPAIGN_STATUS, c.getStatus());
                }
                yield MktCampaignDO.ACTIVE;
            }
            case "pause" -> {
                if (!MktCampaignDO.ACTIVE.equals(c.getStatus())) {
                    throw exception(CAMPAIGN_STATUS, c.getStatus());
                }
                yield MktCampaignDO.PAUSED;
            }
            case "end" -> MktCampaignDO.ENDED;
            default -> throw exception(CAMPAIGN_INVALID, "action 只能是 activate / pause / end");
        };
        MktCampaignDO update = new MktCampaignDO();
        update.setId(id);
        update.setStatus(to);
        mktCampaignMapper.updateById(update);
        return mktCampaignMapper.selectById(id);
    }

    public List<MktCampaignDO> list() {
        return mktCampaignMapper.selectListOrdered();
    }

    public MktCampaignDO validateCampaign(Long id) {
        MktCampaignDO c = id == null ? null : mktCampaignMapper.selectById(id);
        if (c == null) {
            throw exception(CAMPAIGN_NOT_EXISTS);
        }
        return c;
    }

    public Params params(MktCampaignDO c) {
        return StrUtil.isBlank(c.getParams()) ? new Params() : JsonUtils.parseObject(c.getParams(), Params.class);
    }

    // ==================== 执行 ====================

    /** 手动执行一次（活动须为进行中）：ONCE 批次为 ONCE，DAILY 批次为品牌今天 */
    public MktCampaignRunDO execute(Long id, LocalDate today, LocalDateTime nowUtc) {
        MktCampaignDO c = validateCampaign(id);
        if (!MktCampaignDO.ACTIVE.equals(c.getStatus()) || MktCampaignDO.TYPE_RECHARGE_BONUS.equals(c.getCampaignType())) {
            throw exception(CAMPAIGN_STATUS, c.getStatus());
        }
        return run(c, MktCampaignDO.DAILY.equals(c.getSchedule()) ? today.toString() : MktCampaignDO.ONCE, today, nowUtc);
    }

    /** 定时任务：执行所有在时间窗内的进行中活动（每个批次只执行一次，已完成的跳过） */
    public List<MktCampaignRunDO> runDue(LocalDate today, LocalDateTime nowUtc) {
        List<MktCampaignRunDO> runs = new ArrayList<>();
        for (MktCampaignDO c : mktCampaignMapper.selectListByStatus(MktCampaignDO.ACTIVE)) {
            if (MktCampaignDO.TYPE_RECHARGE_BONUS.equals(c.getCampaignType()) || !inWindow(c, nowUtc)) {
                continue;
            }
            String runKey = MktCampaignDO.DAILY.equals(c.getSchedule()) ? today.toString() : MktCampaignDO.ONCE;
            MktCampaignRunDO existing = mktCampaignRunMapper.selectByKey(c.getId(), runKey);
            if (existing != null && MktCampaignRunDO.DONE.equals(existing.getStatus())) {
                continue;
            }
            try {
                runs.add(run(c, runKey, today, nowUtc));
            } catch (RuntimeException e) {
                log.error("[runDue][活动 {} 批次 {} 执行失败]", c.getId(), runKey, e);
            }
        }
        return runs;
    }

    private MktCampaignRunDO run(MktCampaignDO c, String runKey, LocalDate today, LocalDateTime nowUtc) {
        MktCampaignRunDO run = mktCampaignRunMapper.selectByKey(c.getId(), runKey);
        if (run != null && MktCampaignRunDO.DONE.equals(run.getStatus())) {
            return run;
        }
        if (run == null) {
            run = new MktCampaignRunDO();
            run.setCampaignId(c.getId());
            run.setRunKey(runKey);
            run.setStatus(MktCampaignRunDO.RUNNING);
            run.setTargeted(0);
            run.setSent(0);
            run.setSkipped(0);
            run.setFailed(0);
            run.setCouponsIssued(0);
            run.setStartedAtUtc(nowUtc);
            try {
                mktCampaignRunMapper.insert(run);
            } catch (DuplicateKeyException e) {
                run = mktCampaignRunMapper.selectByKey(c.getId(), runKey); // 并发执行同一批次：按会员幂等补齐即可
            }
        }
        Params params = params(c);
        MktSegmentService.Conditions cond = c.getSegmentId() == null ? null
                : mktSegmentService.conditions(mktSegmentService.validateSegment(c.getSegmentId()));
        Consumer<LambdaQueryWrapperX<BrandMemberDO>> extra = switch (c.getCampaignType()) {
            case MktCampaignDO.TYPE_BIRTHDAY -> MktSegmentService.birthdayWithin(today, params.getDaysBefore());
            case MktCampaignDO.TYPE_DORMANT -> MktSegmentService.dormantFor(today, params.getDormantDays());
            default -> null;
        };
        List<BrandMemberDO> targets = mktSegmentService.resolve(cond, today, extra);
        MktCouponTemplateDO template = mktCouponService.getTemplate(c.getCouponTemplateId());
        for (BrandMemberDO m : targets) {
            String dedup = dedupKey(c, runKey, m, today);
            if (mktTouchMapper.selectByDedup(c.getId(), m.getId(), dedup) != null) {
                continue; // 已处理（重跑 / 跨日去重）
            }
            try {
                touchMember(c, runKey, dedup, m, template, nowUtc);
            } catch (RuntimeException e) {
                log.warn("[run][活动 {} 会员 {} 触达失败]", c.getId(), m.getId(), e);
            }
        }
        // 计数按触达记录汇总（续跑后仍准确）
        List<MktTouchDO> touches = mktTouchMapper.selectList(new LambdaQueryWrapperX<MktTouchDO>()
                .eq(MktTouchDO::getCampaignId, c.getId()).eq(MktTouchDO::getRunKey, runKey));
        MktCampaignRunDO update = new MktCampaignRunDO();
        update.setId(run.getId());
        update.setTargeted(touches.size());
        update.setSent((int) touches.stream().filter(t -> MktTouchDO.SENT.equals(t.getStatus())).count());
        update.setFailed((int) touches.stream().filter(t -> MktTouchDO.FAILED.equals(t.getStatus())).count());
        update.setSkipped((int) touches.stream().filter(t -> t.getStatus().startsWith("SKIPPED")).count());
        update.setCouponsIssued((int) touches.stream().filter(t -> t.getCouponId() != null).count());
        update.setStatus(MktCampaignRunDO.DONE);
        update.setFinishedAtUtc(nowUtc);
        mktCampaignRunMapper.updateById(update);
        MktCampaignDO last = new MktCampaignDO();
        last.setId(c.getId());
        last.setLastRunKey(runKey);
        mktCampaignMapper.updateById(last);
        return mktCampaignRunMapper.selectById(run.getId());
    }

    /** 触达一个会员：发券（幂等）→ 判退订 / 频控 / 联系方式 → 写触达记录 → 发送并回写结果 */
    private void touchMember(MktCampaignDO c, String runKey, String dedup, BrandMemberDO m,
                             MktCouponTemplateDO template, LocalDateTime nowUtc) {
        MktCouponDO coupon = null;
        String failReason = null;
        // 第 47 条：默认退订只拦消息不拦券；配置 marketing.unsubscribe.blockCoupon=true 时退订的会员也不发券
        boolean unsubscribed = c.getChannel() != null && mktTouchService.isUnsubscribed(m.getId(), c.getChannel());
        if (template != null && !MktTouchService.skipCouponForUnsubscribed(unsubscribed,
                mktTouchService.unsubscribeBlocksCoupon())) {
            try {
                coupon = mktCouponService.issue(template.getId(), m.getId(), MktCouponService.SOURCE_CAMPAIGN, c.getId(),
                        "campaign:" + c.getId() + ":" + dedup + ":" + m.getId(), nowUtc);
            } catch (ServiceException e) {
                failReason = "发券失败：" + e.getMessage();
            }
        }
        String status;
        MktTouchService.Contact contact = null;
        if (failReason != null) {
            status = MktTouchDO.FAILED;
        } else if (c.getChannel() == null) {
            status = MktTouchDO.COUPON_ONLY;
        } else if (unsubscribed) {
            status = MktTouchDO.SKIPPED_UNSUB;
        } else if (mktTouchService.frequencyCapped(m.getId(), nowUtc)) {
            status = MktTouchDO.SKIPPED_FREQ;
        } else if ((contact = mktTouchService.contact(m, c.getChannel())) == null) {
            status = MktTouchDO.SKIPPED_NO_CONTACT;
        } else {
            status = MktTouchDO.SENDING;
        }
        MktTouchDO touch = new MktTouchDO();
        touch.setCampaignId(c.getId());
        touch.setRunKey(runKey);
        touch.setMemberId(m.getId());
        touch.setChannel(c.getChannel());
        touch.setRecipientMasked(contact == null ? null : contact.masked());
        if (c.getChannel() != null) {
            touch.setContent(MktTouchService.render(c.getMessageTemplate(), m.getNickname(),
                    template == null ? null : template.getName(), template == null ? null : couponValue(template),
                    coupon == null ? null : coupon.getExpiresAtUtc().toLocalDate().minusDays(1).toString()));
        }
        touch.setStatus(status);
        touch.setFailReason(failReason);
        touch.setCouponId(coupon == null ? null : coupon.getId());
        touch.setTouchedAtUtc(nowUtc);
        touch.setDedupKey(dedup);
        try {
            mktTouchMapper.insert(touch);
        } catch (DuplicateKeyException e) {
            return; // 并发执行同一批次，另一个请求已处理
        }
        if (MktTouchDO.SENDING.equals(status)) {
            mktTouchService.send(touch, contact);
        }
    }

    private static String couponValue(MktCouponTemplateDO t) {
        if (MktCouponTemplateDO.CASH.equals(t.getCouponType())) {
            return String.valueOf(t.getFaceValue());
        }
        return t.getFaceValue() / 100.0 + "%";
    }

    /** 去重周期：发券为批次；生日为本次生日所在年份；沉睡为最近到店营业日（再次到店后再沉睡会重新触达） */
    static String dedupKey(MktCampaignDO c, String runKey, BrandMemberDO m, LocalDate today) {
        return switch (c.getCampaignType()) {
            case MktCampaignDO.TYPE_BIRTHDAY -> {
                MonthDay md = MonthDay.of(m.getBirthdayMonth(), m.getBirthdayDay());
                LocalDate occ = md.atYear(today.getYear());
                yield "bday:" + (occ.isBefore(today) ? today.getYear() + 1 : today.getYear());
            }
            case MktCampaignDO.TYPE_DORMANT -> "dormant:" + m.getLastVisitDate();
            default -> runKey;
        };
    }

    private static boolean inWindow(MktCampaignDO c, LocalDateTime nowUtc) {
        return (c.getStartAtUtc() == null || !c.getStartAtUtc().isAfter(nowUtc))
                && (c.getEndAtUtc() == null || c.getEndAtUtc().isAfter(nowUtc));
    }

    // ==================== 充值送 ====================

    /**
     * 充值（门店上下文）：命中进行中的充值送活动时，按本金所在最高档位送赠送金 / 券；储值充值、送券、记录同一事务，幂等。
     * 多个活动同时进行时取送得最多的档位（同额取先建的活动）。券已发完 / 达到限领时只充值送金不送券。
     */
    public RechargeResult recharge(Long memberId, long principal, String idempotencyKey, Long storeId,
                                   LocalDateTime nowUtc) {
        if (principal <= 0) {
            throw exception(RECHARGE_INVALID);
        }
        String key = "recharge:" + idempotencyKey;
        MktRechargeGrantDO existing = mktRechargeGrantMapper.selectByIdempotencyKey(key);
        if (existing != null) {
            return toResult(existing);
        }
        memberService.validateMember(memberId);
        MktCampaignDO hit = null;
        Tier best = null;
        for (MktCampaignDO c : mktCampaignMapper.selectListByStatus(MktCampaignDO.ACTIVE)) {
            if (!MktCampaignDO.TYPE_RECHARGE_BONUS.equals(c.getCampaignType()) || !inWindow(c, nowUtc)) {
                continue;
            }
            for (Tier t : Optional.ofNullable(params(c).getTiers()).orElse(List.of())) {
                if (t.getMinPrincipal() <= principal && (best == null || t.getBonus() > best.getBonus())) {
                    best = t;
                    hit = c;
                }
            }
        }
        long bonus = best == null ? 0 : best.getBonus();
        MktCouponTemplateDO template = best == null || best.getCouponTemplateId() == null ? null
                : mktCouponService.getTemplate(best.getCouponTemplateId());
        if (template != null && !couponAvailable(template, memberId)) {
            template = null;
        }
        Long campaignId = hit == null ? null : hit.getId();
        MktCouponTemplateDO finalTemplate = template;
        try {
            MktRechargeGrantDO grant = transactionTemplate.execute(s -> {
                SvLedgerDO ledger = storedValueService.recharge(memberId, principal, bonus, "mkt-" + key);
                MktCouponDO coupon = finalTemplate == null ? null : mktCouponService.issueInTransaction(finalTemplate,
                        memberId, MktCouponService.SOURCE_RECHARGE, campaignId, key, nowUtc);
                MktRechargeGrantDO g = new MktRechargeGrantDO();
                g.setCampaignId(campaignId);
                g.setMemberId(memberId);
                g.setOccurredStoreId(storeId);
                g.setPrincipal(principal);
                g.setBonus(bonus);
                g.setCouponId(coupon == null ? null : coupon.getId());
                g.setSvLedgerId(ledger.getId());
                g.setIdempotencyKey(key);
                g.setCreatedAtUtc(nowUtc);
                mktRechargeGrantMapper.insert(g);
                return g;
            });
            return toResult(grant);
        } catch (DuplicateKeyException e) {
            MktRechargeGrantDO winner = mktRechargeGrantMapper.selectByIdempotencyKey(key);
            if (winner != null) {
                return toResult(winner);
            }
            throw e;
        }
    }

    private boolean couponAvailable(MktCouponTemplateDO t, Long memberId) {
        return t.getStatus() == 0 && (t.getTotalQuota() == 0 || t.getIssuedCount() < t.getTotalQuota())
                && (t.getPerMemberLimit() == 0 || mktCouponMapper.countByTemplateAndMember(t.getId(), memberId) < t.getPerMemberLimit());
    }

    private RechargeResult toResult(MktRechargeGrantDO g) {
        RechargeResult r = new RechargeResult();
        r.setGrant(g);
        r.setCampaignId(g.getCampaignId());
        r.setLedger(storedValueService.getLedger(g.getSvLedgerId()));
        r.setCoupon(g.getCouponId() == null ? null : mktCouponMapper.selectById(g.getCouponId()));
        return r;
    }

    // ==================== 效果统计 ====================

    public Stats stats(Long campaignId) {
        MktCampaignDO c = validateCampaign(campaignId);
        Stats s = new Stats();
        s.setCampaignId(c.getId());
        s.setName(c.getName());
        s.setCampaignType(c.getCampaignType());
        List<MktTouchDO> touches = mktTouchMapper.selectListByCampaign(campaignId);
        s.setTouches(touches.size());
        for (MktTouchDO t : touches) {
            switch (t.getStatus()) {
                case MktTouchDO.SENT -> s.setSent(s.getSent() + 1);
                case MktTouchDO.FAILED -> s.setFailed(s.getFailed() + 1);
                case MktTouchDO.SKIPPED_FREQ -> s.setSkippedFreq(s.getSkippedFreq() + 1);
                case MktTouchDO.SKIPPED_UNSUB -> s.setSkippedUnsub(s.getSkippedUnsub() + 1);
                case MktTouchDO.SKIPPED_NO_CONTACT -> s.setSkippedNoContact(s.getSkippedNoContact() + 1);
                case MktTouchDO.COUPON_ONLY -> s.setCouponOnly(s.getCouponOnly() + 1);
                default -> {
                }
            }
            if (t.getConvertedBillId() != null) {
                s.setVisits(s.getVisits() + 1);
                s.setRevenue(s.getRevenue() + t.getConvertedAmount());
            }
        }
        List<MktCouponDO> coupons = mktCouponMapper.selectListByCampaign(campaignId);
        s.setCouponsIssued(coupons.size());
        for (MktCouponDO coupon : coupons) {
            if (MktCouponDO.USED.equals(coupon.getStatus())) {
                s.setCouponsUsed(s.getCouponsUsed() + 1);
                s.setCouponDiscount(s.getCouponDiscount() + coupon.getDiscountAmount());
            }
        }
        for (MktRechargeGrantDO g : mktRechargeGrantMapper.selectListByCampaign(campaignId)) {
            s.setRecharges(s.getRecharges() + 1);
            s.setRechargePrincipal(s.getRechargePrincipal() + g.getPrincipal());
            s.setRechargeBonus(s.getRechargeBonus() + g.getBonus());
        }
        s.setRuns(mktCampaignRunMapper.selectListByCampaign(campaignId));
        return s;
    }

}
