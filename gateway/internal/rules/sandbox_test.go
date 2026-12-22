package rules

import (
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"
)

var testAct = map[string]any{"itemPrice": int64(1), "coefficientBps": int64(1), "requested": false,
	"technicianLevel": "", "itemCode": ""}

func nested(n int) string {
	xs := make([]string, n)
	for i := range xs {
		xs[i] = fmt.Sprint(i)
	}
	l := "[" + strings.Join(xs, ",") + "]"
	return l + ".map(a, " + l + ".map(b, a * b).size()).size()"
}

func code(err error) string {
	var re *RuleError
	if errors.As(err, &re) {
		return re.Code
	}
	return fmt.Sprint(err)
}

// 运行期兜底（cel-go CostLimit）单测：绕过静态规则后确认兜底确实生效。
func TestCostLimitEnforcedWhenStaticGuardBypassed(t *testing.T) {
	c, err := compileExprOpts(nested(400), commissionVars, false)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := c.evalInt(testAct); code(err) != "COST_LIMIT" {
		t.Fatalf("want COST_LIMIT, got %v", err)
	}
}

func TestStaticGuardRejectsNesting(t *testing.T) {
	if _, err := compileExpr(nested(3), commissionVars); code(err) != "TOO_COMPLEX" {
		t.Fatalf("want TOO_COMPLEX, got %v", err)
	}
}

func TestSingleLevelComprehensionAllowed(t *testing.T) {
	c, err := compileExpr("[1,2,3].filter(x, x > 0).size()", commissionVars)
	if err != nil {
		t.Fatal(err)
	}
	if v, err := c.evalInt(testAct); err != nil || v != 3 {
		t.Fatalf("got %v %v", v, err)
	}
}

// 记录 Go time.Date 在夏令时空档的行为与 Java 不同，以及 resolveLocal 的修正。
func TestResolveLocalDSTGapMatchesJava(t *testing.T) {
	loc, _ := time.LoadLocation("America/Los_Angeles")
	naive := time.Date(2026, 3, 8, 2, 30, 0, 0, loc)
	fixed := resolveLocal(newCivilDate(2026, 3, 8), 2*60+30, loc)
	want := time.Date(2026, 3, 8, 10, 30, 0, 0, time.UTC) // Java: 03:30 PDT
	if !fixed.Equal(want) {
		t.Fatalf("resolveLocal = %s, want %s", fixed.UTC(), want)
	}
	if naive.Equal(want) {
		t.Logf("note: time.Date already matches Java on this Go version")
	} else {
		t.Logf("time.Date gap result = %s (%s), Java/resolveLocal = %s", naive.UTC(), naive, want)
	}
	// 重叠：01:30 出现两次，取较早（PDT）
	overlap := resolveLocal(newCivilDate(2026, 11, 1), 90, loc)
	if !overlap.Equal(time.Date(2026, 11, 1, 8, 30, 0, 0, time.UTC)) {
		t.Fatalf("overlap = %s", overlap.UTC())
	}
}
