package rules

import (
	"time"
	_ "time/tzdata" // 内嵌 IANA 时区库：网关不依赖操作系统 zoneinfo，版本随二进制固定
)

// ---------------------------------------------------------------- 输入输出

type Member struct {
	IsMember bool   `json:"isMember"`
	Level    string `json:"level"`
}

type SegmentInput struct {
	RoomType string `json:"roomType"`
	Start    string `json:"start"`
	End      string `json:"end"`
}

type RoomInput struct {
	RuleID      string         `json:"ruleId"`
	RuleVersion *int64         `json:"ruleVersion"`
	Timezone    string         `json:"timezone"`
	Currency    string         `json:"currency"`
	Segments    []SegmentInput `json:"segments"`
	GoodsAmount int64          `json:"goodsAmount"`
	Member      *Member        `json:"member"`
}

type RoomLine struct {
	RoomType       string `json:"roomType"`
	BusinessDate   string `json:"businessDate"`
	DayType        string `json:"dayType"`
	Band           string `json:"band"`
	Start          string `json:"start"`
	End            string `json:"end"`
	Minutes        int64  `json:"minutes"`
	ChargedMinutes int64  `json:"chargedMinutes"`
	PricePerHour   int64  `json:"pricePerHour"`
	Amount         int64  `json:"amount"`

	minCharge int64
	segIndex  int
}

type RoomResult struct {
	RuleID         string     `json:"ruleId"`
	RuleVersion    int64      `json:"ruleVersion"`
	Currency       string     `json:"currency"`
	Lines          []RoomLine `json:"lines"`
	TotalMinutes   int64      `json:"totalMinutes"`
	FreeMinutes    int64      `json:"freeMinutes"`
	RoomFee        int64      `json:"roomFee"`
	GoodsAmount    int64      `json:"goodsAmount"`
	Subtotal       int64      `json:"subtotal"`
	DiscountBps    int64      `json:"discountBps"`
	DiscountAmount int64      `json:"discountAmount"`
	MinCharge      int64      `json:"minCharge"`
	MinChargeTopUp int64      `json:"minChargeTopUp"`
	Total          int64      `json:"total"`
}

type CommissionInput struct {
	RuleID          string `json:"ruleId"`
	RuleVersion     *int64 `json:"ruleVersion"`
	ServiceAt       string `json:"serviceAt"`
	Currency        string `json:"currency"`
	TechnicianLevel string `json:"technicianLevel"`
	ItemCode        string `json:"itemCode"`
	ItemPrice       int64  `json:"itemPrice"`
	Requested       bool   `json:"requested"`
}

type CommissionResult struct {
	RuleID          string `json:"ruleId"`
	RuleVersion     int64  `json:"ruleVersion"`
	Currency        string `json:"currency"`
	TechnicianLevel string `json:"technicianLevel"`
	CoefficientBps  int64  `json:"coefficientBps"`
	ItemPrice       int64  `json:"itemPrice"`
	Requested       bool   `json:"requested"`
	Commission      int64  `json:"commission"`
}

// Engine 计价引擎。算法与 Java PricingEngine 逐步对应。
type Engine struct {
	Book *RuleBook
}

type segment struct {
	roomType   string
	start, end time.Time
}

func parseInstant(s string) (time.Time, error) {
	t, err := time.Parse(time.RFC3339, s)
	if err != nil {
		return time.Time{}, fail("INVALID_INPUT", "bad timestamp %q", s)
	}
	return t.UTC(), nil
}

// ---------------------------------------------------------------- 房费

