package rules

import (
	"encoding/json"
	"fmt"
	"os"
	"sort"
	"sync"
	"time"
)

// TimeBand 时段：从 Start（本地墙钟 HH:MM）开始，到下一个时段开始为止。
type TimeBand struct {
	Code  string `json:"code"`
	Start string `json:"start"`
	min   int    // 距 00:00 的分钟
}

// PriceRow 决策表一行；"*" 为通配，按顺序首条命中（first-hit）。
type PriceRow struct {
	RoomType     string `json:"roomType"`
	DayType      string `json:"dayType"`
	Band         string `json:"band"`
	PricePerHour int64  `json:"pricePerHour"`
	MinCharge    int64  `json:"minCharge"`
}

func (r PriceRow) matches(rt, dt, b string) bool {
	return (r.RoomType == "*" || r.RoomType == rt) && (r.DayType == "*" || r.DayType == dt) && (r.Band == "*" || r.Band == b)
}

// LevelRow 技师等级系数（万分比）。
type LevelRow struct {
	Level          string `json:"level"`
	CoefficientBps int64  `json:"coefficientBps"`
}

// RuleSet 一个规则版本。
type RuleSet struct {
	RuleID             string     `json:"ruleId"`
	Version            int64      `json:"version"`
	EffectiveFromRaw   string     `json:"effectiveFrom"`
	Kind               string     `json:"kind"`
	Currency           string     `json:"currency"`
	BusinessDayCutover string     `json:"businessDayCutover"`
	TimeBands          []TimeBand `json:"timeBands"`
	Calendar           struct {
		WeekendDays    []string `json:"weekendDays"`
		Holidays       []string `json:"holidays"`
		MakeupWorkdays []string `json:"makeupWorkdays"`
	} `json:"calendar"`
	PriceTable  []PriceRow        `json:"priceTable"`
	LevelTable  []LevelRow        `json:"levelTable"`
	Expressions map[string]string `json:"expressions"`
	// MinChargePolicy 转房低消策略：MAX（默认，取各段最大）/ LAST（按最后一段房型）
	MinChargePolicy string `json:"minChargePolicy"`

	effectiveFrom time.Time
	cutoverMin    int
	weekend       map[time.Weekday]bool
	holidays      map[string]bool
	makeup        map[string]bool

	mu       sync.Mutex
	compiled map[string]*compiled
}

// 转房低消策略。
const (
	MinChargeMax  = "MAX"
	MinChargeLast = "LAST"
)

// RuleBook 规则库。
type RuleBook struct {
	sets []*RuleSet
}

// parseHHMM 与 Java LocalTime.parse 一样接受 HH:MM 与 HH:MM:SS
func parseHHMM(s string) (int, error) {
	t, err := time.Parse("15:04", s)
	if err != nil {
		if t, err = time.Parse("15:04:05", s); err != nil {
			return 0, err
		}
		if t.Second() != 0 {
			return 0, fmt.Errorf("time %q must be on a whole minute", s)
		}
	}
	return t.Hour()*60 + t.Minute(), nil
}

var weekdays = map[string]time.Weekday{
	"MON": time.Monday, "TUE": time.Tuesday, "WED": time.Wednesday, "THU": time.Thursday,
	"FRI": time.Friday, "SAT": time.Saturday, "SUN": time.Sunday,
}

