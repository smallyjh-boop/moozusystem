package cn.iocoder.yudao.framework.rules;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.StringJoiner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 运行期兜底（cel-java 迭代预算）单测：绕过静态规则后确认兜底确实生效。 */
class SandboxLimitsTest {

    private static Map<String, Object> act() {
        Map<String, Object> m = new HashMap<>();
        m.put("itemPrice", 1L);
        m.put("coefficientBps", 1L);
        m.put("requested", false);
        m.put("technicianLevel", "");
        m.put("itemCode", "");
        return m;
    }

    private static String nested(int n) {
        StringJoiner j = new StringJoiner(",", "[", "]");
        for (int i = 0; i < n; i++) {
            j.add(String.valueOf(i));
        }
        String l = j.toString();
        return l + ".map(a, " + l + ".map(b, a * b).size()).size()";
    }

    @Test
    void iterationBudgetIsEnforcedWhenStaticGuardBypassed() {
        RuleException e = assertThrows(RuleException.class,
                () -> CelSandbox.compile(nested(40), CelSandbox.COMMISSION_VARS, false).evalInt(act()));
        assertEquals("COST_LIMIT", e.code());
    }

    @Test
    void staticGuardRejectsNesting() {
        RuleException e = assertThrows(RuleException.class,
                () -> CelSandbox.compile(nested(3), CelSandbox.COMMISSION_VARS));
        assertEquals("TOO_COMPLEX", e.code());
    }

    @Test
    void singleLevelComprehensionAllowed() {
        assertEquals(3L, CelSandbox.compile("[1,2,3].filter(x, x > 0).size()", CelSandbox.COMMISSION_VARS)
                .evalInt(act()));
    }
}
