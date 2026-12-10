package cn.iocoder.yudao.module.platform.service.dashboard;

import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import cn.iocoder.yudao.module.platform.dal.mysql.SubscriptionMapper;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.framework.PlatformProperties;
import cn.iocoder.yudao.module.platform.service.billing.BrandDirectory;
import cn.iocoder.yudao.module.platform.service.billing.SubscriptionStatusService;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import com.baomidou.dynamic.datasource.DynamicRoutingDataSource;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.time.*;
import java.util.*;

/**
 * 平台看板与代理商汇总：只做数量与金额汇总（COUNT / SUM），不返回任何会员、顾客或员工的个人数据。
 *
 * 跨品牌汇总走平台数据源（数据库角色 moozu_platform，RLS 由 platform_all 策略放行），SQL 只读、只聚合。
 * 架构方案第 4 节的目标形态是"各单元推送脱敏汇总指标到控制面"，阶段 A 只有一个单元，先直接聚合；拆单元时换成汇总表。
 */
@Service
public class PlatformDashboardService {

    /** 平台数据源名（与门店迁移共用） */
    public static final String PLATFORM_DS = "platform";

    private static final String SQL_STORES =
            "SELECT tenant_id, id, timezone, business_day_cutover, currency FROM moozu_store WHERE deleted = 0";
    private static final String SQL_ROOMS =
            "SELECT tenant_id, COUNT(*) AS cnt FROM moozu_room WHERE deleted = 0 GROUP BY tenant_id";
    /** 网关心跳在 N 秒内（数据库时间）算在线 */
    private static final String SQL_ONLINE =
            "SELECT tenant_id, store_id FROM moozu_edge_store_lease WHERE deleted = 0 "
                    + "AND last_heartbeat_utc >= (now() AT TIME ZONE 'utc') - make_interval(secs => :secs)";
    /** 近几天按门店、营业日汇总的收款（只汇总金额） */
    private static final String SQL_REVENUE =
            "SELECT tenant_id, store_id, business_date, SUM(amount) AS amount FROM moozu_bill_payment "
                    + "WHERE deleted = 0 AND status = 'SUCCESS' AND business_date >= :minDate "
                    + "GROUP BY tenant_id, store_id, business_date";

    @Resource
    private DataSource dataSource;
    @Resource
    private SubscriptionMapper subscriptionMapper;
    @Resource
    private SubscriptionStatusService statusService;
    @Resource
    private BrandDirectory brandDirectory;
    @Resource
    private PlatformClock platformClock;
    @Resource
    private PlatformProperties platformProperties;

    private volatile NamedParameterJdbcTemplate jdbc;

    private NamedParameterJdbcTemplate jdbc() {
        if (jdbc == null) {
            synchronized (this) {
                if (jdbc == null) {
                    jdbc = new NamedParameterJdbcTemplate(((DynamicRoutingDataSource) dataSource).getDataSource(PLATFORM_DS));
                }
            }
        }
        return jdbc;
    }

    @Data
    public static class BrandSummary {
        private Long brandTenantId;
        private String brandName;
        private String subscriptionStatus;
        private LocalDateTime paidUntilUtc;
        private int storeCount;
        private int roomCount;
        private int onlineStoreCount;
        /** 今日（各门店当前营业日）营业额，按币种汇总 */
        private Map<String, Long> todayRevenue = new TreeMap<>();
    }

    @Data
    public static class ExpiringBrand {
        private Long brandTenantId;
        private String brandName;
        private String status;
        private LocalDateTime paidUntilUtc;
        private LocalDateTime graceEndUtc;
    }

    @Data
    public static class Dashboard {
        private int brandCount;
        private int subscribedBrandCount;
        private int storeCount;
        private int onlineStoreCount;
        private Map<String, Long> todayRevenue = new TreeMap<>();
        private Map<String, Integer> subscriptionStatusCounts = new TreeMap<>();
        private List<ExpiringBrand> expiring = new ArrayList<>();
    }

    private record StoreRow(long tenantId, long storeId, ZoneId zone, LocalTime cutover, String currency) {
    }