func (e *Engine) PriceRoom(in RoomInput) (*RoomResult, error) {
	// 1. 输入校验
	// 坑：time.LoadLocation("") 返回 UTC、"Local" 返回本机时区，不会报错；Java ZoneId.of("") 会抛异常。必须显式拒绝。
	if in.Timezone == "" || in.Timezone == "Local" {
		return nil, fail("INVALID_INPUT", "bad timezone")
	}
	loc, err := time.LoadLocation(in.Timezone)
	if err != nil {
		return nil, fail("INVALID_INPUT", "bad timezone")
	}
	var segs []segment
	for _, s := range in.Segments {
		st, err := parseInstant(s.Start)
		if err != nil {
			return nil, err
		}
		en, err := parseInstant(s.End)
		if err != nil {
			return nil, err
		}
		if en.Before(st) {
			return nil, fail("INVALID_INPUT", "segment end before start")
		}
		if len(segs) > 0 && st.Before(segs[len(segs)-1].end) {
			return nil, fail("INVALID_INPUT", "segments overlap or not sorted")
		}
		if s.RoomType == "" {
			return nil, fail("INVALID_INPUT", "missing field roomType")
		}
		segs = append(segs, segment{s.RoomType, st, en})
	}
	if len(segs) == 0 {
		return nil, fail("INVALID_INPUT", "no segments")
	}
	if in.GoodsAmount < 0 {
		return nil, fail("INVALID_INPUT", "negative goodsAmount")
	}
	isMember, memberLevel := false, ""
	if in.Member != nil {
		isMember, memberLevel = in.Member.IsMember, in.Member.Level
	}
	if in.RuleID == "" {
		return nil, fail("INVALID_INPUT", "missing field ruleId")
	}

	// 2. 选版本（按开台时间）
	rs, err := e.Book.Select(in.RuleID, "ROOM_PRICING", in.RuleVersion, segs[0].start)
	if err != nil {
		return nil, err
	}
	// 3. 币种
	if in.Currency == "" {
		return nil, fail("INVALID_INPUT", "missing field currency")
	}
	if rs.Currency != in.Currency {
		return nil, fail("CURRENCY_MISMATCH", "%s vs %s", rs.Currency, in.Currency)
	}

	// 4. 分段
	lines := []RoomLine{} // 坑：nil 切片序列化成 null，空明细必须是 []
	for si, seg := range segs {
		cur := seg.start.Truncate(time.Minute)
		end := seg.end.Truncate(time.Minute)
		for cur.Before(end) {
			bd := businessDate(rs, loc, cur)
			bounds := bandBounds(rs, loc, bd)
			idx := -1
			for i := range rs.TimeBands {
				if !cur.Before(bounds[i]) && cur.Before(bounds[i+1]) {
					idx = i
					break
				}
			}
			if idx < 0 {
				return nil, fail("INVALID_INPUT", "cannot locate time band for %s", cur)
			}
			next := end
			if bounds[idx+1].Before(end) {
				next = bounds[idx+1]
			}
			dt := dayType(rs, bd)
			band := rs.TimeBands[idx].Code
			var row *PriceRow
			for i := range rs.PriceTable {
				if rs.PriceTable[i].matches(seg.roomType, dt, band) {
					row = &rs.PriceTable[i]
					break
				}
			}
			if row == nil {
				return nil, fail("NO_MATCHING_ROW", "%s/%s/%s", seg.roomType, dt, band)
			}
			mins := (next.Unix() - cur.Unix()) / 60
			lines = append(lines, RoomLine{
				RoomType: seg.roomType, BusinessDate: bd.String(), DayType: dt, Band: band,
				Start: cur.UTC().Format(time.RFC3339), End: next.UTC().Format(time.RFC3339),
				Minutes: mins, ChargedMinutes: mins, PricePerHour: row.PricePerHour, minCharge: row.MinCharge,
				segIndex: si,
			})
			cur = next
		}
	}

	// 5. 赠送时长（CEL），从时间轴尾部扣减
	var totalMinutes, grossFee int64
	for _, l := range lines {
		if totalMinutes, err = addExact(totalMinutes, l.Minutes); err != nil {
			return nil, err
		}
		a, err := mulDivHalfUp(l.PricePerHour, l.Minutes, 60)
		if err != nil {
			return nil, err
		}
		if grossFee, err = addExact(grossFee, a); err != nil {
			return nil, err
		}
	}
	act := map[string]any{
		"totalMinutes": totalMinutes, "isMember": isMember, "memberLevel": memberLevel,
		"goodsAmount": in.GoodsAmount, "roomFee": grossFee,
	}
	var free int64
	freeExpr, err := rs.expression("freeMinutes", roomVars)
	if err != nil {
		return nil, err
	}
	if freeExpr != nil {
		if free, err = freeExpr.evalInt(act); err != nil {
			return nil, err
		}
		if free < 0 {
			return nil, fail("INVALID_RESULT", "freeMinutes < 0")
		}
		free = min(free, totalMinutes)
	}
	remaining := free
	for i := len(lines) - 1; i >= 0 && remaining > 0; i-- {
		take := min(remaining, lines[i].Minutes)
		lines[i].ChargedMinutes = lines[i].Minutes - take
		remaining -= take
	}

	// 6. 金额
	// 低消：MAX 取各段（时长 > 0）命中行的最大值；LAST 只看最后一个有时长的段（转房后的房型），
	// 该段内跨时段时取其中最大值
	lastSeg := -1
	for i := range lines {
		if lines[i].Minutes > 0 {
			lastSeg = max(lastSeg, lines[i].segIndex)
		}
	}
	lastOnly := rs.MinChargePolicy == MinChargeLast
	var roomFee, minCharge int64
	for i := range lines {
		if lines[i].Amount, err = mulDivHalfUp(lines[i].PricePerHour, lines[i].ChargedMinutes, 60); err != nil {
			return nil, err
		}
		if roomFee, err = addExact(roomFee, lines[i].Amount); err != nil {
			return nil, err
		}
		if lines[i].Minutes > 0 && (!lastOnly || lines[i].segIndex == lastSeg) {
			minCharge = max(minCharge, lines[i].minCharge)
		}
	}
	subtotal, err := addExact(roomFee, in.GoodsAmount)
	if err != nil {
		return nil, err
	}
	act["roomFee"] = roomFee
	bps := int64(10000)
	discExpr, err := rs.expression("discountBps", roomVars)
	if err != nil {
		return nil, err
	}
	if discExpr != nil {
		if bps, err = discExpr.evalInt(act); err != nil {
			return nil, err
		}
		if bps < 0 || bps > 10000 {
			return nil, fail("INVALID_RESULT", "discountBps out of range")
		}
	}
	discounted, err := mulDivHalfUp(subtotal, bps, 10000)
	if err != nil {
		return nil, err
	}
	discountAmount, err := subExact(subtotal, discounted)
	if err != nil {
		return nil, err
	}
	var topUp int64
	if discounted < minCharge { // 低消不打折：与折后金额比较
		topUp = minCharge - discounted
	}
	total, err := addExact(discounted, topUp)
	if err != nil {
		return nil, err
	}
	return &RoomResult{
		RuleID: rs.RuleID, RuleVersion: rs.Version, Currency: rs.Currency, Lines: lines,
		TotalMinutes: totalMinutes, FreeMinutes: free, RoomFee: roomFee, GoodsAmount: in.GoodsAmount,
		Subtotal: subtotal, DiscountBps: bps, DiscountAmount: discountAmount, MinCharge: minCharge,
		MinChargeTopUp: topUp, Total: total,
	}, nil
}

