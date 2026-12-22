package rules

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

// 读取共享用例 cases/cases.json 逐条断言。唯一权威副本在
// backend/moozu-framework-rules/src/test/resources/rules-poc（Java 正式实现读同一份）。

type sharedCase struct {
	ID          string          `json:"id"`
	Kind        string          `json:"kind"`
	Description string          `json:"description"`
	RulesFile   string          `json:"rulesFile"`
	Input       json.RawMessage `json:"input"`
	Expected    json.RawMessage `json:"expected"`
}

func pocRoot() string {
	if r := os.Getenv("RULES_POC_ROOT"); r != "" {
		return r
	}
	// gateway/internal/rules -> 仓库根 -> 后端规则模块的共享用例
	return filepath.Join("..", "..", "..", "backend", "moozu-framework-rules", "src", "test", "resources", "rules-poc")
}

// decodeGeneric 用 UseNumber 解码：避免大整数（如 9e18）经 float64 丢精度（坑）。
func decodeGeneric(t *testing.T, raw []byte) any {
	t.Helper()
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	var v any
	if err := dec.Decode(&v); err != nil {
		t.Fatalf("decode: %v", err)
	}
	return v
}

func TestSharedCases(t *testing.T) {
	root := pocRoot()
	raw, err := os.ReadFile(filepath.Join(root, "cases", "cases.json"))
	if err != nil {
		t.Fatal(err)
	}
	var doc struct {
		Cases []sharedCase `json:"cases"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	if len(doc.Cases) < 25 {
		t.Fatalf("need >= 25 shared cases, got %d", len(doc.Cases))
	}
	engines := map[string]*Engine{}
	for _, c := range doc.Cases {
		t.Run(c.ID, func(t *testing.T) {
			rf := c.RulesFile
			if rf == "" {
				rf = "rules.json"
			}
			eng, ok := engines[rf]
			if !ok {
				book, err := LoadRuleBook(filepath.Join(root, "rules", rf))
				if err != nil {
					t.Fatal(err)
				}
				eng = &Engine{Book: book}
				engines[rf] = eng
			}
			var out any
			var runErr error
			switch c.Kind {
			case "ROOM":
				var in RoomInput
				if err := json.Unmarshal(c.Input, &in); err != nil {
					t.Fatal(err)
				}
				out, runErr = eng.PriceRoom(in)
			case "COMMISSION":
				var in CommissionInput
				if err := json.Unmarshal(c.Input, &in); err != nil {
					t.Fatal(err)
				}
				out, runErr = eng.Commission(in)
			default:
				t.Fatalf("unknown kind %s", c.Kind)
			}
			if runErr != nil {
				var re *RuleError
				if !errors.As(runErr, &re) {
					t.Fatalf("non-rule error: %v", runErr)
				}
				out = map[string]string{"error": re.Code}
			}
			actualRaw, err := json.Marshal(out)
			if err != nil {
				t.Fatal(err)
			}
			want := decodeGeneric(t, c.Expected)
			got := decodeGeneric(t, actualRaw)
			if !reflect.DeepEqual(want, got) {
				t.Errorf("%s %s\n  expected=%s\n  actual  =%s", c.ID, c.Description, c.Expected, actualRaw)
			} else if runErr != nil {
				t.Logf("%s -> %v", c.ID, runErr)
			}
		})
	}
}
