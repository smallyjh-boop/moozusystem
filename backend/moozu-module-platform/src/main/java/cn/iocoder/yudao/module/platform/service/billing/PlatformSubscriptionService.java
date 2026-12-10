package cn.iocoder.yudao.module.platform.service.billing;

import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.platform.controller.admin.vo.*;
import cn.iocoder.yudao.module.platform.dal.dataobject.PendingChargeDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.PlanDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.PlatformBillDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import cn.iocoder.yudao.module.platform.dal.mysql.PendingChargeMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.PlanMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.PlatformBillMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.SubscriptionMapper;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.service.entitlement.BrandUsageService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.*;
import static cn.iocoder.yudao.module.platform.service.billing.BillingCalculator.*;

/**
 * 套餐权益与品牌订阅：开通（试用 / 直接付费）、中途增减门店数与包房数（按天折算）、按租户开关功能、状态判断。
 */
@Service
public class PlatformSubscriptionService {

    @Resource
    private PlanMapper planMapper;
    @Resource
    private SubscriptionMapper subscriptionMapper;
    @Resource
    private PlatformBillMapper platformBillMapper;
    @Resource
    private PendingChargeMapper pendingChargeMapper;
    @Resource
    private BrandUsageService usageService;
    @Resource
    private PlatformBillingService billingService;
    @Resource
    private BrandDirectory brandDirectory;
    @Resource
    private SubscriptionStatusService statusService;
    @Resource
    private cn.iocoder.yudao.module.platform.service.entitlement.EntitlementServiceImpl entitlementService;
    @Resource
    private PlatformClock platformClock;

    // ========== 套餐 ==========

    public Long savePlan(PlanSaveReqVO reqVO) {
        for (String f : reqVO.getFeatures()) {
            if (!FeatureKeys.ALL.contains(f)) {
                throw exception(FEATURE_KEY_INVALID, f);
            }
        }
        PlanDO byCode = planMapper.selectByCode(reqVO.getCode());
        if (byCode != null && !byCode.getId().equals(reqVO.getId())) {
            throw exception(PLAN_CODE_DUPLICATE);
        }
        PlanDO plan = BeanUtils.toBean(reqVO, PlanDO.class);
        plan.setFeatures(String.join(",", new LinkedHashSet<>(reqVO.getFeatures())));
        if (reqVO.getId() == null) {
            planMapper.insert(plan);
        } else {
            if (planMapper.selectById(reqVO.getId()) == null) {
                throw exception(PLAN_NOT_EXISTS);
            }
            planMapper.updateById(plan);
        }
        return plan.getId();
    }

    public List<PlanDO> getPlanList() {
        return planMapper.selectList();
    }

    public PlanDO validatePlan(Long id) {
        PlanDO plan = id == null ? null : planMapper.selectById(id);
        if (plan == null) {
            throw exception(PLAN_NOT_EXISTS);
        }
        return plan;
    }

    // ========== 订阅 ==========

    /**
     * 开通品牌订阅：套餐有试用期且选择试用 → TRIAL（已付到 = 现在 + 试用天数，不出账）；
     * 否则出首期账单（已付到 = 现在，未付即进入宽限期），可直接登记为已付。
     */
    @Transactional(rollbackFor = Exception.class)
    public SubscriptionDO open(SubscriptionOpenReqVO reqVO) {
        if (brandDirectory.get(reqVO.getBrandTenantId()) == null) {
            throw exception(BRAND_NOT_EXISTS);
        }
        if (subscriptionMapper.selectByBrand(reqVO.getBrandTenantId()) != null) {
            throw exception(SUBSCRIPTION_EXISTS);
        }
        if (!isValidCycle(reqVO.getBillingCycle())) {
            throw exception(BILLING_CYCLE_INVALID, reqVO.getBillingCycle());
        }
        PlanDO plan = validatePlan(reqVO.getPlanId());
        LocalDateTime now = platformClock.nowUtc();
        boolean trial = Boolean.TRUE.equals(reqVO.getTrial()) && plan.getTrialDays() > 0;

        SubscriptionDO sub = new SubscriptionDO();
        sub.setBrandTenantId(reqVO.getBrandTenantId());
        sub.setPlanId(plan.getId());
        sub.setBillingCycle(reqVO.getBillingCycle());
        sub.setCurrency(plan.getCurrency());
        sub.setInTrial(trial);
        sub.setPeriodStartUtc(now);
        sub.setPaidUntilUtc(trial ? now.plusDays(plan.getTrialDays()) : now);
        sub.setGraceDays(plan.getGraceDays());
        sub.setGraceEndUtc(sub.getPaidUntilUtc().plusDays(plan.getGraceDays()));
        sub.setStoreQuota(firstNonNull(reqVO.getStoreQuota(), plan.getQuotaStores()));
        sub.setRoomQuota(firstNonNull(reqVO.getRoomQuota(), plan.getQuotaRooms()));
        sub.setAccountQuota(firstNonNull(reqVO.getAccountQuota(), plan.getQuotaAccounts()));
        sub.setSmsQuota(firstNonNull(reqVO.getSmsQuota(), plan.getQuotaSms()));
        sub.setAiQuota(firstNonNull(reqVO.getAiQuota(), plan.getQuotaAiCalls()));
        sub.setExtraFeatures("");
        sub.setDisabledFeatures("");
        sub.setStatus(trial ? SubscriptionStates.TRIAL : SubscriptionStates.GRACE);
        subscriptionMapper.insert(sub);
        syncAccountQuota(sub);
        usageService.snapshot(sub);

        if (!trial) {
            PlatformBillDO bill = billingService.generatePeriodBill(sub, sub.getPaidUntilUtc(), now);
            if (Boolean.TRUE.equals(reqVO.getMarkFirstBillPaid())) {
                billingService.payBill(bill.getId(), reqVO.getPayRef());
            }
        }
        return subscriptionMapper.selectById(sub.getId());
    }

