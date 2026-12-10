package cn.iocoder.yudao.module.audit.service.ai;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiDailyReportDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiReportUsageDO;
import cn.iocoder.yudao.module.audit.dal.mysql.AiReportUsageMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.REPORT_RANGE_INVALID;

/**
 * AI 日报大模型用量查询（品牌级）：按门店 × 营业日汇总生成次数、采用 / 回退次数、实际调用次数与 token 用量。
 * 调用方传入当前用户可访问的门店（StoreAccessChecker）；一次跨门店查询（StoreUtils.executeIgnore，仍受租户隔离与行级安全），
 * SQL 按可访问门店 IN 过滤，结果再按可访问门店过滤一次。
 */
@Service
public class AiReportUsageService {

    public static final int MAX_DAYS = 92;

    @Resource
    private AiReportUsageMapper aiReportUsageMapper;
    @Resource
    private StoreMapper auditStoreMapper;

    @Data
    public static class UsageRow {
        private Long storeId;
        private String storeName;
        /** 为空表示区间合计 */
        private LocalDate businessDate;
        /** 启用大模型的生成次数 */
        private int attempts;
        /** 采用大模型正文的次数 */
        private int llmCount;
        /** 回退规则模板的次数 */
        private int fallbackCount;
        /** 拿到 API 响应（计费）的次数 */
        private int apiCalls;
        private long inputTokens;
        private long outputTokens;
        private long cacheReadTokens;
        private long cacheCreationTokens;
        /** 最近一次回退原因 */
        private String lastFallbackReason;

        void add(AiReportUsageDO u) {
            attempts++;
            if (AiDailyReportDO.MODE_LLM.equals(u.getGenerationMode())) {
                llmCount++;
            } else {
                fallbackCount++;
                if (u.getFallbackReason() != null) {
                    lastFallbackReason = u.getFallbackReason();
                }
            }
            if (u.getApiCalled() != null && u.getApiCalled() == 1) {
                apiCalls++;
            }
            inputTokens += nz(u.getInputTokens());
            outputTokens += nz(u.getOutputTokens());
            cacheReadTokens += nz(u.getCacheReadTokens());
            cacheCreationTokens += nz(u.getCacheCreationTokens());
        }

        private static long nz(Long v) {
            return v == null ? 0 : v;
        }
    }

    /**
     * @param days   按门店 × 营业日
     * @param stores 按门店区间合计
     * @param total  全部合计
     */
    public record UsageSummary(LocalDate from, LocalDate to, List<UsageRow> days, List<UsageRow> stores, UsageRow total) {
    }

    public UsageSummary summary(Set<Long> accessibleStoreIds, Collection<Long> requestedStoreIds, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw exception(REPORT_RANGE_INVALID, MAX_DAYS);
        }
        Set<Long> storeIds = new TreeSet<>(accessibleStoreIds);
        if (requestedStoreIds != null && !requestedStoreIds.isEmpty()) {
            storeIds.retainAll(new HashSet<>(requestedStoreIds));
        }
        UsageRow total = new UsageRow();
        if (storeIds.isEmpty()) {
            return new UsageSummary(from, to, List.of(), List.of(), total);
        }
        List<AiReportUsageDO> rows = StoreUtils.executeIgnore(
                () -> aiReportUsageMapper.selectListByStoresAndRange(storeIds, from, to));
        // 双保险：结果再按可访问门店过滤一次；按生成时间排序，保证"最近一次回退原因"正确
        rows = rows.stream().filter(r -> storeIds.contains(r.getStoreId()))
                .sorted(Comparator.comparing(AiReportUsageDO::getCreatedAtUtc, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
        Map<Long, String> names = new HashMap<>();
        for (StoreDO s : auditStoreMapper.selectByIds(storeIds)) {
            names.put(s.getId(), s.getName());
        }
        Map<String, UsageRow> byDay = new TreeMap<>();
        Map<Long, UsageRow> byStore = new TreeMap<>();
        for (AiReportUsageDO u : rows) {
            byDay.computeIfAbsent(u.getBusinessDate() + "#" + u.getStoreId(),
                    k -> row(u.getStoreId(), names, u.getBusinessDate())).add(u);
            byStore.computeIfAbsent(u.getStoreId(), id -> row(id, names, null)).add(u);
            total.add(u);
        }
        return new UsageSummary(from, to, new ArrayList<>(byDay.values()), new ArrayList<>(byStore.values()), total);
    }

    private static UsageRow row(Long storeId, Map<Long, String> names, LocalDate date) {
        UsageRow r = new UsageRow();
        r.setStoreId(storeId);
        r.setStoreName(names.get(storeId));
        r.setBusinessDate(date);
        return r;
    }

}
