package cn.iocoder.yudao.module.platform.service.entitlement;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.platform.api.entitlement.QuotaKey;
import cn.iocoder.yudao.module.platform.dal.dataobject.PlanDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.QuotaOverageDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.UsageCounterDO;
import cn.iocoder.yudao.module.platform.dal.mysql.PlanMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.QuotaOverageMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.SubscriptionMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.UsageCounterMapper;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.framework.PlatformProperties;
import cn.iocoder.yudao.module.platform.framework.PlatformTenantGuard;
import cn.iocoder.yudao.module.platform.service.billing.BillingCalculator;
import cn.iocoder.yudao.module.platform.service.billing.SubscriptionStates;
import cn.iocoder.yudao.module.store.api.quota.BrandQuotaHook;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.*;

/**
 * 权益：功能开关 + 配额（接口层校验），同时实现门店模块的 {@link BrandQuotaHook}（开店向导、新增包房接入配额）。
 *
 * 有效功能 = 套餐 features ∪ 订阅 extra_features − 订阅 disabled_features。平台租户不受限。
 * 没有订阅的品牌按 moozu.platform.entitlement.unsubscribed-policy 处理（DENY / ALLOW）。
 */
@Service
public class EntitlementServiceImpl implements EntitlementApi, BrandQuotaHook {

    @Resource
    private SubscriptionMapper subscriptionMapper;
    @Resource
    private PlanMapper planMapper;
    @Resource
    private UsageCounterMapper usageCounterMapper;
    @Resource
    private QuotaOverageMapper overageMapper;
    @Resource
    private BrandUsageService usageService;
    @Resource
    private PlatformProperties platformProperties;
    @Resource
    private PlatformTenantGuard tenantGuard;
    @Resource
    private PlatformClock platformClock;

    /** 当前品牌的订阅（已注销的视为没有） */
    public SubscriptionDO currentSubscription() {
        SubscriptionDO sub = subscriptionMapper.selectByBrand(TenantContextHolder.getRequiredTenantId());
        return sub == null || SubscriptionStates.CANCELLED.equals(sub.getStatus()) ? null : sub;
    }

    private boolean allowUnsubscribed() {
        return "ALLOW".equalsIgnoreCase(platformProperties.getEntitlement().getUnsubscribedPolicy());
    }

    /** 某订阅的有效功能 */
    public Set<String> effectiveFeatures(SubscriptionDO sub) {
        PlanDO plan = planMapper.selectById(sub.getPlanId());
        Set<String> features = new LinkedHashSet<>(BillingCalculator.parseFeatures(plan == null ? null : plan.getFeatures()));
        features.addAll(BillingCalculator.parseFeatures(sub.getExtraFeatures()));
        features.removeAll(BillingCalculator.parseFeatures(sub.getDisabledFeatures()));
        return features;
    }

    @Override
    public boolean hasFeature(String feature) {
        if (tenantGuard.isPlatformTenant()) {
            return true;
        }
        SubscriptionDO sub = currentSubscription();
        if (sub == null) {
            return allowUnsubscribed();
        }
        return effectiveFeatures(sub).contains(feature);
    }

    @Override
    public void checkFeature(String feature) {
        if (!hasFeature(feature)) {
            throw exception(FEATURE_NOT_ENABLED, feature);
        }
    }

    @Override
    public Set<String> getFeatures() {
        if (tenantGuard.isPlatformTenant()) {
            return new LinkedHashSet<>(FeatureKeys.ALL);
        }
        SubscriptionDO sub = currentSubscription();
        if (sub == null) {
            return allowUnsubscribed() ? new LinkedHashSet<>(FeatureKeys.ALL) : new LinkedHashSet<>();
        }
        return effectiveFeatures(sub);
    }

    @Override
    public Long getQuota(QuotaKey key) {
        if (tenantGuard.isPlatformTenant()) {
            return null;
        }
        SubscriptionDO sub = currentSubscription();
        if (sub == null) {
            return allowUnsubscribed() ? null : 0L;
        }
        return quotaOf(sub, key);
    }

    public static Long quotaOf(SubscriptionDO sub, QuotaKey key) {
        Integer q = switch (key) {
            case STORES -> sub.getStoreQuota();
            case ROOMS -> sub.getRoomQuota();
            case ACCOUNTS -> sub.getAccountQuota();
            case SMS -> sub.getSmsQuota();
            case AI_CALLS -> sub.getAiQuota();
        };
        return q == null ? null : q.longValue();
    }

    @Override
    public void checkManagementQuota(QuotaKey key, long newTotal) {
        if (tenantGuard.isPlatformTenant()) {
            return;
        }
        if (currentSubscription() == null && !allowUnsubscribed()) {
            throw exception(SUBSCRIPTION_REQUIRED);
        }
        Long quota = getQuota(key);
        if (quota != null && newTotal > quota) {
            throw exception(QUOTA_EXCEEDED, key.name(), quota);
        }
    }

    @Override
    public long consume(QuotaKey key, long amount) {
        SubscriptionDO sub = tenantGuard.isPlatformTenant() ? null : currentSubscription();
        if (sub == null || amount <= 0) {
            return 0;
        }
        String k = key.name();
        if (usageCounterMapper.increment(k, sub.getPeriodStartUtc(), amount) == 0) {
            UsageCounterDO row = new UsageCounterDO();
            row.setQuotaKey(k);
            row.setPeriodStartUtc(sub.getPeriodStartUtc());
            row.setUsed(amount);
            try {
                usageCounterMapper.insert(row);
            } catch (DuplicateKeyException e) {
                usageCounterMapper.increment(k, sub.getPeriodStartUtc(), amount);
            }
        }
        long used = usageCounterMapper.selectByKey(k, sub.getPeriodStartUtc()).getUsed();
        Long quota = quotaOf(sub, key);
        // 第一次越过配额时记一条超额（不阻断）
        if (quota != null && used > quota && used - amount <= quota) {
            recordOverage(k, null, quota, used, "本计费周期用量超出配额");
        }
        return used;
    }

    // ========== 门店模块配额钩子 ==========

    @Override
    public void beforeCreateStore(long currentStoreCount) {
        checkManagementQuota(QuotaKey.STORES, currentStoreCount + 1);
    }

    @Override
    public void afterRoomsAdded(Long storeId, int added) {
        if (tenantGuard.isPlatformTenant()) {
            return;
        }
        SubscriptionDO sub = currentSubscription();
        if (sub == null) {
            return;
        }
        // 锁住订阅行：同一品牌的包房变更串行写当天快照（避免并发插入撞唯一键使事务失效）
        subscriptionMapper.selectOneForUpdate(SubscriptionDO::getId, sub.getId());
        long rooms = usageService.countRooms();
        usageService.upsertDaily(sub, (int) usageService.countStores(), (int) rooms);
        Long quota = quotaOf(sub, QuotaKey.ROOMS);
        if (quota != null && rooms > quota) {
            recordOverage(QuotaKey.ROOMS.name(), storeId, quota, rooms,
                    "新增包房 " + added + " 间后超出配额，营业不受影响，按超额包房·天计费");
        }
    }

    private void recordOverage(String key, Long storeId, long quota, long actual, String note) {
        QuotaOverageDO row = new QuotaOverageDO();
        row.setQuotaKey(key);
        row.setOccurredStoreId(storeId);
        row.setQuota(quota);
        row.setActual(actual);
        row.setOccurredAtUtc(platformClock.nowUtc());
        row.setNote(note);
        overageMapper.insert(row);
    }

}
