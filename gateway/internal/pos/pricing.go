package pos

// 断网计价：与云端 BillService.startSettle 同一口径——占用段（转房 / 并房各成一段）+ 商品金额 + 会员身份 → 已发布的正式规则
// （internal/rules，与 Java moozu-framework-rules 跑同一份共享用例）→ 每段房费、折扣、低消补足。
// 门店没绑定规则时按云端配置的每小时单价（云端也是这么算的）。两者都没同步到则报错，不拿占位价收钱；
// 只有配置 pricing.allowPlaceholder=true（演练 / 旧配置）才用网关本地配置的每小时单价，并标记 estimated。

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/rules"
)

const (
	// pricingStaleAfter 规则多久没同步就提示应收可能不准（价格可能已调整）
	pricingStaleAfter = 24 * time.Hour
	// mirrorGapLimit 断网前最后一次通信与最后一次会话镜像的间隔超过它：云端后来的点单 / 收款可能没同步到
	mirrorGapLimit = 2 * time.Minute
)

type segmentRow struct {
	RoomType string
	StartUs  int64
	EndUs    int64 // 未结束 = 计价时刻
	Group    int64 // 0 = 主会话；其它 = 并入的云端会话编号
}

type feeLine struct {
	Name   string
	Amount int64
}

// priced 计价结果：应收 = 明细合计 + 房费 − 折扣 + 低消补足
type priced struct {
	Lines    []feeLine
	RoomFee  int64
	Items    int64
	Discount int64
	TopUp    int64
	Reasons  []string // 非空 = 估算
}

func (r *priced) due() int64 { return r.Items + r.RoomFee - r.Discount + r.TopUp }

type pricer struct {
	key         string
	cfg         snapPricing
	engine      *rules.Engine
	placeholder bool
}

// pricer 当前可用的计价配置（按内容缓存已编译的规则）
func (p *POS) pricer(q queryer) (*pricer, error) {
	var raw string
	if q.QueryRow(`SELECT payload FROM catalog WHERE kind=?`, catalogPricing).Scan(&raw) != nil {
		if p.opts.AllowPlaceholder {
			return &pricer{cfg: snapPricing{Mode: "HOURLY", DefaultPerHour: p.opts.DefaultPerHour, PerHour: p.opts.PerHour},
				placeholder: true}, nil
		}
		return nil, perr(503, "网关还没有从云端同步到本店的计价规则，断网时不能计算房费；请恢复网络后结账（或由店长人工处理）")
	}
	if p.priceCache != nil && p.priceCache.key == raw {
		return p.priceCache, nil
	}
	c := &pricer{key: raw}
	if err := json.Unmarshal([]byte(raw), &c.cfg); err != nil {
		return nil, perr(503, "本地计价配置损坏，断网时不能计算房费：%v", err)
	}
	switch c.cfg.Mode {
	case "HOURLY":
	case "RULE":
		var sets []json.RawMessage
		for _, s := range c.cfg.RuleSets {
			sets = append(sets, json.RawMessage(s))
		}
		if len(sets) == 0 {
			return nil, perr(503, "门店绑定的计价规则 %s 没有已发布版本，断网时不能计算房费", c.cfg.RuleID)
		}
		book, err := rules.ParseRuleBook(sets)
		if err != nil {
			return nil, perr(503, "网关不能识别门店的计价规则 %s（可能需要升级网关），断网时不能计算房费：%v", c.cfg.RuleID, err)
		}
		c.engine = &rules.Engine{Book: book}
	default:
		return nil, perr(503, "网关不认识计价方式 %q（可能需要升级网关），断网时不能计算房费", c.cfg.Mode)
	}
	p.priceCache = c
	return c, nil
}

