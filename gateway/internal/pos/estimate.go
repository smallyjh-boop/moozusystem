package pos

import (
	"fmt"
	"strconv"
)

// DueView 到此刻的应收（不落库）。Due = RoomFee + Items − Discount + MinSpendTopUp；
// Paid 含已收款与可抵扣的定金；Remaining = 还需收的现金。
type DueView struct {
	RoomFee       int64 `json:"roomFee"`
	Items         int64 `json:"items"`
	Discount      int64 `json:"discount"`
	MinSpendTopUp int64 `json:"minSpendTopUp"`
	Paid          int64 `json:"paid"`
	// Deposit Paid 里来自预订定金的部分（结账时自动抵扣）
	Deposit   int64 `json:"deposit"`
	Due       int64 `json:"due"`
	Remaining int64 `json:"remaining"`
	// Estimated 网关不能保证与云端完全一致，Reasons 逐条说明原因
	Estimated bool     `json:"estimated"`
	Reasons   []string `json:"reasons"`
}

// EstimateDue 按网关本地数据算会话到此刻的应收，与断网结账同一算法。ref = 本地会话引用，也接受云端会话编号。
// 没有同步到计价规则等算不了的情况返回错误，不给占位金额
func (p *POS) EstimateDue(ref string) (DueView, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if id, err := strconv.ParseInt(ref, 10, 64); err == nil {
		if s := p.findSession(p.db, "", id); s != nil && s.Ref != "" {
			ref = s.Ref
		}
	}
	s, err := loadSession(p.db, ref)
	if err != nil {
		return DueView{}, err
	}
	v := DueView{Reasons: []string{}, Paid: s.Paid}
	switch s.Status {
	case "OPEN":
		r, err := p.priceSession(p.db, ref, p.clock.NowMs())
		if err != nil {
			return DueView{}, err
		}
		v.RoomFee, v.Items, v.Discount, v.MinSpendTopUp, v.Due = r.RoomFee, r.Items, r.Discount, r.TopUp, max(0, r.due())
		v.Reasons = append(v.Reasons, r.Reasons...)
		if n := p.activeClocks(p.db, ref); n > 0 {
			v.Reasons = append(v.Reasons, fmt.Sprintf("还有 %d 个钟没下钟，下钟后才计入应收", n))
		}
	case "SETTLING", "CLOSED":
		// 已进入结账：应收已冻结，按明细类型拆开展示（冲销行归到被冲销的类型）
		if err := p.db.QueryRow(`SELECT COALESCE(SUM(CASE t WHEN 'ROOM_FEE' THEN amount ELSE 0 END),0),
			COALESCE(SUM(CASE WHEN t NOT IN ('ROOM_FEE','DISCOUNT','MIN_CHARGE') THEN amount ELSE 0 END),0),
			COALESCE(-SUM(CASE t WHEN 'DISCOUNT' THEN amount ELSE 0 END),0),
			COALESCE(SUM(CASE t WHEN 'MIN_CHARGE' THEN amount ELSE 0 END),0)
			FROM (SELECT COALESCE(base_type, item_type) AS t, amount FROM items WHERE session_ref=?)`, ref).
			Scan(&v.RoomFee, &v.Items, &v.Discount, &v.MinSpendTopUp); err != nil {
			return DueView{}, err
		}
		v.Due = s.AmountDue
	default:
		return DueView{}, perr(409, "会话已结束（%s）", s.Status)
	}
	deposits, skipped, err := p.usableDeposits(p.db, ref, v.Due-s.Paid)
	if err != nil {
		return DueView{}, err
	}
	for _, d := range deposits {
		v.Deposit += d.amount
	}
	if skipped > 0 && s.Status != "CLOSED" {
		v.Reasons = append(v.Reasons, fmt.Sprintf("定金 %d 大于还需付的金额，断网时不能抵扣，请恢复网络后处理", skipped))
	}
	v.Paid += v.Deposit
	v.Remaining = max(0, v.Due-v.Paid)
	v.Estimated = len(v.Reasons) > 0
	return v, nil
}
