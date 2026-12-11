package cn.iocoder.yudao.module.trade.service.rule;

import cn.iocoder.yudao.framework.rules.PricingEngine;
import cn.iocoder.yudao.module.trade.dal.dataobject.RuleSetDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RuleSetMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 计价引擎缓存（E1）：同一组已发布行复用同一个引擎（不重复解析 JSON、编译 CEL）；
 * 新发布版本 / 换了一组行立即生效；不同品牌的同名规则（行编号不同）互不串用。
 */
class RuleServiceEngineCacheTest {

    private static RuleSetDO row(long id, long version, String coefficient) {
        RuleSetDO r = new RuleSetDO();
        r.setId(id);
        r.setRuleId("clock-x");
        r.setVersion(version);
        r.setContentJson("{\"ruleId\":\"clock-x\",\"version\":" + version + ",\"effectiveFrom\":\"2026-01-0" + version
                + "T00:00:00+08:00\",\"kind\":\"COMMISSION\",\"currency\":\"CNY\",\"levelTable\":[{\"level\":\"JUNIOR\","
                + "\"coefficientBps\":" + coefficient + "}],\"expressions\":{\"commission\":"
                + "\"itemPrice * coefficientBps / 10000\"}}");
        return r;
    }

    @Test
    void cachesBySameRows_andRefreshesOnNewVersion() {
        RuleSetMapper mapper = mock(RuleSetMapper.class);
        List<RuleSetDO> rows = new ArrayList<>(List.of(row(1, 1, "2500")));
        when(mapper.selectPublished("clock-x")).thenAnswer(i -> new ArrayList<>(rows));
        RuleService service = new RuleService();
        ReflectionTestUtils.setField(service, "ruleSetMapper", mapper);

        PricingEngine first = service.engine("clock-x");
        assertSame(first, service.engine("clock-x"), "同一组已发布行应复用引擎");
        verify(mapper, times(2)).selectPublished("clock-x");   // 每次仍查已发布行，新版本立即可见

        rows.add(row(2, 2, "3000"));
        PricingEngine second = service.engine("clock-x");
        assertNotSame(first, second, "新发布版本后应重建引擎");
        assertSame(second, service.engine("clock-x"));

        // 另一个品牌的同名规则：行编号不同，不会拿到别人的引擎
        rows.clear();
        rows.add(row(99, 1, "9000"));
        PricingEngine other = service.engine("clock-x");
        assertNotSame(first, other);
        assertNotSame(second, other);
    }

    @Test
    void cacheIsBounded() {
        RuleSetMapper mapper = mock(RuleSetMapper.class);
        long[] next = {1};
        when(mapper.selectPublished("clock-x")).thenAnswer(i -> List.of(row(next[0]++, 1, "2500")));
        RuleService service = new RuleService();
        ReflectionTestUtils.setField(service, "ruleSetMapper", mapper);
        for (int i = 0; i < RuleService.ENGINE_CACHE_MAX + 10; i++) {
            service.engine("clock-x");
        }
        java.util.Map<?, ?> cache = (java.util.Map<?, ?>) ReflectionTestUtils.getField(service, "engineCache");
        assertNotNull(cache);
        assertTrue(cache.size() <= RuleService.ENGINE_CACHE_MAX);
    }

}
