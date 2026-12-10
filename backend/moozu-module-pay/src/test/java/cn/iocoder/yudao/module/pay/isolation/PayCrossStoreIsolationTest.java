package cn.iocoder.yudao.module.pay.isolation;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import cn.iocoder.yudao.module.pay.dal.mysql.*;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 收银模块跨租户、跨门店交叉测试（H2）：两个租户 × 每租户两家门店，每张门店级表每家门店一行，且故意用相同的业务键
 * （同一订单号、同一退款单号、同一收款编号、同一幂等键、同一收银员）。覆盖每个 Mapper 的通用 CRUD 与全部手写 @Update：
 * 在 A 的上下文里查不到、改不到、删不到 B 的数据；插入时 tenant_id / store_id 来自上下文；品牌级表只看本租户。
 */
@Import(PayIsolationDbTestConfiguration.class)
class PayCrossStoreIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final long[][] STORES = {{11L, 12L}, {21L, 22L}};
    static final long PAYMENT = 7001L;
    static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 12, 0);

    @Resource
    private MoozuPayOrderMapper moozuPayOrderMapper;
    @Resource
    private MoozuPayNotifyLogMapper moozuPayNotifyLogMapper;
    @Resource
    private MoozuPayProfitShareMapper moozuPayProfitShareMapper;
    @Resource
    private MoozuPayGrouponMapper moozuPayGrouponMapper;
    @Resource
    private MoozuPayRefundMapper moozuPayRefundMapper;
    @Resource
    private MoozuPayRefundableMapper moozuPayRefundableMapper;
    @Resource
    private MoozuPayShiftMapper moozuPayShiftMapper;
    @Resource
    private MoozuPayPrintJobMapper moozuPayPrintJobMapper;
    @Resource
    private MoozuPayMerchantMapper moozuPayMerchantMapper;
    @Resource
    private MoozuPayAuditMapper moozuPayAuditMapper;
    @Resource
    private MoozuPayPrintTemplateMapper moozuPayPrintTemplateMapper;
    @Resource
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    /** 正在灌数据的门店（订单号租户内唯一：各店 MP1 / MP2，两个租户相同） */
    private long currentStore;

    private record StoreLevel<T extends StoreBaseDO>(String table, BaseMapperX<T> mapper, Supplier<T> factory,
                                                     Function<T, Long> id) {
    }

    private List<StoreLevel<? extends StoreBaseDO>> levels;
    /** 表 → 门店 → 行 id */
    private final Map<String, Map<Long, Long>> rows = new LinkedHashMap<>();
    /** 品牌级表 → 租户 → 行 id */
    private final Map<String, Map<Long, Long>> tenantRows = new LinkedHashMap<>();

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        levels = List.of(
                new StoreLevel<>("moozu_pay_order", moozuPayOrderMapper, this::order, MoozuPayOrderDO::getId),
                new StoreLevel<>("moozu_pay_notify_log", moozuPayNotifyLogMapper, this::notifyLog, MoozuPayNotifyLogDO::getId),
                new StoreLevel<>("moozu_pay_profit_share", moozuPayProfitShareMapper, this::share, MoozuPayProfitShareDO::getId),
                new StoreLevel<>("moozu_pay_groupon", moozuPayGrouponMapper, this::groupon, MoozuPayGrouponDO::getId),
                new StoreLevel<>("moozu_pay_refund", moozuPayRefundMapper, this::refund, MoozuPayRefundDO::getId),
                new StoreLevel<>("moozu_pay_refundable", moozuPayRefundableMapper, this::refundable, MoozuPayRefundableDO::getId),
                new StoreLevel<>("moozu_pay_shift", moozuPayShiftMapper, this::shift, MoozuPayShiftDO::getId),
                new StoreLevel<>("moozu_pay_print_job", moozuPayPrintJobMapper, this::printJob, MoozuPayPrintJobDO::getId));
        for (int t = 0; t < 2; t++) {
            long tenant = t == 0 ? T1 : T2;
            TenantUtils.execute(tenant, () -> {
                MoozuPayMerchantDO m = new MoozuPayMerchantDO();
                m.setChannel("WECHAT");
                m.setScopeStoreId(0L);
                m.setSubMchId("1900000001"); // 两个租户同一子商户号
                m.setStatus(0);
                moozuPayMerchantMapper.insert(m);
                tenantRows.computeIfAbsent("moozu_pay_merchant", k -> new HashMap<>()).put(tenant, m.getId());
                MoozuPayAuditDO a = new MoozuPayAuditDO();
                a.setAction("REFUND");
                a.setOccurredStoreId(11L);
                a.setCreatedAtUtc(NOW);
                moozuPayAuditMapper.insert(a);
                tenantRows.computeIfAbsent("moozu_pay_audit", k -> new HashMap<>()).put(tenant, a.getId());
                MoozuPayPrintTemplateDO tpl = new MoozuPayPrintTemplateDO();
                tpl.setTemplateType("RECEIPT");
                tpl.setContent("${storeName}");
                moozuPayPrintTemplateMapper.insert(tpl);
                tenantRows.computeIfAbsent("moozu_pay_print_template", k -> new HashMap<>()).put(tenant, tpl.getId());
            });
            for (long store : STORES[t]) {
                in(tenant, store, () -> {
                    seedStore(store);
                    return null;
                });
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void seedStore(long store) {
        currentStore = store;
        for (StoreLevel level : levels) {
            StoreBaseDO row = (StoreBaseDO) level.factory().get();
            row.setStoreId(999L); // 实体上填错门店也不会写进去
            level.mapper().insert(row);
            rows.computeIfAbsent(level.table(), k -> new HashMap<>()).put(store, (Long) level.id().apply(row));
        }
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private <R> R in(long tenant, long store, Supplier<R> fn) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, fn));
    }

    // ==================== 工厂（各店同样的业务键） ====================

    private MoozuPayOrderDO order() {
        MoozuPayOrderDO o = new MoozuPayOrderDO();
        o.setOrderNo("MP" + (currentStore % 10));
        o.setBillId(1L);
        o.setChannel("WECHAT");
        o.setPayMode("NATIVE");
        o.setAmount(1000L);
        o.setCurrency("CNY");
        o.setStatus("PAYING");
        o.setApplyStatus("NONE");
        o.setSubMchId("1900000001");
        o.setBusinessDate(DAY);
        o.setNotifyCount(0);
        o.setIdempotencyKey("k1");
        o.setCreatedAtUtc(NOW);
        return o;
    }

    private MoozuPayNotifyLogDO notifyLog() {
        MoozuPayNotifyLogDO l = new MoozuPayNotifyLogDO();
        l.setChannel("WECHAT");
        l.setOrderNo("MP0001");
        l.setBodySha256("0".repeat(64));
        l.setVerified(true);
        l.setResult("APPLIED");
        l.setReceivedAtUtc(NOW);
        return l;
    }

    private MoozuPayProfitShareDO share() {
        MoozuPayProfitShareDO s = new MoozuPayProfitShareDO();
        s.setPayOrderId(1L);
        s.setShareNo("PS1");
        s.setReceiver("r1");
        s.setAmount(100L);
        s.setStatus("SUCCESS");
        s.setCreatedAtUtc(NOW);
        return s;
    }

    private MoozuPayGrouponDO groupon() {
        MoozuPayGrouponDO g = new MoozuPayGrouponDO();
        g.setPlatform("MEITUAN");
        g.setCouponCode("MT" + System.nanoTime());
        g.setBillId(1L);
        g.setAmount(5000L);
        g.setStatus("REDEEMING");
        g.setSubMchId("poi1");
        g.setBusinessDate(DAY);
        g.setIdempotencyKey("k1");
        g.setCreatedAtUtc(NOW);
        return g;
    }

    private MoozuPayRefundDO refund() {
        MoozuPayRefundDO r = new MoozuPayRefundDO();
        r.setRefundNo("RF" + System.nanoTime());
        r.setBillId(1L);
        r.setPaymentId(PAYMENT);
        r.setMethod("CASH");
        r.setAmount(100L);
        r.setPrincipalAmount(0L);
        r.setBonusAmount(0L);
        r.setRefundMode("POST_SETTLE");
        r.setStatus("PROCESSING");
        r.setReason("测试");
        r.setBusinessDate(DAY);
        r.setIdempotencyKey("k1");
        r.setCreatedAtUtc(NOW);
        return r;
    }

    private MoozuPayRefundableDO refundable() {
        MoozuPayRefundableDO r = new MoozuPayRefundableDO();
        r.setPaymentId(PAYMENT);
        r.setBillId(1L);
        r.setMethod("CASH");
        r.setPaidAmount(1000L);
        r.setRefundedAmount(0L);
        return r;
    }

    private MoozuPayShiftDO shift() {
        MoozuPayShiftDO s = new MoozuPayShiftDO();
        s.setCashierUserId(100L);
        s.setStatus("OPEN");
        s.setBusinessDate(DAY);
        s.setCurrency("CNY");
        s.setOpeningFloat(0L);
        s.setOpenedAtUtc(NOW);
        return s;
    }

    private MoozuPayPrintJobDO printJob() {
        MoozuPayPrintJobDO j = new MoozuPayPrintJobDO();
        j.setTemplateType("RECEIPT");
        j.setRefId(1L);
        j.setMsgId("print-1");
        j.setStatus("SENT");
        j.setContent("x");
        j.setSendCount(1);
        j.setCreatedAtUtc(NOW);
        return j;
    }

    // ==================== 断言 ====================

    @Test
    void insertTakesTenantAndStoreFromContext() {
        for (int t = 0; t < 2; t++) {
            for (long store : STORES[t]) {
                for (String table : rows.keySet()) {
                    Map<String, Object> row = jdbc.queryForMap("SELECT tenant_id, store_id FROM " + table + " WHERE id = ?",
                            rows.get(table).get(store));
                    assertEquals(t == 0 ? T1 : T2, ((Number) row.get("tenant_id")).longValue(), table);
                    assertEquals(store, ((Number) row.get("store_id")).longValue(), table);
                }
            }
        }
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void genericCrudSeesOnlyCurrentStore() {
        for (StoreLevel level : levels) {
            in(T1, 11L, () -> {
                List<?> list = level.mapper().selectList();
                assertEquals(1, list.size(), level.table());
                for (long other : List.of(12L, 21L, 22L)) {
                    Long id = rows.get(level.table()).get(other);
                    assertNull(level.mapper().selectById(id), level.table());
                    assertEquals(0, level.mapper().deleteById(id), level.table());
                }
                return null;
            });
        }
        for (String table : rows.keySet()) {
            assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE deleted = 0", Integer.class), table);
        }
    }

    @Test
    void customQueriesSeeOnlyCurrentStore() {
        in(T1, 11L, () -> {
            assertEquals(rows.get("moozu_pay_order").get(11L), moozuPayOrderMapper.selectByOrderNo("MP1").getId());
            assertEquals(rows.get("moozu_pay_order").get(11L), moozuPayOrderMapper.selectByIdempotencyKey("k1").getId());
            assertEquals(1, moozuPayOrderMapper.selectListByBillId(1L).size());
            assertEquals(1, moozuPayOrderMapper.selectListByBusinessDate(DAY).size());
            assertEquals(1, moozuPayOrderMapper.selectListPending().size());
            assertEquals(1, moozuPayNotifyLogMapper.selectListByOrderNo("MP0001").size());
            assertEquals(1, moozuPayProfitShareMapper.selectListByOrderId(1L).size());
            assertEquals(rows.get("moozu_pay_groupon").get(11L), moozuPayGrouponMapper.selectByIdempotencyKey("k1").getId());
            assertEquals(1, moozuPayGrouponMapper.selectListByBusinessDateAndPlatform(DAY, "MEITUAN").size());
            assertEquals(rows.get("moozu_pay_refund").get(11L), moozuPayRefundMapper.selectByIdempotencyKey("k1").getId());
            assertEquals(1, moozuPayRefundMapper.selectListByPaymentId(PAYMENT).size());
            assertEquals(1, moozuPayRefundMapper.selectListByStatus("PROCESSING").size());
            assertEquals(rows.get("moozu_pay_refundable").get(11L), moozuPayRefundableMapper.selectByPaymentId(PAYMENT).getId());
            assertEquals(rows.get("moozu_pay_shift").get(11L), moozuPayShiftMapper.selectOpenByCashier(100L).getId());
            assertEquals(rows.get("moozu_pay_print_job").get(11L), moozuPayPrintJobMapper.selectByMsgId("print-1").getId());
            return null;
        });
        // 按营业日分页（B2）：每家门店都有同一营业日、同一状态的行，只能列出本店那一行
        for (int t = 0; t < 2; t++) {
            long tenant = t == 0 ? T1 : T2;
            for (long store : STORES[t]) {
                in(tenant, store, () -> {
                    cn.iocoder.yudao.framework.common.pojo.PageParam page = new cn.iocoder.yudao.framework.common.pojo.PageParam();
                    var orders = moozuPayOrderMapper.selectPageByBusinessDate(page, DAY, "PAYING", "WECHAT");
                    assertEquals(1L, orders.getTotal());
                    assertEquals(rows.get("moozu_pay_order").get(store), orders.getList().get(0).getId());
                    var refunds = moozuPayRefundMapper.selectPageByBusinessDate(page, DAY, null, null);
                    assertEquals(1L, refunds.getTotal());
                    assertEquals(rows.get("moozu_pay_refund").get(store), refunds.getList().get(0).getId());
                    var groupons = moozuPayGrouponMapper.selectPageByBusinessDate(page, DAY, "REDEEMING", "MEITUAN");
                    assertEquals(1L, groupons.getTotal());
                    assertEquals(rows.get("moozu_pay_groupon").get(store), groupons.getList().get(0).getId());
                    // 过滤条件生效
                    assertEquals(0L, moozuPayOrderMapper.selectPageByBusinessDate(page, DAY, "SUCCESS", null).getTotal());
                    assertEquals(0L, moozuPayRefundMapper.selectPageByBusinessDate(page, DAY.plusDays(1), null, null).getTotal());
                    assertEquals(0L, moozuPayGrouponMapper.selectPageByBusinessDate(page, DAY, null, "DOUYIN").getTotal());
                    return null;
                });
            }
        }
        // 品牌级：只看本租户
        for (long tenant : List.of(T1, T2)) {
            TenantUtils.execute(tenant, () -> {
                assertEquals(tenantRows.get("moozu_pay_merchant").get(tenant),
                        moozuPayMerchantMapper.selectByScope("WECHAT", 0L).getId());
                assertEquals(1, moozuPayMerchantMapper.selectListOrdered().size());
                assertEquals(List.of(tenantRows.get("moozu_pay_audit").get(tenant)),
                        moozuPayAuditMapper.selectListByStore(11L, null).stream().map(MoozuPayAuditDO::getId).toList());
                assertEquals(tenantRows.get("moozu_pay_print_template").get(tenant),
                        moozuPayPrintTemplateMapper.selectByType("RECEIPT").getId());
            });
        }
    }

    @Test
    void handWrittenUpdatesCannotTouchOtherStores() {
        for (long other : List.of(12L, 21L, 22L)) {
            long orderId = rows.get("moozu_pay_order").get(other);
            long grouponId = rows.get("moozu_pay_groupon").get(other);
            long refundId = rows.get("moozu_pay_refund").get(other);
            long shiftId = rows.get("moozu_pay_shift").get(other);
            long shareId = rows.get("moozu_pay_profit_share").get(other);
            in(T1, 11L, () -> {
                assertEquals(0, moozuPayOrderMapper.markSuccess(orderId, "t", NOW));
                assertEquals(0, moozuPayOrderMapper.markApplied(orderId, 1L));
                assertEquals(0, moozuPayOrderMapper.markRejected(orderId, "x", "AR1"));
                assertEquals(0, moozuPayOrderMapper.markClosed(orderId));
                assertEquals(0, moozuPayOrderMapper.markFailed(orderId, "x"));
                assertEquals(0, moozuPayOrderMapper.incNotifyCount(orderId));
                assertEquals(0, moozuPayOrderMapper.touchSync(orderId, NOW));
                assertEquals(0, moozuPayProfitShareMapper.markReturned(shareId, NOW));
                assertEquals(0, moozuPayGrouponMapper.markVerified(grouponId, "v", NOW));
                assertEquals(0, moozuPayGrouponMapper.markRedeemed(grouponId, 1L));
                assertEquals(0, moozuPayGrouponMapper.markFailed(grouponId, "x"));
                assertEquals(0, moozuPayRefundMapper.markSuccess(refundId, "c", null, "POST_SETTLE", NOW));
                assertEquals(0, moozuPayRefundMapper.markFailed(refundId, "x"));
                assertEquals(1, moozuPayRefundableMapper.addRefunded(PAYMENT, 10), "同一收款编号只改到本店那一行");
                assertEquals(1, moozuPayRefundableMapper.releaseRefunded(PAYMENT, 10));
                assertEquals(0, moozuPayShiftMapper.close(shiftId, NOW, 0, 0, 0, null, "{}"));
                assertEquals(1, moozuPayPrintJobMapper.markDone("print-1", "DONE", "ok", NOW), "同一消息 ID 只改本店");
                jdbc.update("UPDATE moozu_pay_print_job SET status = 'SENT' WHERE id = ?", rows.get("moozu_pay_print_job").get(11L));
                return null;
            });
            assertEquals("PAYING", jdbc.queryForObject("SELECT status FROM moozu_pay_order WHERE id = ?", String.class, orderId));
            assertEquals(0, jdbc.queryForObject("SELECT notify_count FROM moozu_pay_order WHERE id = ?", Integer.class, orderId));
            assertEquals("REDEEMING", jdbc.queryForObject("SELECT status FROM moozu_pay_groupon WHERE id = ?", String.class, grouponId));
            assertEquals("PROCESSING", jdbc.queryForObject("SELECT status FROM moozu_pay_refund WHERE id = ?", String.class, refundId));
            assertEquals("OPEN", jdbc.queryForObject("SELECT status FROM moozu_pay_shift WHERE id = ?", String.class, shiftId));
            assertEquals(0L, jdbc.queryForObject("SELECT refunded_amount FROM moozu_pay_refundable WHERE store_id = ?", Long.class, other));
            assertEquals("SENT", jdbc.queryForObject("SELECT status FROM moozu_pay_print_job WHERE store_id = ?", String.class, other));
        }
        // 本店自己的可以改，且状态只流转一次
        long mine = rows.get("moozu_pay_order").get(11L);
        in(T1, 11L, () -> {
            assertEquals(1, moozuPayOrderMapper.markSuccess(mine, "t", NOW));
            assertEquals(0, moozuPayOrderMapper.markSuccess(mine, "t2", NOW), "已成功不能再成功");
            assertEquals(1, moozuPayOrderMapper.markApplied(mine, 1L));
            assertEquals(0, moozuPayOrderMapper.markApplied(mine, 2L));
            assertEquals(1, moozuPayRefundableMapper.addRefunded(PAYMENT, 1000));
            assertEquals(0, moozuPayRefundableMapper.addRefunded(PAYMENT, 1), "不能超退");
            return null;
        });
    }

    @Test
    void missingContextFailsClosed() {
        // 只有租户没有门店：门店级表报错（不是查全部门店）
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> moozuPayOrderMapper.selectList()));
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> moozuPayRefundMapper.selectList()));
        // 没有租户：品牌级表报错
        assertThrows(Exception.class, () -> moozuPayMerchantMapper.selectList());
    }

}
