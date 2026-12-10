package cn.iocoder.yudao.module.trade.isolation;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.store.config.MoozuStoreAutoConfiguration;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.config.TenantProperties;
import cn.iocoder.yudao.framework.tenant.config.YudaoTenantAutoConfiguration;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillQueryService;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Lazy;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

/**
 * 账单按营业日列表（B2，只读）的跨租户、跨门店交叉测试（H2，生产同款租户 → 门店拦截器）：
 * 两个租户 × 每租户两家门店，每家门店同一营业日、同一包房编号、同一状态各有账单；
 * 在某店上下文里只能列出本店的账单，按状态 / 包房筛选也查不到别的门店 / 品牌的数据。
 */
@Import({BillQueryIsolationTest.Config.class, BillQueryService.class})
class BillQueryIsolationTest extends BaseDbUnitTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean
        @Lazy(false)
        public TenantLineInnerInterceptor tenantLineInnerInterceptor(MybatisPlusInterceptor interceptor) {
            return new YudaoTenantAutoConfiguration().tenantLineInnerInterceptor(new TenantProperties(), interceptor);
        }

        @Bean
        @Lazy(false)
        public TenantLineInnerInterceptor storeLineInnerInterceptor(MybatisPlusInterceptor interceptor,
                                                                    @Qualifier("tenantLineInnerInterceptor") TenantLineInnerInterceptor tenantLine) {
            return new MoozuStoreAutoConfiguration().storeLineInnerInterceptor(interceptor);
        }
    }

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final long[][] STORES = {{11L, 12L}, {21L, 22L}};
    static final long ROOM = 300L;
    static final long ROOM2 = 301L;
    static final LocalDate DAY = LocalDate.of(2026, 12, 10);
    static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 10, 4, 0);

    @MockitoBean
    private RoomMapper roomMapper;
    @Resource
    private BillMapper billMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private BillQueryService billQueryService;

    /** 门店 → [付清账单, 结账中账单, 别的营业日账单] */
    private final Map<Long, List<Long>> bills = new HashMap<>();

    @BeforeEach
    void seed() {
        when(roomMapper.selectByIds(anyCollection())).thenAnswer(i -> {
            List<RoomDO> out = new ArrayList<>();
            for (Object id : i.<Collection<?>>getArgument(0)) {
                RoomDO r = new RoomDO();
                r.setId((Long) id);
                r.setRoomNo("V" + id);
                out.add(r);
            }
            return out;
        });
        for (int t = 0; t < 2; t++) {
            long tenant = t == 0 ? T1 : T2;
            for (long store : STORES[t]) {
                in(tenant, store, () -> {
                    List<Long> ids = new ArrayList<>();
                    ids.add(bill(DAY, "PAID", ROOM, "k1"));
                    ids.add(bill(DAY, "SETTLING", ROOM2, "k2"));
                    ids.add(bill(DAY.minusDays(1), "PAID", ROOM, "k3"));
                    bills.put(store, ids);
                    return null;
                });
            }
        }
    }

    private long bill(LocalDate day, String status, long roomId, String key) {
        RoomSessionDO s = new RoomSessionDO();
        s.setBusinessDate(day);
        s.setStatus("PAID".equals(status) ? "CLOSED" : "SETTLING");
        s.setGuestCount(2);
        s.setOpenedAtUtc(T0);
        s.setIdempotencyKey(key);
        s.setOrigin("CLOUD");
        s.setStoreId(999L); // 实体上填错门店也不会写进去
        sessionMapper.insert(s);
        RoomOccupancyDO o = new RoomOccupancyDO();
        o.setSessionId(s.getId());
        o.setRoomId(roomId);
        o.setRoomType("KTV_M");
        o.setStartAtUtc(T0);
        occupancyMapper.insert(o);
        BillDO b = new BillDO();
        b.setSessionId(s.getId());
        b.setBusinessDate(day);
        b.setCurrency("CNY");
        b.setStatus(status);
        b.setAmountDue(10000L);
        b.setPaidAmount("PAID".equals(status) ? 10000L : 0L);
        b.setItemSeq(0);
        billMapper.insert(b);
        return b.getId();
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private <R> R in(long tenant, long store, Supplier<R> fn) {
        return TenantUtils.execute(tenant, () -> StoreUtils.execute(store, fn));
    }

    private static List<Long> ids(PageResult<BillQueryService.BillRow> page) {
        return page.getList().stream().map(BillQueryService.BillRow::getId).sorted().toList();
    }

    @Test
    void listsOnlyCurrentStoreBills() {
        PageParam page = new PageParam();
        for (int t = 0; t < 2; t++) {
            long tenant = t == 0 ? T1 : T2;
            for (long store : STORES[t]) {
                List<Long> mine = bills.get(store);
                in(tenant, store, () -> {
                    PageResult<BillQueryService.BillRow> all = billQueryService.page(DAY, null, null, page);
                    assertEquals(2L, all.getTotal(), "门店 " + store);
                    assertEquals(mine.subList(0, 2).stream().sorted().toList(), ids(all));
                    // 状态筛选
                    assertEquals(List.of(mine.get(0)), ids(billQueryService.page(DAY, "PAID", null, page)));
                    assertEquals(List.of(mine.get(1)), ids(billQueryService.page(DAY, "SETTLING", null, page)));
                    // 包房筛选（各店同一包房编号）
                    PageResult<BillQueryService.BillRow> byRoom = billQueryService.page(DAY, null, ROOM2, page);
                    assertEquals(List.of(mine.get(1)), ids(byRoom));
                    assertEquals("V" + ROOM2, byRoom.getList().get(0).getRoomNo());
                    assertEquals("SETTLING", byRoom.getList().get(0).getSessionStatus());
                    assertEquals(0L, billQueryService.page(DAY, null, 999L, page).getTotal(), "没有该包房的会话");
                    // 别的营业日
                    assertEquals(List.of(mine.get(2)), ids(billQueryService.page(DAY.minusDays(1), null, ROOM, page)));
                    // 别的门店 / 品牌的账单编号在本店上下文里不可见
                    for (List<Long> other : bills.values()) {
                        if (other != mine) {
                            other.forEach(id -> assertNull(billMapper.selectById(id)));
                        }
                    }
                    return null;
                });
            }
        }
    }

    @Test
    void pagingAndMissingContext() {
        PageParam page = new PageParam();
        page.setPageSize(1);
        PageResult<BillQueryService.BillRow> p1 = in(T1, 11L, () -> billQueryService.page(DAY, null, null, page));
        assertEquals(2L, p1.getTotal());
        assertEquals(1, p1.getList().size());
        // 只有租户没有门店：门店级表报错（不是查全部门店）
        assertThrows(Exception.class, () -> TenantUtils.execute(T1, () -> billQueryService.page(DAY, null, null, new PageParam())));
    }

}
