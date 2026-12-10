package cn.iocoder.yudao.module.platform.service.billing;

import cn.iocoder.yudao.module.platform.dal.dataobject.PlanDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.UsageDailyDO;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 订阅计价（纯函数）。金额一律最小货币单位 long；除法只在最后做一次，四舍五入（HALF_UP，负数按绝对值）。
 * <ul>
 *     <li>周期费 = (月基础费 + 门店数 × 门店月价 + 包房数 × 包房月价) × 计费月数（月付 1，年付按套餐 yearly_months_charged）</li>
 *     <li>中途增减按天折算 = 变化量 × 月单价 × 计费月数 × 剩余天数 / 本期天数（减少为负，计入下一张账单）</li>
 *     <li>包房超额 = Σ每天 max(0, 包房数 − 当日配额) × 超额月单价 × 计费月数 / 本期天数；缺快照的日期沿用前一天</li>
 * </ul>
 */
public final class BillingCalculator {

    public static final String MONTH = "MONTH";
    public static final String YEAR = "YEAR";

    public static final String ITEM_BASE = "BASE";
    public static final String ITEM_STORE = "STORE";
    public static final String ITEM_ROOM = "ROOM";
    public static final String ITEM_PRORATION = "PRORATION";
    public static final String ITEM_ROOM_OVERAGE = "ROOM_OVERAGE";
    public static final String ITEM_SMS_OVERAGE = "SMS_OVERAGE";
    public static final String ITEM_AI_OVERAGE = "AI_OVERAGE";

    private BillingCalculator() {
    }

    public record ChargeLine(String itemType, String description, long quantity, long unitPrice, long amount) {
    }

    public static boolean isValidCycle(String cycle) {
        return MONTH.equals(cycle) || YEAR.equals(cycle);
    }

    public static int monthsCharged(PlanDO plan, String cycle) {
        return YEAR.equals(cycle) ? plan.getYearlyMonthsCharged() : 1;
    }

    public static LocalDateTime periodEnd(LocalDateTime start, String cycle) {
        return YEAR.equals(cycle) ? start.plusYears(1) : start.plusMonths(1);
    }

    /** 本期天数（按 UTC 日期） */
    public static long periodDays(LocalDateTime start, LocalDateTime end) {
        return Math.max(1, ChronoUnit.DAYS.between(start.toLocalDate(), end.toLocalDate()));
    }

    /** 剩余天数（含今天），限制在 [0, 本期天数] */
    public static long remainingDays(LocalDateTime now, LocalDateTime start, LocalDateTime end) {
        long days = ChronoUnit.DAYS.between(now.toLocalDate(), end.toLocalDate());
        return Math.max(0, Math.min(days, periodDays(start, end)));
    }

    /** 一个完整周期的费用明细 */
    public static List<ChargeLine> periodCharges(PlanDO plan, String cycle, int stores, int rooms) {
        int months = monthsCharged(plan, cycle);
        String unit = YEAR.equals(cycle) ? "（年付按 " + months + " 个月）" : "";
        List<ChargeLine> lines = new ArrayList<>();
        lines.add(new ChargeLine(ITEM_BASE, "基础费" + unit, 1, plan.getMonthlyBasePrice(),
                plan.getMonthlyBasePrice() * months));
        if (stores > 0) {
            lines.add(new ChargeLine(ITEM_STORE, "门店 × " + stores + unit, stores, plan.getMonthlyStorePrice(),
                    plan.getMonthlyStorePrice() * stores * months));
        }
        if (rooms > 0) {
            lines.add(new ChargeLine(ITEM_ROOM, "包房 × " + rooms + unit, rooms, plan.getMonthlyRoomPrice(),
                    plan.getMonthlyRoomPrice() * rooms * months));
        }
        return lines;
    }

    /** 按天折算：变化量 × 月单价 × 计费月数 × 天数 / 本期天数 */
    public static long prorate(long deltaQty, long monthlyUnitPrice, int monthsCharged, long days, long periodDays) {
        BigDecimal numerator = BigDecimal.valueOf(deltaQty).multiply(BigDecimal.valueOf(monthlyUnitPrice))
                .multiply(BigDecimal.valueOf(monthsCharged)).multiply(BigDecimal.valueOf(days));
        return numerator.divide(BigDecimal.valueOf(periodDays), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /**
     * 超额包房·天：[from, to) 每一天取最近一份（日期 ≤ 当天）快照，max(0, 包房数 − 当日配额) 累加。
     * 第一份快照之前的日期不计；配额为空（不限）不计。
     */
    public static long overageRoomDays(List<UsageDailyDO> snapshots, LocalDate from, LocalDate to) {
        TreeMap<LocalDate, UsageDailyDO> byDate = new TreeMap<>();
        for (UsageDailyDO s : snapshots) {
            byDate.put(s.getUsageDate(), s);
        }
        long total = 0;
        for (LocalDate d = from; d.isBefore(to); d = d.plusDays(1)) {
            Map.Entry<LocalDate, UsageDailyDO> e = byDate.floorEntry(d);
            if (e == null || e.getValue().getRoomQuota() == null) {
                continue;
            }
            total += Math.max(0, e.getValue().getRoomCount() - e.getValue().getRoomQuota());
        }
        return total;
    }

    /** 分成金额 = 账单金额 × 万分比，四舍五入；金额 ≤ 0 不分成 */
    public static long commission(long billAmount, int bps) {
        if (billAmount <= 0 || bps <= 0) {
            return 0;
        }
        return BigDecimal.valueOf(billAmount).multiply(BigDecimal.valueOf(bps))
                .divide(BigDecimal.valueOf(10_000), 0, RoundingMode.HALF_UP).longValueExact();
    }

    /** 功能键串（逗号分隔）→ 集合 */
    public static Set<String> parseFeatures(String csv) {
        Set<String> set = new LinkedHashSet<>();
        if (csv == null) {
            return set;
        }
        for (String s : csv.split(",")) {
            if (!s.isBlank()) {
                set.add(s.trim());
            }
        }
        return set;
    }

}
