package cn.iocoder.yudao.module.store.isolation;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmDO;
import cn.iocoder.yudao.module.store.dal.dataobject.RuleConfirmItemDO;
import cn.iocoder.yudao.module.store.dal.mysql.RuleConfirmItemMapper;
import cn.iocoder.yudao.module.store.dal.mysql.RuleConfirmMapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 规则确认记录（租户级表）跨租户交叉测试（H2）：A 品牌的确认记录和快照，B 品牌查不到；
 * 门店确认只在本门店上下文可见（品牌确认所有门店可见）。
 */
@Import(IsolationDbTestConfiguration.class)
class RuleConfirmIsolationTest extends BaseDbUnitTest {

    static final long T1 = 1L;
    static final long T2 = 2L;
    static final long STORE_A = 11L;
    static final long STORE_B = 12L;

    @Resource
    private RuleConfirmMapper ruleConfirmMapper;
    @Resource
    private RuleConfirmItemMapper ruleConfirmItemMapper;

    @AfterEach
    void clearContext() {
        TenantContextHolder.clear();
        StoreContextHolder.clear();
    }

    private Long confirm(long tenant, String level, Long storeId) {
        return TenantUtils.execute(tenant, () -> {
            RuleConfirmDO c = new RuleConfirmDO();
            c.setConfirmLevel(level);
            c.setScopeStoreId(storeId);
            c.setConfirmedAtUtc(LocalDateTime.of(2026, 12, 10, 8, 0));
            c.setRuleCount(1);
            c.setCustomizedCount(0);
            c.setSheetDigest("d" + tenant + level);
            ruleConfirmMapper.insert(c);
            RuleConfirmItemDO it = new RuleConfirmItemDO();
            it.setConfirmId(c.getId());
            it.setSort(1);
            it.setCategory("钟房与技师");
            it.setConfigKey("clock.refund.graceMinutes");
            it.setRuleName("退钟免授权宽限（分钟）");
            it.setValueType("INT");
            it.setEffectiveValue("10");
            it.setSource("PLATFORM");
            ruleConfirmItemMapper.insert(it);
            return c.getId();
        });
    }

    @Test
    void otherBrandCannotSeeConfirms() {
        Long brand1 = confirm(T1, RuleConfirmDO.LEVEL_BRAND, null);
        Long store1 = confirm(T1, RuleConfirmDO.LEVEL_STORE, STORE_A);
        Long brand2 = confirm(T2, RuleConfirmDO.LEVEL_BRAND, null);

        // 租户 2 看不到租户 1 的确认记录和快照
        assertNull(TenantUtils.execute(T2, () -> ruleConfirmMapper.selectById(brand1)));
        assertEquals(List.of(), TenantUtils.execute(T2, () -> ruleConfirmItemMapper.selectListByConfirmId(brand1)));
        assertEquals(List.of(brand2), TenantUtils.execute(T2, () -> ruleConfirmMapper.selectVisibleList(null))
                .stream().map(RuleConfirmDO::getId).toList());
        assertEquals(brand2, TenantUtils.execute(T2, () -> ruleConfirmMapper.selectLatest(RuleConfirmDO.LEVEL_BRAND, null)).getId());
        // 租户 2 即使带上租户 1 的门店编号也看不到它的门店确认
        assertNull(TenantUtils.execute(T2, () -> ruleConfirmMapper.selectLatest(RuleConfirmDO.LEVEL_STORE, STORE_A)));

        // 租户 1：没选门店只看品牌确认；门店 A 看到品牌 + 本店；门店 B 看不到 A 的门店确认
        assertEquals(List.of(brand1), TenantUtils.execute(T1, () -> ruleConfirmMapper.selectVisibleList(null))
                .stream().map(RuleConfirmDO::getId).toList());
        assertEquals(2, TenantUtils.execute(T1, () -> StoreUtils.execute(STORE_A,
                () -> ruleConfirmMapper.selectVisibleList(STORE_A))).size());
        assertEquals(List.of(brand1), TenantUtils.execute(T1, () -> ruleConfirmMapper.selectVisibleList(STORE_B))
                .stream().map(RuleConfirmDO::getId).toList());
        assertEquals(1, TenantUtils.execute(T1, () -> ruleConfirmItemMapper.selectListByConfirmId(store1)).size());

        // 插入时 tenant_id 取自上下文
        assertEquals(T2, TenantUtils.execute(T2, () -> ruleConfirmMapper.selectById(brand2)).getTenantId());
    }

}
