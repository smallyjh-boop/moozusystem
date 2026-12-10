package cn.iocoder.yudao.module.trade.service.migration;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import jakarta.annotation.Resource;
import lombok.Data;
import com.baomidou.dynamic.datasource.DynamicRoutingDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;

/**
 * 门店迁移（同一单元内）：把一家门店及其门店级数据从原品牌迁到目标品牌。
 *
 * 平台级操作：用平台数据源（数据库角色 moozu_platform）直接 JDBC 执行，每条 SQL 都显式带 tenant_id / store_id 条件，
 * 不经过租户和门店拦截器，也不受行级安全的租户策略约束。
 * 门店级表从 MyBatis Plus 元数据中自动发现（所有继承 StoreBaseDO 的实体），新模块的表不会漏迁。
 *
 * 规则：
 * - 前提：门店已停业，且没有消费中或结账中的会话
 * - 门店员工关系不迁移（员工账号属于原品牌），由新品牌重新分配；报告列出被移除的数量
 * - 储值：只在本店发生过流水的"专属会员"账户整体迁移（账户 + 全部流水）；在其他门店也有流水的"共享会员"
 *   留在原品牌，列入报告，按转让协议线下处理
 * - 执行前后核对：各表行数、账单与支付金额、储值余额与流水合计；不一致整体回滚
 * - 跨单元迁移（导出 → 改写 → 导入）复用同一份核对报告，尚未实现
 */
@Service
public class StoreMigrationService {

    private static final String STAFF_TABLE = "moozu_store_staff";

    /** 平台数据源名（数据库角色 moozu_platform，RLS 由 platform_all 策略放行） */
    public static final String PLATFORM_DS = "platform";

    @Resource
    private DataSource dataSource;

    private volatile NamedParameterJdbcTemplate jdbc;
    private volatile TransactionTemplate transactionTemplate;