    /**
     * 中途增减门店数 / 包房数：差额 × 月单价 × 计费月数 × 剩余天数 / 本期天数，记入待入账费用（减少为负）；
     * 下一期账单已出但未付时，再补一笔整期差额。试用期内不折算。门店配额不能小于已有门店数。
     */
    @Transactional(rollbackFor = Exception.class)
    public SubscriptionDO changeQuantities(SubscriptionQuantityReqVO reqVO) {
        SubscriptionDO sub = subscriptionMapper.selectOneForUpdate(SubscriptionDO::getId, reqVO.getSubscriptionId());
        if (sub == null) {
            throw exception(SUBSCRIPTION_NOT_EXISTS);
        }
        if (reqVO.getStoreQuota() != null) {
            long stores = TenantUtils.execute(sub.getBrandTenantId(), () -> usageService.countStores());
            if (reqVO.getStoreQuota() < stores) {
                throw exception(QUOTA_BELOW_USAGE, stores);
            }
        }
        PlanDO plan = validatePlan(sub.getPlanId());
        LocalDateTime now = platformClock.nowUtc();
        int months = monthsCharged(plan, sub.getBillingCycle());
        boolean inPaidPeriod = !Boolean.TRUE.equals(sub.getInTrial()) && now.isBefore(sub.getPaidUntilUtc());
        long periodDays = periodDays(sub.getPeriodStartUtc(), sub.getPaidUntilUtc());
        long remaining = remainingDays(now, sub.getPeriodStartUtc(), sub.getPaidUntilUtc());
        PlatformBillDO nextBill = platformBillMapper.selectPeriodBill(sub.getId(), sub.getPaidUntilUtc());
        boolean nextBillUnpaid = nextBill != null && "UNPAID".equals(nextBill.getStatus());

        record Change(String label, Integer oldQ, Integer newQ, long unitPrice) {
        }
        List<Change> changes = List.of(
                new Change("门店", sub.getStoreQuota(), reqVO.getStoreQuota(), plan.getMonthlyStorePrice()),
                new Change("包房", sub.getRoomQuota(), reqVO.getRoomQuota(), plan.getMonthlyRoomPrice()));
        for (Change c : changes) {
            if (c.newQ() == null || c.oldQ() == null || c.newQ().equals(c.oldQ())) {
                continue;
            }
            long delta = c.newQ() - c.oldQ();
            if (inPaidPeriod && remaining > 0) {
                addPending(sub, c.label() + (delta > 0 ? "增加 " : "减少 ") + Math.abs(delta) + " × 剩余 " + remaining
                                + "/" + periodDays + " 天折算", delta * remaining, c.unitPrice(),
                        prorate(delta, c.unitPrice(), months, remaining, periodDays), now);
            }
            if (nextBillUnpaid) {
                addPending(sub, c.label() + (delta > 0 ? "增加 " : "减少 ") + Math.abs(delta) + "：已出账的下一期补差",
                        delta, c.unitPrice(), delta * c.unitPrice() * months, now);
            }
        }
        SubscriptionDO update = new SubscriptionDO();
        update.setId(sub.getId());
        update.setStoreQuota(reqVO.getStoreQuota());
        update.setRoomQuota(reqVO.getRoomQuota());
        update.setAccountQuota(reqVO.getAccountQuota());
        update.setSmsQuota(reqVO.getSmsQuota());
        update.setAiQuota(reqVO.getAiQuota());
        subscriptionMapper.updateById(update);
        SubscriptionDO updated = subscriptionMapper.selectById(sub.getId());
        syncAccountQuota(updated);
        usageService.snapshot(updated);
        return updated;
    }

