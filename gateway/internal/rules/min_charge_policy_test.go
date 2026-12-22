package rules

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// 低消策略字段校验：缺省为 MAX；只接受 MAX / LAST（与 Java RuleBook 一致）。
func TestMinChargePolicyValidation(t *testing.T) {
	tmpl := `{"ruleSets":[{"ruleId":"x","version":1,"effectiveFrom":"2026-01-01T00:00:00+08:00","kind":"ROOM_PRICING",
"currency":"CNY",%s"businessDayCutover":"06:00","timeBands":[{"code":"DAY","start":"06:00"}],
"priceTable":[{"roomType":"*","dayType":"*","band":"*","pricePerHour":100,"minCharge":0}]}]}`
	load := func(field string) (*RuleBook, error) {
		p := filepath.Join(t.TempDir(), "r.json")
		if err := os.WriteFile(p, []byte(strings.Replace(tmpl, "%s", field, 1)), 0o600); err != nil {
			t.Fatal(err)
		}
		return LoadRuleBook(p)
	}
	book, err := load("")
	if err != nil || book.sets[0].MinChargePolicy != MinChargeMax {
		t.Fatalf("default should be MAX: %v", err)
	}
	if book, err = load(`"minChargePolicy":"LAST",`); err != nil || book.sets[0].MinChargePolicy != MinChargeLast {
		t.Fatalf("LAST should load: %v", err)
	}
	if _, err = load(`"minChargePolicy":"FIRST",`); err == nil {
		t.Fatal("unknown policy must be rejected")
	}
}