func dayStart(rs *RuleSet, loc *time.Location, bd civilDate) time.Time {
	return resolveLocal(bd, rs.cutoverMin, loc)
}

// businessDate 营业日 bd 满足 dayStart(bd) <= t < dayStart(bd+1)。
func businessDate(rs *RuleSet, loc *time.Location, t time.Time) civilDate {
	d := localDateOf(t, loc)
	if t.Before(dayStart(rs, loc, d)) {
		d = d.addDays(-1)
	}
	return d
}

// bandBounds 营业日内各时段起点 + 下一营业日起点。
func bandBounds(rs *RuleSet, loc *time.Location, bd civilDate) []time.Time {
	out := make([]time.Time, 0, len(rs.TimeBands)+1)
	for _, b := range rs.TimeBands {
		d := bd
		if b.min < rs.cutoverMin {
			d = bd.addDays(1)
		}
		out = append(out, resolveLocal(d, b.min, loc))
	}
	return append(out, dayStart(rs, loc, bd.addDays(1)))
}

func dayType(rs *RuleSet, bd civilDate) string {
	s := bd.String()
	switch {
	case rs.holidays[s]:
		return "HOLIDAY"
	case rs.makeup[s]:
		return "WEEKDAY"
	case rs.weekend[bd.weekday()]:
		return "WEEKEND"
	default:
		return "WEEKDAY"
	}
}

// ---------------------------------------------------------------- 提成

func (e *Engine) Commission(in CommissionInput) (*CommissionResult, error) {
	at, err := parseInstant(in.ServiceAt)
	if err != nil {
		return nil, err
	}
	if in.ItemPrice < 0 {
		return nil, fail("INVALID_INPUT", "negative itemPrice")
	}
	if in.TechnicianLevel == "" || in.RuleID == "" {
		return nil, fail("INVALID_INPUT", "missing field")
	}
	rs, err := e.Book.Select(in.RuleID, "COMMISSION", in.RuleVersion, at)
	if err != nil {
		return nil, err
	}
	if in.Currency == "" {
		return nil, fail("INVALID_INPUT", "missing field currency")
	}
	if rs.Currency != in.Currency {
		return nil, fail("CURRENCY_MISMATCH", "%s vs %s", rs.Currency, in.Currency)
	}
	var row *LevelRow
	for i := range rs.LevelTable {
		if rs.LevelTable[i].Level == in.TechnicianLevel {
			row = &rs.LevelTable[i]
			break
		}
	}
	if row == nil {
		return nil, fail("NO_MATCHING_ROW", "level %s", in.TechnicianLevel)
	}
	expr, err := rs.expression("commission", commissionVars)
	if err != nil {
		return nil, err
	}
	if expr == nil {
		return nil, fail("COMPILE_ERROR", "missing commission expression")
	}
	c, err := expr.evalInt(map[string]any{
		"itemPrice": in.ItemPrice, "coefficientBps": row.CoefficientBps, "requested": in.Requested,
		"technicianLevel": in.TechnicianLevel, "itemCode": in.ItemCode,
	})
	if err != nil {
		return nil, err
	}
	if c < 0 {
		return nil, fail("INVALID_RESULT", "commission < 0")
	}
	return &CommissionResult{
		RuleID: rs.RuleID, RuleVersion: rs.Version, Currency: rs.Currency, TechnicianLevel: in.TechnicianLevel,
		CoefficientBps: row.CoefficientBps, ItemPrice: in.ItemPrice, Requested: in.Requested, Commission: c,
	}, nil
}
