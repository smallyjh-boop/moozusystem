package cn.iocoder.yudao.module.platform.service.billing;

import java.time.*;
import java.util.List;

/**
 * 订阅状态机（纯函数，定时任务和接口层守卫共用同一套判断）：
 * <pre>
 *   TRIAL / ACTIVE ──(已付到)──▶ GRACE ──(宽限期结束 且 各门店营业日结束)──▶ READONLY
 *         ▲                                                              │
 *         └──────────────────────── 续费（付清下一期账单） ─────────────────┘
 * </pre>
 * 关键约束：只读不能在晚高峰切断营业中的门店。宽限期结束后，每家门店在它<b>下一个营业日切换时刻</b>才转只读
 * （门店本地时区 + 营业日切换时间）；品牌整体（不带门店的管理接口）等最后一家门店转只读后才转只读。
 */
public final class SubscriptionStates {

    public static final String TRIAL = "TRIAL";
    public static final String ACTIVE = "ACTIVE";
    public static final String GRACE = "GRACE";
    public static final String READONLY = "READONLY";
    public static final String CANCELLED = "CANCELLED";

    private SubscriptionStates() {
    }

    /** 门店的时区与营业日切换时间 */
    public record StoreClock(Long storeId, ZoneId zone, LocalTime cutover) {
    }

    /** 某门店转只读的时刻：宽限期结束时刻之后（含）的第一个营业日切换时刻 */
    public static Instant storeReadonlyAt(Instant graceEnd, ZoneId zone, LocalTime cutover) {
        LocalTime cut = cutover == null ? LocalTime.MIDNIGHT : cutover;
        ZonedDateTime local = graceEnd.atZone(zone);
        ZonedDateTime candidate = local.toLocalDate().atTime(cut).atZone(zone);
        if (candidate.toInstant().isBefore(graceEnd)) {
            candidate = local.toLocalDate().plusDays(1).atTime(cut).atZone(zone);
        }
        return candidate.toInstant();
    }

    /** 品牌整体转只读的时刻 = 各门店转只读时刻的最大值；没有门店时 = 宽限期结束 */
    public static Instant brandReadonlyAt(Instant graceEnd, List<StoreClock> stores) {
        Instant max = graceEnd;
        for (StoreClock s : stores) {
            Instant at = storeReadonlyAt(graceEnd, s.zone(), s.cutover());
            if (at.isAfter(max)) {
                max = at;
            }
        }
        return max;
    }

    /**
     * 品牌整体状态。
     *
     * @param brandReadonlyAt {@link #brandReadonlyAt} 的结果
     */
    public static String evaluate(boolean cancelled, boolean inTrial, Instant paidUntil, Instant brandReadonlyAt,
                                  Instant now) {
        if (cancelled) {
            return CANCELLED;
        }
        if (now.isBefore(paidUntil)) {
            return inTrial ? TRIAL : ACTIVE;
        }
        if (now.isBefore(brandReadonlyAt)) {
            return GRACE;
        }
        return READONLY;
    }

    /** 某门店此刻是否只读（已付到之后、宽限期结束后的营业日切换时刻起） */
    public static boolean isStoreReadonly(Instant paidUntil, Instant graceEnd, StoreClock store, Instant now) {
        if (now.isBefore(paidUntil) || now.isBefore(graceEnd)) {
            return false;
        }
        return !now.isBefore(storeReadonlyAt(graceEnd, store.zone(), store.cutover()));
    }

}