    /** 平台级跨租户操作必须走平台数据源：应用数据源在 PostgreSQL 行级安全下只能看到当前租户 */
    private NamedParameterJdbcTemplate jdbc() {
        if (jdbc == null) {
            synchronized (this) {
                if (jdbc == null) {
                    DataSource platform = ((DynamicRoutingDataSource) dataSource).getDataSource(PLATFORM_DS);
                    transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(platform));
                    jdbc = new NamedParameterJdbcTemplate(platform);
                }
            }
        }
        return jdbc;
    }

    private TransactionTemplate tx() {
        jdbc();
        return transactionTemplate;
    }

    @Data
    public static class Request {
        private Long storeId;
        private Long fromTenantId;
        private Long toTenantId;
        private Long toLegalEntityId;
        /** 新品牌下的门店编码，空则沿用 */
        private String newStoreCode;
    }

    @Data
    public static class Snapshot {
        private Map<String, Long> rowCounts = new TreeMap<>();
        private long billAmountDue;
        private long billPaid;
        private long itemAmount;
        private long paymentAmount;
        private long svPrincipal;
        private long svBonus;
        private long svLedgerPrincipal;
        private long svLedgerBonus;
        private int svAccounts;
    }

    @Data
    public static class Report {
        private boolean dryRun;
        private Long storeId;
        private Long fromTenantId;
        private Long toTenantId;
        private List<String> storeTables;
        private int staffRemoved;
        private List<Long> exclusiveSvAccountIds = new ArrayList<>();
        private List<Map<String, Object>> sharedSvAccounts = new ArrayList<>();
        private Snapshot before;
        private Snapshot after;
        private List<String> mismatches = new ArrayList<>();
        private Long migrationId;

        public boolean isConsistent() {
            return mismatches.isEmpty();
        }
    }

    public Report preview(Request req) {
        return run(req, true);
    }

    public Report execute(Request req) {
        return run(req, false);
    }

    private Report run(Request req, boolean dryRun) {
        validate(req);
        Report report = new Report();
        report.setDryRun(dryRun);
        report.setStoreId(req.getStoreId());
        report.setFromTenantId(req.getFromTenantId());
        report.setToTenantId(req.getToTenantId());
        report.setStoreTables(storeTables());
        classifySvAccounts(req, report);
        report.setStaffRemoved(count("SELECT COUNT(*) FROM " + STAFF_TABLE
                + " WHERE tenant_id = :from AND store_id = :store AND deleted = 0", params(req)));
        report.setBefore(snapshot(req.getFromTenantId(), req.getStoreId(), report.getExclusiveSvAccountIds(),
                report.getStoreTables()));
        if (dryRun) {
            return report;
        }
        try {
            tx().executeWithoutResult(status -> {
                move(req, report);
                report.setAfter(snapshot(req.getToTenantId(), req.getStoreId(), report.getExclusiveSvAccountIds(),
                        report.getStoreTables()));
                compare(report);
                if (!report.isConsistent()) {
                    status.setRollbackOnly();
                }
            });
        } catch (RuntimeException e) {
            report.getMismatches().add("执行异常，已回滚：" + e.getMessage());
            throw e;
        } finally {
            report.setMigrationId(saveRecord(req, report));
        }
        if (!report.isConsistent()) {
            throw exception0(500, "迁移前后核对不一致，已整体回滚：" + report.getMismatches());
        }
        return report;
    }

    private void validate(Request req) {
        MapSqlParameterSource p = params(req);
        Map<String, Object> store = one("SELECT status, code FROM moozu_store WHERE id = :store AND tenant_id = :from "
                + "AND deleted = 0", p);
        if (store == null) {
            throw exception0(400, "门店不存在或不属于原品牌");
        }
        if (((Number) store.get("status")).intValue() != 1) {
            throw exception0(400, "门店必须先停业");
        }
        if (Objects.equals(req.getFromTenantId(), req.getToTenantId())) {
            throw exception0(400, "原品牌与目标品牌相同");
        }
        if (count("SELECT COUNT(*) FROM system_tenant WHERE id = :to AND deleted = 0", p) != 1) {
            throw exception0(400, "目标品牌不存在");
        }
        if (count("SELECT COUNT(*) FROM moozu_legal_entity WHERE id = :entity AND tenant_id = :to AND deleted = 0", p) != 1) {
            throw exception0(400, "目标经营主体不存在或不属于目标品牌");
        }
        String code = req.getNewStoreCode() != null ? req.getNewStoreCode() : (String) store.get("code");
        if (count("SELECT COUNT(*) FROM moozu_store WHERE tenant_id = :to AND code = :code AND deleted = 0",
                p.addValue("code", code)) > 0) {
            throw exception0(400, "目标品牌下门店编码已存在：" + code);
        }
        if (count("SELECT COUNT(*) FROM moozu_room_session WHERE tenant_id = :from AND store_id = :store "
                + "AND status IN ('OPEN', 'SETTLING') AND deleted = 0", p) > 0) {
            throw exception0(400, "门店还有消费中或结账中的会话");
        }
    }

    private void classifySvAccounts(Request req, Report report) {
        List<Map<String, Object>> rows = jdbc().queryForList(
                "SELECT account_id, SUM(CASE WHEN occurred_store_id = :store THEN 1 ELSE 0 END) AS here, "
                        + "SUM(CASE WHEN occurred_store_id IS NULL OR occurred_store_id <> :store THEN 1 ELSE 0 END) AS elsewhere "
                        + "FROM moozu_sv_ledger WHERE tenant_id = :from AND deleted = 0 GROUP BY account_id "
                        + "HAVING SUM(CASE WHEN occurred_store_id = :store THEN 1 ELSE 0 END) > 0", params(req));
        for (Map<String, Object> row : rows) {
            Long accountId = ((Number) row.get("account_id")).longValue();
            if (((Number) row.get("elsewhere")).longValue() == 0) {
                report.getExclusiveSvAccountIds().add(accountId);
            } else {
                Map<String, Object> acc = one("SELECT id, member_id, principal_balance, bonus_balance "
                        + "FROM moozu_sv_account WHERE id = :id", new MapSqlParameterSource("id", accountId));
                report.getSharedSvAccounts().add(acc);
            }
        }
    }

    private void move(Request req, Report report) {
        MapSqlParameterSource p = params(req);
        // 1. 门店员工关系：删除（逻辑删除），由新品牌重新分配
        jdbc().update("UPDATE " + STAFF_TABLE + " SET deleted = 1 WHERE tenant_id = :from AND store_id = :store", p);
        // 2. 门店级表：改写 tenant_id
        for (String table : report.getStoreTables()) {
            String extra = STAFF_TABLE.equals(table) ? " AND deleted = 0" : "";
            jdbc().update("UPDATE " + table + " SET tenant_id = :to WHERE tenant_id = :from AND store_id = :store"
                    + extra, p);
        }
        // 3. 门店本身
        String codeSet = req.getNewStoreCode() != null ? ", code = :code" : "";
        jdbc().update("UPDATE moozu_store SET tenant_id = :to, legal_entity_id = :entity" + codeSet
                + " WHERE id = :store AND tenant_id = :from", p.addValue("code", req.getNewStoreCode()));
        // 4. 专属会员储值账户 + 全部流水
        if (!report.getExclusiveSvAccountIds().isEmpty()) {
            MapSqlParameterSource sp = params(req).addValue("ids", report.getExclusiveSvAccountIds());
            jdbc().update("UPDATE moozu_sv_account SET tenant_id = :to WHERE tenant_id = :from AND id IN (:ids)", sp);
            jdbc().update("UPDATE moozu_sv_ledger SET tenant_id = :to WHERE tenant_id = :from AND account_id IN (:ids)", sp);
        }
    }

    private Snapshot snapshot(Long tenantId, Long storeId, List<Long> svAccountIds, List<String> tables) {
        MapSqlParameterSource p = new MapSqlParameterSource().addValue("t", tenantId).addValue("store", storeId);
        Snapshot s = new Snapshot();
        for (String table : tables) {
            if (STAFF_TABLE.equals(table)) {
                continue; // 员工关系不迁移，单独统计
            }
            s.getRowCounts().put(table, (long) count("SELECT COUNT(*) FROM " + table
                    + " WHERE tenant_id = :t AND store_id = :store AND deleted = 0", p));
        }
        s.setBillAmountDue(sum("SELECT SUM(amount_due) FROM moozu_bill WHERE tenant_id = :t AND store_id = :store AND deleted = 0", p));
        s.setBillPaid(sum("SELECT SUM(paid_amount) FROM moozu_bill WHERE tenant_id = :t AND store_id = :store AND deleted = 0", p));
        s.setItemAmount(sum("SELECT SUM(amount) FROM moozu_bill_item WHERE tenant_id = :t AND store_id = :store AND deleted = 0", p));
        s.setPaymentAmount(sum("SELECT SUM(amount) FROM moozu_bill_payment WHERE tenant_id = :t AND store_id = :store "
                + "AND status = 'SUCCESS' AND deleted = 0", p));
        if (!svAccountIds.isEmpty()) {
            p.addValue("ids", svAccountIds);
            s.setSvAccounts(count("SELECT COUNT(*) FROM moozu_sv_account WHERE tenant_id = :t AND id IN (:ids) AND deleted = 0", p));
            s.setSvPrincipal(sum("SELECT SUM(principal_balance) FROM moozu_sv_account WHERE tenant_id = :t AND id IN (:ids) AND deleted = 0", p));
            s.setSvBonus(sum("SELECT SUM(bonus_balance) FROM moozu_sv_account WHERE tenant_id = :t AND id IN (:ids) AND deleted = 0", p));
            s.setSvLedgerPrincipal(sum("SELECT SUM(principal_delta) FROM moozu_sv_ledger WHERE tenant_id = :t AND account_id IN (:ids) AND deleted = 0", p));
            s.setSvLedgerBonus(sum("SELECT SUM(bonus_delta) FROM moozu_sv_ledger WHERE tenant_id = :t AND account_id IN (:ids) AND deleted = 0", p));
        }
        return s;
    }

    private void compare(Report report) {
        Snapshot b = report.getBefore();
        Snapshot a = report.getAfter();
        b.getRowCounts().forEach((table, n) -> {
            if (!Objects.equals(n, a.getRowCounts().get(table))) {
                report.getMismatches().add(table + " 行数 " + n + " → " + a.getRowCounts().get(table));
            }
        });
        check(report, "账单应收", b.getBillAmountDue(), a.getBillAmountDue());
        check(report, "账单已收", b.getBillPaid(), a.getBillPaid());
        check(report, "明细合计", b.getItemAmount(), a.getItemAmount());
        check(report, "支付合计", b.getPaymentAmount(), a.getPaymentAmount());
        check(report, "储值账户数", b.getSvAccounts(), a.getSvAccounts());
        check(report, "储值本金", b.getSvPrincipal(), a.getSvPrincipal());
        check(report, "储值赠送金", b.getSvBonus(), a.getSvBonus());
        check(report, "迁移后本金余额 = 流水合计", a.getSvPrincipal(), a.getSvLedgerPrincipal());
        check(report, "迁移后赠送金余额 = 流水合计", a.getSvBonus(), a.getSvLedgerBonus());
    }

    private static void check(Report report, String name, long before, long after) {
        if (before != after) {
            report.getMismatches().add(name + " " + before + " → " + after);
        }
    }

    private Long saveRecord(Request req, Report report) {
        long id = IdWorker.getId();
        jdbc().update("INSERT INTO moozu_store_migration (id, migrated_store_id, from_tenant_id, to_tenant_id, "
                        + "to_legal_entity_id, status, consistent, report_json) VALUES (:id, :store, :from, :to, :entity, "
                        + ":status, :consistent, :report)",
                params(req).addValue("id", id)
                        .addValue("status", report.isConsistent() ? "SUCCEEDED" : "FAILED")
                        .addValue("consistent", report.isConsistent())
                        .addValue("report", JsonUtils.toJsonString(report)));
        return id;
    }

    /** 所有继承 StoreBaseDO 的实体对应的表 */
    private static List<String> storeTables() {
        return TableInfoHelper.getTableInfos().stream()
                .filter(t -> StoreBaseDO.class.isAssignableFrom(t.getEntityType()))
                .map(TableInfo::getTableName).distinct().sorted().collect(Collectors.toList());
    }

    private static MapSqlParameterSource params(Request req) {
        return new MapSqlParameterSource().addValue("store", req.getStoreId()).addValue("from", req.getFromTenantId())
                .addValue("to", req.getToTenantId()).addValue("entity", req.getToLegalEntityId());
    }

    private int count(String sql, MapSqlParameterSource p) {
        Number n = jdbc().queryForObject(sql, p, Number.class);
        return n == null ? 0 : n.intValue();
    }

    private long sum(String sql, MapSqlParameterSource p) {
        Number n = jdbc().queryForObject(sql, p, Number.class);
        return n == null ? 0 : n.longValue();
    }

    private Map<String, Object> one(String sql, MapSqlParameterSource p) {
        List<Map<String, Object>> rows = jdbc().queryForList(sql, p);
        return rows.isEmpty() ? null : rows.get(0);
    }

}