// priceSession 按时刻 atMs 计价（不落库）。房费算不了时返回错误，不给出金额
func (p *POS) priceSession(q dbq, ref string, atMs int64) (*priced, error) {
	s, err := loadSession(q, ref)
	if err != nil {
		return nil, err
	}
	pr, err := p.pricer(q)
	if err != nil {
		return nil, err
	}
	segs, err := loadSegments(q, s, atMs*1000)
	if err != nil {
		return nil, err
	}
	out := &priced{}
	var goods int64
	if err := q.QueryRow(`SELECT COALESCE(SUM(amount),0), COALESCE(SUM(CASE WHEN COALESCE(base_type, item_type) IN ('PRODUCT','SERVICE')
		THEN amount ELSE 0 END),0) FROM items WHERE session_ref=?`, ref).Scan(&out.Items, &goods); err != nil {
		return nil, err
	}
	var memberID sql.NullInt64
	member := rules.Member{}
	if err := q.QueryRow(`SELECT member_id, member_ok, member_level FROM sessions WHERE ref=?`, ref).
		Scan(&memberID, &member.IsMember, &member.Level); err != nil {
		return nil, err
	}
	if pr.engine != nil {
		in := rules.RoomInput{RuleID: pr.cfg.RuleID, Timezone: pr.cfg.Timezone, Currency: pr.cfg.Currency,
			GoodsAmount: max(0, goods), Member: &member}
		for _, g := range segs {
			in.Segments = append(in.Segments, rules.SegmentInput{RoomType: g.RoomType, Start: rfc3339(g.StartUs), End: rfc3339(g.EndUs),
				Group: strconv.FormatInt(g.Group, 10)})
		}
		r, err := pr.engine.PriceRoom(in)
		if err != nil {
			var re *rules.RuleError
			if errors.As(err, &re) {
				return nil, perr(409, "计价失败（%s）：%s", re.Code, re.Msg)
			}
			return nil, err
		}
		for _, l := range r.Lines {
			out.Lines = append(out.Lines, feeLine{fmt.Sprintf("房费 %s %s/%s %d 分钟（计费 %d）", l.RoomType, l.DayType, l.Band,
				l.Minutes, l.ChargedMinutes), l.Amount})
		}
		out.RoomFee, out.Discount, out.TopUp = r.RoomFee, r.DiscountAmount, r.MinChargeTopUp
	} else {
		for _, g := range segs {
			perHour, ok := pr.cfg.PerHour[g.RoomType]
			if !ok {
				perHour = pr.cfg.DefaultPerHour
			}
			minutes := clock.RoomMinutes(g.StartUs, g.EndUs)
			fee := clock.RoomFee(perHour, minutes)
			out.Lines = append(out.Lines, feeLine{fmt.Sprintf("房费（%s，%d 分钟）", g.RoomType, minutes), fee})
			out.RoomFee += fee
		}
	}
	out.Reasons = p.uncertainty(q, s, pr, memberID.Valid)
	return out, nil
}

// uncertainty 网关算不准的情况：如实告诉收银员，不假装准确
func (p *POS) uncertainty(q queryer, s *sessionRow, pr *pricer, hasMember bool) []string {
	var out []string
	if pr.placeholder {
		out = append(out, "没有同步到门店计价规则，按网关本地配置的每小时单价估算")
	} else if age, ok := p.catalogAge(q, catalogPricing); ok && age > pricingStaleAfter {
		out = append(out, fmt.Sprintf("计价规则最后同步于 %d 小时前，期间云端调价不会反映", int(age.Hours())))
	}
	if !p.clock.Anchored() {
		out = append(out, "网关启动后还没连上过云端，按本机系统时间计时；本机时间不准会算错时长")
	}
	if hasMember {
		out = append(out, "会话绑定了会员：等级折扣按最后一次同步的等级计算；次卡、优惠券、积分、储值断网时不能使用")
	}
	if s.CloudID != nil {
		var at int64
		_ = q.QueryRow(`SELECT fetched_at_ms FROM catalog WHERE kind=?`, catalogMirror).Scan(&at)
		if last := p.cloud.LastOKMs(); at == 0 || time.Duration(last-at)*time.Millisecond > mirrorGapLimit {
			out = append(out, "断网前最后一次同步会话没有成功，云端后来的点单、收款可能没有计入")
		}
	}
	return out
}

func rfc3339(us int64) string { return time.UnixMicro(us).UTC().Format(time.RFC3339Nano) }

// loadSegments 会话的占用段（主会话在前，并入的会话各成一组，组内按开始时间）；旧版本网关库里没有占用段的会话按"开台到现在一段"
func loadSegments(q dbq, s *sessionRow, nowUs int64) ([]segmentRow, error) {
	rows, err := q.Query(`SELECT room_type, start_us, end_us, group_id FROM session_segments WHERE session_ref=?
		ORDER BY group_id, start_us`, s.Ref)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []segmentRow
	for rows.Next() {
		var g segmentRow
		var end sql.NullInt64
		if err := rows.Scan(&g.RoomType, &g.StartUs, &end, &g.Group); err != nil {
			return nil, err
		}
		g.EndUs = nowUs
		if end.Valid {
			g.EndUs = end.Int64
		}
		out = append(out, g)
	}
	if len(out) == 0 {
		out = append(out, segmentRow{RoomType: s.RoomType, StartUs: s.OpenedAtMs * 1000, EndUs: nowUs})
	}
	return out, rows.Err()
}

// clockBill 下钟计费，与云端 ClockRules.billing 一致：默认整钟；配置 HALF_CLOCK 且提前下钟时按实际时长每半钟一档
func clockBill(c clockPolicy, price int64, units, duration int, startedMs, finishedMs int64) int64 {
	full := price * int64(units)
	planned := startedMs + int64(duration)*int64(units)*60_000
	early := finishedMs < planned-c.EarlyToleranceMinutes*60_000
	if !early || c.EarlyChargeMode != "HALF_CLOCK" || duration <= 0 {
		return full
	}
	half := int64(max(1, duration/2))
	actual := max(0, (finishedMs-startedMs)/60_000)
	slots := max(1, (actual+half-1)/half)
	if slots >= int64(units)*2 {
		return full
	}
	return price * slots / 2
}