    private void addPending(SubscriptionDO sub, String description, long quantity, long unitPrice, long amount,
                            LocalDateTime now) {
        if (amount == 0) {
            return;
        }
        PendingChargeDO charge = new PendingChargeDO();
        charge.setBrandTenantId(sub.getBrandTenantId());
        charge.setSubscriptionId(sub.getId());
        charge.setItemType(ITEM_PRORATION);
        charge.setDescription(description);
        charge.setQuantity(quantity);
        charge.setUnitPrice(unitPrice);
        charge.setAmount(amount);
        charge.setOccurredAtUtc(now);
        pendingChargeMapper.insert(charge);
    }

    public SubscriptionDO setFeatures(SubscriptionFeatureReqVO reqVO) {
        SubscriptionDO sub = validateSubscription(reqVO.getSubscriptionId());
        for (String f : concat(reqVO.getExtraFeatures(), reqVO.getDisabledFeatures())) {
            if (!FeatureKeys.ALL.contains(f)) {
                throw exception(FEATURE_KEY_INVALID, f);
            }
        }
        SubscriptionDO update = new SubscriptionDO();
        update.setId(sub.getId());
        update.setExtraFeatures(String.join(",", new LinkedHashSet<>(reqVO.getExtraFeatures())));
        update.setDisabledFeatures(String.join(",", new LinkedHashSet<>(reqVO.getDisabledFeatures())));
        subscriptionMapper.updateById(update);
        return subscriptionMapper.selectById(sub.getId());
    }

    public SubscriptionDO validateSubscription(Long id) {
        SubscriptionDO sub = id == null ? null : subscriptionMapper.selectById(id);
        if (sub == null) {
            throw exception(SUBSCRIPTION_NOT_EXISTS);
        }
        return sub;
    }

    public SubscriptionDO getByBrand(Long brandTenantId) {
        return subscriptionMapper.selectByBrand(brandTenantId);
    }

    public List<SubscriptionDO> getList() {
        return subscriptionMapper.selectList();
    }

    /** 订阅详情：实时状态、有效功能、当前门店数与包房数 */
    public SubscriptionRespVO toResp(SubscriptionDO sub) {
        SubscriptionRespVO vo = BeanUtils.toBean(sub, SubscriptionRespVO.class);
        vo.setStoredStatus(sub.getStatus());
        vo.setStatus(statusService.evaluate(sub, platformClock.now()));
        BrandDirectory.Brand brand = brandDirectory.get(sub.getBrandTenantId());
        vo.setBrandName(brand == null ? null : brand.name());
        PlanDO plan = planMapper.selectById(sub.getPlanId());
        vo.setPlanCode(plan == null ? null : plan.getCode());
        vo.setFeatures(entitlementService.effectiveFeatures(sub));
        vo.setReadonlyEffectiveAtUtc(LocalDateTime.ofInstant(statusService.brandReadonlyAt(sub), java.time.ZoneOffset.UTC));
        long[] counts = TenantUtils.execute(sub.getBrandTenantId(),
                () -> new long[]{usageService.countStores(), usageService.countRooms()});
        vo.setStoreCount(counts[0]);
        vo.setRoomCount(counts[1]);
        return vo;
    }

    /** 品牌此刻的实时状态（与定时任务同一套状态机） */
    public String evaluateStatus(SubscriptionDO sub, Instant now) {
        return statusService.evaluate(sub, now);
    }

    /** 账号配额同步到芋道租户的账号上限（芋道新增用户时校验），空 = 不限（写一个足够大的值） */
    private void syncAccountQuota(SubscriptionDO sub) {
        brandDirectory.syncAccountCount(sub.getBrandTenantId(),
                sub.getAccountQuota() == null ? 1_000_000 : sub.getAccountQuota());
    }

    private static Integer firstNonNull(Integer a, Integer b) {
        return a != null ? a : b;
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

}