// LoadRuleBook 从 JSON 文件加载（共享用例用）。
func LoadRuleBook(path string) (*RuleBook, error) {
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	var doc struct {
		RuleSets []json.RawMessage `json:"ruleSets"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}
	return ParseRuleBook(doc.RuleSets)
}

// ParseRuleBook 由各版本的原文（云端已发布规则的 contentJson）组成规则库；任何一个版本不合法都报错。
func ParseRuleBook(contents []json.RawMessage) (*RuleBook, error) {
	book := &RuleBook{}
	for _, c := range contents {
		rs := &RuleSet{}
		if err := json.Unmarshal(c, rs); err != nil {
			return nil, err
		}
		if err := rs.init(); err != nil {
			return nil, fmt.Errorf("%s v%d: %w", rs.RuleID, rs.Version, err)
		}
		book.sets = append(book.sets, rs)
	}
	return book, nil
}

func (rs *RuleSet) init() error {
	t, err := time.Parse(time.RFC3339, rs.EffectiveFromRaw)
	if err != nil {
		// Java OffsetDateTime.parse 允许省略秒
		if t, err = time.Parse("2006-01-02T15:04Z07:00", rs.EffectiveFromRaw); err != nil {
			return err
		}
	}
	rs.effectiveFrom = t
	if rs.MinChargePolicy == "" {
		rs.MinChargePolicy = MinChargeMax
	}
	if rs.MinChargePolicy != MinChargeMax && rs.MinChargePolicy != MinChargeLast {
		return fmt.Errorf("bad minChargePolicy %s", rs.MinChargePolicy)
	}
	if rs.BusinessDayCutover != "" {
		if rs.cutoverMin, err = parseHHMM(rs.BusinessDayCutover); err != nil {
			return err
		}
		for i := range rs.TimeBands {
			if rs.TimeBands[i].min, err = parseHHMM(rs.TimeBands[i].Start); err != nil {
				return err
			}
		}
		sort.SliceStable(rs.TimeBands, func(i, j int) bool {
			return rs.offsetFromCutover(rs.TimeBands[i].min) < rs.offsetFromCutover(rs.TimeBands[j].min)
		})
		if len(rs.TimeBands) == 0 || rs.TimeBands[0].min != rs.cutoverMin {
			return fmt.Errorf("first time band must start at cutover")
		}
	}
	rs.weekend = map[time.Weekday]bool{}
	for _, d := range rs.Calendar.WeekendDays {
		wd, ok := weekdays[d]
		if !ok {
			return fmt.Errorf("bad weekday %s", d)
		}
		rs.weekend[wd] = true
	}
	rs.holidays = toSet(rs.Calendar.Holidays)
	rs.makeup = toSet(rs.Calendar.MakeupWorkdays)
	rs.compiled = map[string]*compiled{}
	return nil
}

func toSet(xs []string) map[string]bool {
	m := map[string]bool{}
	for _, x := range xs {
		m[x] = true
	}
	return m
}

func (rs *RuleSet) offsetFromCutover(m int) int {
	d := m - rs.cutoverMin
	if d < 0 {
		d += 24 * 60
	}
	return d
}

// expression 懒编译并缓存；不存在返回 nil。
func (rs *RuleSet) expression(name string, vars []varDecl) (*compiled, error) {
	src, ok := rs.Expressions[name]
	if !ok {
		return nil, nil
	}
	rs.mu.Lock()
	defer rs.mu.Unlock()
	if c, ok := rs.compiled[name]; ok {
		return c, nil
	}
	c, err := compileExpr(src, vars)
	if err != nil {
		return nil, err
	}
	rs.compiled[name] = c
	return c, nil
}

// Select 选版本：指定版本则精确匹配；否则取 effectiveFrom <= at 中最晚生效者。
func (b *RuleBook) Select(ruleID, kind string, pinned *int64, at time.Time) (*RuleSet, error) {
	var best *RuleSet
	for _, rs := range b.sets {
		if rs.RuleID != ruleID || rs.Kind != kind {
			continue
		}
		if pinned != nil {
			if rs.Version == *pinned {
				return rs, nil
			}
			continue
		}
		if rs.effectiveFrom.After(at) {
			continue
		}
		if best == nil || rs.effectiveFrom.After(best.effectiveFrom) ||
			(rs.effectiveFrom.Equal(best.effectiveFrom) && rs.Version > best.Version) {
			best = rs
		}
	}
	if best == nil {
		return nil, fail("RULE_NOT_FOUND", "no rule set %s for %s", ruleID, at.Format(time.RFC3339))
	}
	return best, nil
}
