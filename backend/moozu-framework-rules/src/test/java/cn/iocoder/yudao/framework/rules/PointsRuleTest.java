package cn.iocoder.yudao.framework.rules;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 积分规则（kind = POINTS，仅 Java 云端）：等级系数、生日月加倍、按生效时间选版本、币种校验、负数拒绝、发布校验。 */
class PointsRuleTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode rule(long version, String from, String expr) {
        return MAPPER.readTree("""
                {"ruleId":"pts","version":%d,"effectiveFrom":"%s","kind":"POINTS","currency":"CNY",
                 "levelTable":[{"level":"GOLD","coefficientBps":15000}],
                 "expressions":{"points":"%s"}}
                """.formatted(version, from, expr));
    }

    private static JsonNode input(String level, long amount, long sv, boolean birthday, String at) {
        return MAPPER.readTree("""
                {"ruleId":"pts","paidAt":"%s","currency":"CNY","amount":%d,"svAmount":%d,"memberLevel":"%s","birthdayMonth":%s}
                """.formatted(at, amount, sv, level, birthday));
    }

    static final String EXPR = "cashAmount / 100 * coefficientBps / 10000 * (birthdayMonth ? 2 : 1)";

    @Test
    void levelCoefficientAndBirthday() {
        PricingEngine engine = new PricingEngine(RuleBook.of(List.of(rule(1, "2026-01-01T00:00:00Z", EXPR))));
        // 普通等级不在表里：系数 10000；储值部分不计积分
        Map<String, Object> out = engine.points(input("", 25_000, 5_000, false, "2026-12-10T12:00:00Z"));
        assertEquals(200L, out.get("points"));
        assertEquals(10000L, out.get("coefficientBps"));
        assertEquals(1L, out.get("ruleVersion"));
        assertEquals(300L, engine.points(input("GOLD", 20_000, 0, false, "2026-12-10T12:00:00Z")).get("points"));
        assertEquals(600L, engine.points(input("GOLD", 20_000, 0, true, "2026-12-10T12:00:00Z")).get("points"));
    }

    @Test
    void versionByPaidAt() {
        PricingEngine engine = new PricingEngine(RuleBook.of(List.of(
                rule(1, "2026-01-01T00:00:00Z", "amount / 100"),
                rule(2, "2026-12-01T00:00:00Z", "amount / 50"))));
        assertEquals(100L, engine.points(input("", 10_000, 0, false, "2026-11-30T00:00:00Z")).get("points"));
        assertEquals(200L, engine.points(input("", 10_000, 0, false, "2026-12-02T00:00:00Z")).get("points"));
    }

    @Test
    void rejectsBadInputAndNegative() {
        PricingEngine engine = new PricingEngine(RuleBook.of(List.of(rule(1, "2026-01-01T00:00:00Z", "0 - amount"))));
        RuleException e = assertThrows(RuleException.class,
                () -> engine.points(input("", 100, 0, false, "2026-12-10T00:00:00Z")));
        assertEquals("INVALID_RESULT", e.code());
        assertThrows(RuleException.class, () -> engine.points(input("", 100, 200, false, "2026-12-10T00:00:00Z")));
        JsonNode usd = MAPPER.readTree("""
                {"ruleId":"pts","paidAt":"2026-12-10T00:00:00Z","currency":"USD","amount":1,"svAmount":0}""");
        assertEquals("CURRENCY_MISMATCH", assertThrows(RuleException.class, () -> engine.points(usd)).code());
    }

    @Test
    void publishValidatesExpressionAgainstPointsVars() {
        assertEquals("POINTS", RuleBook.validateForPublish(rule(1, "2026-01-01T00:00:00Z", EXPR)).kind);
        // 计价变量在积分规则里不可用
        assertThrows(RuleException.class,
                () -> RuleBook.validateForPublish(rule(1, "2026-01-01T00:00:00Z", "roomFee / 100")));
    }

}
