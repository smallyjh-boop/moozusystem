package cn.iocoder.yudao.module.audit.service.report;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.dal.mysql.StoreDailyReportMapper;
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
 * 多门店汇总（品牌级）：只读营业日报汇总表；调用方传入"当前用户可访问的门店"（StoreAccessChecker），
 * 一次跨门店查询（StoreUtils.executeIgnore，仍受租户隔离与行级安全）后按门店编号过滤。金额按币种分别合计，不跨币种相加。
 */
@Service
public class BrandReportService {

    public static final int MAX_DAYS = 92;

    @Resource
    private StoreDailyReportMapper storeDailyReportMapper;
    @Resource
    private StoreMapper auditStoreMapper;

    @Data
    public static class StoreSummary {
        private Long storeId;
        private String storeName;
        private String currency;
        private int days;
        private long revenue;
        private int paidBillCount;
        private int guestCount;
        private int sessionCount;
        private long discountAmount;
        private long memberRevenue;
        private int clockCount;
        private long clockRevenue;
        private long commissionAmount;
        /** 区间内平均包房利用率（万分比） */
        private int roomUtilizationBps;
        private int anomalyCount;
        private int anomalyHighCount;
        private int authDeniedCount;
    }

    @Data
    public static class CurrencyTotal {
        private String currency;
        private int storeCount;
        private long revenue;
        private int paidBillCount;
        private int guestCount;
        private long memberRevenue;
        private long clockRevenue;
        private int anomalyCount;
        private int anomalyHighCount;
    }

    public record BrandSummary(LocalDate from, LocalDate to, List<StoreSummary> stores, List<CurrencyTotal> totals,
                               List<StoreDailyReportDO> daily) {
    }

    /**
     * @param accessibleStoreIds 当前用户可访问的门店（调用方用 StoreAccessChecker 取）
     * @param requestedStoreIds  可选：只看其中几家（与可访问门店取交集）
     */
    public BrandSummary summary(Set<Long> accessibleStoreIds, Collection<Long> requestedStoreIds, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
            throw exception(REPORT_RANGE_INVALID, MAX_DAYS);
        }
        Set<Long> storeIds = new TreeSet<>(accessibleStoreIds);
        if (requestedStoreIds != null && !requestedStoreIds.isEmpty()) {
            storeIds.retainAll(new HashSet<>(requestedStoreIds));
        }
        if (storeIds.isEmpty()) {
            return new BrandSummary(from, to, List.of(), List.of(), List.of());
        }
        List<StoreDailyReportDO> rows = StoreUtils.executeIgnore(
                () -> storeDailyReportMapper.selectListByStoresAndRange(storeIds, from, to));
        // 双保险：结果再按可访问门店过滤一次
        rows = rows.stream().filter(r -> storeIds.contains(r.getStoreId())).toList();
        Map<Long, String> names = new HashMap<>();
        for (StoreDO s : auditStoreMapper.selectByIds(storeIds)) {
            names.put(s.getId(), s.getName());
        }
        Map<Long, StoreSummary> byStore = new TreeMap<>();
        Map<Long, Long> utilSum = new HashMap<>();
        for (StoreDailyReportDO r : rows) {
            StoreSummary s = byStore.computeIfAbsent(r.getStoreId(), id -> {
                StoreSummary n = new StoreSummary();
                n.setStoreId(id);
                n.setStoreName(names.get(id));
                n.setCurrency(r.getCurrency());
                return n;
            });
            s.setDays(s.getDays() + 1);
            s.setRevenue(s.getRevenue() + r.getRevenue());
            s.setPaidBillCount(s.getPaidBillCount() + r.getPaidBillCount());
            s.setGuestCount(s.getGuestCount() + r.getGuestCount());
            s.setSessionCount(s.getSessionCount() + r.getSessionCount());
            s.setDiscountAmount(s.getDiscountAmount() + r.getDiscountAmount());
            s.setMemberRevenue(s.getMemberRevenue() + r.getMemberRevenue());
            s.setClockCount(s.getClockCount() + r.getClockCount());
            s.setClockRevenue(s.getClockRevenue() + r.getClockRevenue());
            s.setCommissionAmount(s.getCommissionAmount() + r.getCommissionAmount());
            s.setAnomalyCount(s.getAnomalyCount() + r.getAnomalyCount());
            s.setAnomalyHighCount(s.getAnomalyHighCount() + r.getAnomalyHighCount());
            s.setAuthDeniedCount(s.getAuthDeniedCount() + r.getAuthDeniedCount());
            utilSum.merge(r.getStoreId(), (long) r.getRoomUtilizationBps(), Long::sum);
        }
        byStore.forEach((id, s) -> s.setRoomUtilizationBps((int) (utilSum.get(id) / s.getDays())));
        Map<String, CurrencyTotal> totals = new TreeMap<>();
        for (StoreSummary s : byStore.values()) {
            CurrencyTotal t = totals.computeIfAbsent(s.getCurrency(), c -> {
                CurrencyTotal n = new CurrencyTotal();
                n.setCurrency(c);
                return n;
            });
            t.setStoreCount(t.getStoreCount() + 1);
            t.setRevenue(t.getRevenue() + s.getRevenue());
            t.setPaidBillCount(t.getPaidBillCount() + s.getPaidBillCount());
            t.setGuestCount(t.getGuestCount() + s.getGuestCount());
            t.setMemberRevenue(t.getMemberRevenue() + s.getMemberRevenue());
            t.setClockRevenue(t.getClockRevenue() + s.getClockRevenue());
            t.setAnomalyCount(t.getAnomalyCount() + s.getAnomalyCount());
            t.setAnomalyHighCount(t.getAnomalyHighCount() + s.getAnomalyHighCount());
        }
        return new BrandSummary(from, to, new ArrayList<>(byStore.values()), new ArrayList<>(totals.values()), rows);
    }

}
