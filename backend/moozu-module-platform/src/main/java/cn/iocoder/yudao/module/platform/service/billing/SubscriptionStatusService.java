package cn.iocoder.yudao.module.platform.service.billing;

import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import cn.iocoder.yudao.module.platform.service.entitlement.BrandUsageService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneOffset;

/**
 * 订阅实时状态（定时任务、只读守卫、查询接口共用 {@link SubscriptionStates} 同一套状态机）。
 */
@Service
public class SubscriptionStatusService {

    @Resource
    private BrandUsageService usageService;

    private static Instant utc(java.time.LocalDateTime t) {
        return t.toInstant(ZoneOffset.UTC);
    }

    /** 品牌整体转只读的时刻（最后一家门店营业日结束） */
    public Instant brandReadonlyAt(SubscriptionDO sub) {
        return SubscriptionStates.brandReadonlyAt(utc(sub.getGraceEndUtc()),
                TenantUtils.execute(sub.getBrandTenantId(), () -> usageService.storeClocks()));
    }

    /** 品牌此刻的整体状态 */
    public String evaluate(SubscriptionDO sub, Instant now) {
        if (SubscriptionStates.CANCELLED.equals(sub.getStatus())) {
            return SubscriptionStates.CANCELLED;
        }
        Instant paidUntil = utc(sub.getPaidUntilUtc());
        boolean trial = Boolean.TRUE.equals(sub.getInTrial());
        if (now.isBefore(paidUntil)) {
            return trial ? SubscriptionStates.TRIAL : SubscriptionStates.ACTIVE;
        }
        return SubscriptionStates.evaluate(false, trial, paidUntil, brandReadonlyAt(sub), now);
    }

    /** 品牌级（不带门店）的写操作此刻是否只读 */
    public boolean isBrandReadonly(SubscriptionDO sub, Instant now) {
        return SubscriptionStates.READONLY.equals(evaluate(sub, now));
    }

    /** 某门店的写操作此刻是否只读（该门店营业日结束后才生效）；需在品牌上下文中调用 */
    public boolean isStoreReadonly(SubscriptionDO sub, Long storeId, Instant now) {
        if (SubscriptionStates.CANCELLED.equals(sub.getStatus())) {
            return true;
        }
        Instant paidUntil = utc(sub.getPaidUntilUtc());
        Instant graceEnd = utc(sub.getGraceEndUtc());
        if (now.isBefore(paidUntil) || now.isBefore(graceEnd)) {
            return false;
        }
        SubscriptionStates.StoreClock store = usageService.storeClock(storeId);
        if (store == null) {
            return isBrandReadonly(sub, now);
        }
        return SubscriptionStates.isStoreReadonly(paidUntil, graceEnd, store, now);
    }

}
