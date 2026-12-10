package cn.iocoder.yudao.framework.rules;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 转房低消策略 minChargePolicy：缺省 MAX、LAST 按最后一段、非法值发布时拒绝。计算结果另见共享用例 R32–R35。 */
class MinChargePolicyTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode rule(String policyField) {
        return MAPPER.readTree("""
                {"ruleId":"x","version":1,"effectiveFrom":"2026-01-01T00:00:00+08:00","kind":"ROOM_PRICING",
                 "currency":"CNY",%s"businessDayCutover":"06:00","timeBands":[{"code":"DAY","start":"06:00"}],
                 "priceTable":[{"roomType":"SMALL","dayType":"*","band":"*","pricePerHour":6000,"minCharge":10000},
                               {"roomType":"LARGE","dayType":"*","band":"*","pricePerHour":6000,"minCharge":30000}]}
                """.formatted(policyField));
    }

    private static JsonNode transferInput() {
        return MAPPER.readTree("""
                {"ruleId":"x","timezone":"Asia/Shanghai","currency":"CNY","goodsAmount":0,
                 "segments":[{"roomType":"LARGE","start":"2026-03-02T02:00:00Z","end":"2026-03-02T03:00:00Z"},
                             {"roomType":"SMALL","start":"2026-03-02T03:00:00Z","end":"2026-03-02T04:00:00Z"}]}
                """);
    }

    @Test
    void defaultIsMax() {
        assertEquals(RuleBook.MIN_CHARGE_MAX, RuleBook.validateForPublish(rule("")).minChargePolicy);
        Map<String, Object> out = new PricingEngine(RuleBook.of(List.of(rule("")))).priceRoom(transferInput());
        assertEquals(30000L, out.get("minCharge"));
        assertEquals(18000L, out.get("minChargeTopUp"));
    }

    @Test
    void lastUsesLastSegment() {
        JsonNode r = rule("\"minChargePolicy\":\"LAST\",");
        Map<String, Object> out = new PricingEngine(RuleBook.of(List.of(r))).priceRoom(transferInput());
        assertEquals(10000L, out.get("minCharge"));
        assertEquals(0L, out.get("minChargeTopUp"));
        assertEquals(12000L, out.get("total"));
    }

    @Test
    void unknownPolicyRejectedOnPublish() {
        RuleException e = assertThrows(RuleException.class,
                () -> RuleBook.validateForPublish(rule("\"minChargePolicy\":\"FIRST\",")));
        assertEquals("INVALID_RULE", e.code());
    }
}
