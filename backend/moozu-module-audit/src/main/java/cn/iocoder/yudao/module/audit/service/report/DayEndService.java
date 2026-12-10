package cn.iocoder.yudao.module.audit.service.report;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiDailyReportDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.audit.framework.AuditProperties;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.audit.service.ai.AiDailyReportService;
import cn.iocoder.yudao.module.audit.service.anomaly.AnomalyDetectionService;
import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

/**
 * 日终：账实核对 → 营业日报汇总 → AI 日报（品牌开通 ai-report 时）→ 推送。
 * 定时任务每隔 moozu.audit.day-end-interval-ms 扫描全部租户的全部门店，对"已结束 + 延迟分钟（report.daily.delayMinutes）
 * 且还没有日报"的营业日生成（最多向前补 moozu.audit.day-end-catch-up-days 天）；手工接口可随时重跑（幂等）。
 * 多实例：定时扫描用全局锁 {@code audit:day-end}（保留到本周期的 90%，同周期只一个实例扫描）；
 * 单店单营业日再加门店锁，定时与手工重跑串行，不并发生成同一份日报。
 */
@Slf4j
@Service
public class DayEndService {

    @Resource
    private AnomalyDetectionService anomalyDetectionService;
    @Resource
    private StoreDailyReportService storeDailyReportService;
    @Resource
    private AiDailyReportService aiDailyReportService;
    @Resource
    private EntitlementApi auditEntitlementApi;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private AuditProperties auditProperties;
    @Resource
    private AuditClock auditClock;
    @Resource
    private StoreMapper auditStoreMapper;
    @Resource
    private TenantFrameworkService tenantFrameworkService;
    @Resource
    private MoozuJobLock moozuJobLock;

    static final String LOCK_SCAN = "audit:day-end";
    private static final Duration LOCK_AT_MOST = Duration.ofMinutes(30);

    public record DayEndResult(LocalDate businessDate, AnomalyDetectionService.RunResult anomalies,
                               StoreDailyReportDO report, AiDailyReportDO aiReport) {
    }

    /** 本店某营业日的日终（门店上下文） */
    public DayEndResult run(LocalDate businessDate) {
        String lock = "audit:day-end:" + TenantContextHolder.getRequiredTenantId() + ":" + StoreContextHolder.getRequiredStoreId()
                + ":" + businessDate;
        return moozuJobLock.callExclusive(lock, Duration.ofSeconds(60), LOCK_AT_MOST, () -> doRun(businessDate));
    }

    private DayEndResult doRun(LocalDate businessDate) {
        AnomalyDetectionService.RunResult anomalies = anomalyDetectionService.run(businessDate);
        StoreDailyReportDO report = storeDailyReportService.generate(businessDate);
        AiDailyReportDO ai = auditEntitlementApi.hasFeature(FeatureKeys.AI_REPORT)
                ? aiDailyReportService.generate(businessDate) : null;
        return new DayEndResult(businessDate, anomalies, report, ai);
    }

    /** 定时扫描（多实例安全：全局锁，拿不到即本实例本周期跳过） */
    @Scheduled(fixedDelayString = "${moozu.audit.day-end-interval-ms:600000}",
            initialDelayString = "${moozu.audit.day-end-interval-ms:600000}")
    public void scheduledDayEnd() {
        if (auditProperties.getDayEndIntervalMs() <= 0) {
            return;
        }
        long period = auditProperties.getDayEndIntervalMs();
        try {
            boolean ran = moozuJobLock.tryRun(LOCK_SCAN, LOCK_AT_MOST, Duration.ofMillis(period * 9 / 10), this::runAllTenants);
            if (!ran) {
                log.debug("[report] 日终扫描由其他实例执行，本实例跳过");
            }
        } catch (RuntimeException e) {
            log.warn("[report] 日终扫描失败：{}", e.getMessage());
        }
    }

    /** 扫描全部租户的全部门店，补生成到期的营业日；返回生成份数 */
    public int runAllTenants() {
        int generated = 0;
        for (Long tenantId : tenantFrameworkService.getTenantIdList()) {
            List<StoreDO> stores = TenantUtils.execute(tenantId, () -> auditStoreMapper.selectList());
            for (StoreDO store : stores) {
                try {
                    generated += TenantUtils.execute(tenantId, () -> StoreUtils.execute(store.getId(), () -> runStore(store)));
                } catch (RuntimeException e) {
                    log.warn("[report] 门店 {} 日终失败：{}", store.getId(), e.getMessage());
                }
            }
        }
        return generated;
    }

    private int runStore(StoreDO store) {
        int delay = moozuConfigService.getInt(AuditConfigKeys.REPORT_DELAY_MINUTES);
        List<LocalDate> dates = storeDailyReportService.pendingDates(store, auditProperties.getDayEndCatchUpDays(), delay);
        for (LocalDate d : dates) {
            run(d);
            log.info("[report] 门店 {} 营业日 {} 日终完成", store.getId(), d);
        }
        return dates.size();
    }

    LocalDate today() {
        return auditClock.businessDate();
    }

}