    /** 平台看板 */
    public Dashboard dashboard() {
        Dashboard d = new Dashboard();
        Map<Long, String> names = brandDirectory.names();
        names.remove(platformProperties.getPlatformTenantId());
        d.setBrandCount(names.size());
        Map<Long, BrandSummary> summaries = summarize(null);
        for (BrandSummary s : summaries.values()) {
            d.setStoreCount(d.getStoreCount() + s.getStoreCount());
            d.setOnlineStoreCount(d.getOnlineStoreCount() + s.getOnlineStoreCount());
            s.getTodayRevenue().forEach((cur, amt) -> d.getTodayRevenue().merge(cur, amt, Long::sum));
        }
        Instant now = platformClock.now();
        LocalDateTime soon = platformClock.nowUtc().plusDays(platformProperties.getBilling().getExpiringWithinDays());
        for (SubscriptionDO sub : subscriptionMapper.selectList()) {
            String status = statusService.evaluate(sub, now);
            d.getSubscriptionStatusCounts().merge(status, 1, Integer::sum);
            if (!"CANCELLED".equals(status)) {
                d.setSubscribedBrandCount(d.getSubscribedBrandCount() + 1);
            }
            boolean expiringSoon = sub.getPaidUntilUtc().isBefore(soon);
            if (expiringSoon && !"CANCELLED".equals(status)) {
                ExpiringBrand e = new ExpiringBrand();
                e.setBrandTenantId(sub.getBrandTenantId());
                e.setBrandName(names.get(sub.getBrandTenantId()));
                e.setStatus(status);
                e.setPaidUntilUtc(sub.getPaidUntilUtc());
                e.setGraceEndUtc(sub.getGraceEndUtc());
                d.getExpiring().add(e);
            }
        }
        d.getExpiring().sort(Comparator.comparing(ExpiringBrand::getPaidUntilUtc));
        return d;
    }

    /** 指定品牌的汇总（代理商门户用） */
    public List<BrandSummary> brandSummaries(Set<Long> brandIds) {
        if (brandIds.isEmpty()) {
            return List.of();
        }
        return new ArrayList<>(summarize(brandIds).values());
    }

    /** brandIds 为空 = 全部品牌 */
    private Map<Long, BrandSummary> summarize(Set<Long> brandIds) {
        Map<Long, String> names = brandDirectory.names();
        Map<Long, BrandSummary> result = new LinkedHashMap<>();
        if (brandIds != null) {
            for (Long id : brandIds) {
                summary(result, names, id);
            }
        }
        // 门店（时区、营业日切换时间、币种）
        Map<Long, StoreRow> stores = new HashMap<>();
        jdbc().query(SQL_STORES, new MapSqlParameterSource(), rs -> {
            long tenant = rs.getLong("tenant_id");
            if (brandIds != null && !brandIds.contains(tenant)) {
                return;
            }
            java.sql.Time cut = rs.getTime("business_day_cutover");
            stores.put(rs.getLong("id"), new StoreRow(tenant, rs.getLong("id"), ZoneId.of(rs.getString("timezone")),
                    cut == null ? LocalTime.MIDNIGHT : cut.toLocalTime(), rs.getString("currency")));
            summary(result, names, tenant).storeCount++;
        });
        jdbc().query(SQL_ROOMS, new MapSqlParameterSource(), rs -> {
            long tenant = rs.getLong("tenant_id");
            if (brandIds == null || brandIds.contains(tenant)) {
                summary(result, names, tenant).roomCount += rs.getInt("cnt");
            }
        });
        jdbc().query(SQL_ONLINE, new MapSqlParameterSource("secs", platformProperties.getDashboard().getOnlineHeartbeatSeconds()),
                rs -> {
                    StoreRow s = stores.get(rs.getLong("store_id"));
                    if (s != null) {
                        summary(result, names, s.tenantId()).onlineStoreCount++;
                    }
                });
        // 今日营业额：各门店按自己的时区和营业日切换时间算"今天"，只汇总金额
        Instant now = platformClock.now();
        LocalDate minDate = LocalDate.ofInstant(now, ZoneOffset.UTC).minusDays(2);
        jdbc().query(SQL_REVENUE, new MapSqlParameterSource("minDate", minDate), rs -> {
            StoreRow s = stores.get(rs.getLong("store_id"));
            if (s == null) {
                return;
            }
            LocalDate today = BusinessDayUtils.businessDate(s.zone(), s.cutover(), now);
            if (today.equals(rs.getDate("business_date").toLocalDate())) {
                summary(result, names, s.tenantId()).getTodayRevenue().merge(s.currency(), rs.getLong("amount"), Long::sum);
            }
        });
        // 订阅状态
        for (BrandSummary s : result.values()) {
            SubscriptionDO sub = subscriptionMapper.selectByBrand(s.getBrandTenantId());
            if (sub != null) {
                s.setSubscriptionStatus(statusService.evaluate(sub, now));
                s.setPaidUntilUtc(sub.getPaidUntilUtc());
            }
        }
        result.remove(platformProperties.getPlatformTenantId());
        return result;
    }

    private static BrandSummary summary(Map<Long, BrandSummary> result, Map<Long, String> names, long tenant) {
        return result.computeIfAbsent(tenant, t -> {
            BrandSummary s = new BrandSummary();
            s.setBrandTenantId(t);
            s.setBrandName(names.get(t));
            return s;
        });
    }

}
