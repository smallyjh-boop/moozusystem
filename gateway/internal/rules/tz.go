package rules

import "time"

// civilDate 是"日历日期"，用 UTC 零点的 time.Time 表示，只用其年月日。
type civilDate struct{ t time.Time }

func newCivilDate(y int, m time.Month, d int) civilDate {
	return civilDate{time.Date(y, m, d, 0, 0, 0, 0, time.UTC)}
}

func (d civilDate) addDays(n int) civilDate { return civilDate{d.t.AddDate(0, 0, n)} }
func (d civilDate) String() string          { return d.t.Format("2006-01-02") }
func (d civilDate) weekday() time.Weekday   { return d.t.Weekday() }

func localDateOf(t time.Time, loc *time.Location) civilDate {
	y, m, d := t.In(loc).Date()
	return newCivilDate(y, m, d)
}

func offsetAt(t time.Time, loc *time.Location) int {
	_, off := t.In(loc).Zone()
	return off
}

// resolveLocal 把"日期 + 本地墙钟分钟数"转成瞬时，语义与 Java ZonedDateTime.of(...) 完全一致：
//   - 正常时刻：唯一解；
//   - 夏令时重叠（墙钟出现两次）：取较早的瞬时（较早偏移）；
//   - 夏令时空档（墙钟不存在）：按空档前的偏移换算，即顺延空档长度。
//
// 坑：Go 的 time.Date 在空档里"不保证选哪个偏移"，实测 America/Los_Angeles 2026-03-08 02:30
// 会得到 01:30 PST（往回拨），而 Java 得到 03:30 PDT（往后顺延）。直接用 time.Date 两边结果就不一致。
func resolveLocal(d civilDate, minuteOfDay int, loc *time.Location) time.Time {
	y, m, day := d.t.Date()
	hh, mm := minuteOfDay/60, minuteOfDay%60
	naive := time.Date(y, m, day, hh, mm, 0, 0, time.UTC) // 墙钟当作 UTC
	g := time.Date(y, m, day, hh, mm, 0, 0, loc)

	// 候选偏移：Go 给出的结果所在区间，以及前后相邻区间
	offs := []int{offsetAt(g, loc)}
	start, end := g.ZoneBounds()
	var transitions []time.Time
	if !start.IsZero() {
		offs = append(offs, offsetAt(start.Add(-time.Second), loc))
		transitions = append(transitions, start)
	}
	if !end.IsZero() {
		offs = append(offs, offsetAt(end, loc))
		transitions = append(transitions, end)
	}
	var best time.Time
	found := false
	for _, off := range offs {
		c := naive.Add(-time.Duration(off) * time.Second)
		lc := c.In(loc)
		if lc.Year() == y && lc.Month() == m && lc.Day() == day && lc.Hour() == hh && lc.Minute() == mm {
			if !found || c.Before(best) {
				best, found = c, true
			}
		}
	}
	if found {
		return best
	}
	// 空档：找到偏移变大的那个切换点，用切换前的偏移换算
	for _, tr := range transitions {
		prev := offsetAt(tr.Add(-time.Second), loc)
		next := offsetAt(tr, loc)
		if next > prev {
			c := naive.Add(-time.Duration(prev) * time.Second)
			if !c.Before(tr) && naive.Add(-time.Duration(next)*time.Second).Before(tr) {
				return c
			}
		}
	}
	return g // 理论上不会走到
}
