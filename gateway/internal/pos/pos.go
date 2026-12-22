// Package pos 门店营业：收银（本文件）、钟房（clockops.go）、包房服务点单与呼叫（svcops.go）。收银：在线转发云端交易接口（带网关签名 + fencing token），断网时本地记账、命令入队，
// 恢复后按序重放（命令日志 + 幂等键）。离线白名单：开台、加单（酒水 PRODUCT / 服务 SERVICE）、现金结账；
// 储值、券、折扣、冲销、转房并房一律不允许（云端重放时再校验一遍）。
//
// 包房通电：开台立即本地合闸、结清立即本地分闸（网关是店内的本地权威，断网也要能关电防飞单）；
// 在线时云端随后下发同样的期望状态（幂等）。
package pos

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"sync"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/lease"
	"moozu/gateway/internal/printer"
	"moozu/gateway/internal/relay"
	"moozu/gateway/internal/store"
)

// Error 收银台可读的错误
type Error struct {
	Code int    `json:"code"`
	Msg  string `json:"msg"`
}

func (e *Error) Error() string { return e.Msg }

func perr(code int, format string, a ...any) error {
	return &Error{Code: code, Msg: fmt.Sprintf(format, a...)}
}

type Room struct {
	ID       int64
	RoomType string
}

type Options struct {
	Rooms []Room
	// AllowPlaceholder 没有同步到计价规则时，是否允许用下面的本地单价估算（演练 / 旧配置；默认不允许，断网结账报错）
	AllowPlaceholder bool
	PerHour          map[string]int64
	DefaultPerHour   int64
}

type POS struct {
	mu       *sync.Mutex // 指针：As 得到的视图共用同一把锁
	db       *sql.DB
	cloud    *cloud.Client
	clock    *clock.Clock
	lease    *lease.Manager // nil = 未启用租约（不能离线营业）
	relays   *relay.Manager
	opts     Options
	rooms    map[int64]string
	log      func(string, ...any)
	lastSync *SyncSummary
	// 断网计价（pricing.go）与会话镜像（mirror.go）
	priceCache *pricer
	pricingErr string
	mirrorErr  string
	// 钟房 / 包房服务（ops.go）
	ops      OpsOptions
	printers map[string]printer.Driver
	// op 非空 = 员工断网页（staffops.go）的视图：只走本地记账 + 命令日志，命令带操作人
	op *Operator
}

func New(db *sql.DB, c *cloud.Client, clk *clock.Clock, l *lease.Manager, r *relay.Manager, opts Options,
	log func(string, ...any)) *POS {
	rooms := map[int64]string{}
	for _, rm := range opts.Rooms {
		rooms[rm.ID] = rm.RoomType
	}
	return &POS{mu: &sync.Mutex{}, db: db, cloud: c, clock: clk, lease: l, relays: r, opts: opts, rooms: rooms, log: log,
		ops: OpsOptions{ExtensionConfirmTTL: 10 * time.Minute, RequireCustomerConfirm: true, MaxQuantity: 99}}
}

// ==================== 本地记账 ====================

type sessionRow struct {
	Ref         string `json:"ref"`
	RoomID      int64  `json:"roomId"`
	RoomType    string `json:"roomType"`
	GuestCount  int    `json:"guestCount"`
	Status      string `json:"status"`
	CloudID     *int64 `json:"cloudId"`
	CloudBillID *int64 `json:"cloudBillId"`
	OpenedAtMs  int64  `json:"openedAtMs"`
	SettleAtMs  *int64 `json:"settleAtMs"`
	AmountDue   int64  `json:"amountDue"`
	Paid        int64  `json:"paid"`
	Offline     bool   `json:"offline"`
}

type queryer interface {
	QueryRow(query string, args ...any) *sql.Row
}

func loadSession(q queryer, ref string) (*sessionRow, error) {
	s := &sessionRow{}
	var off int
	err := q.QueryRow(`SELECT ref, room_id, room_type, guest_count, status, cloud_id, cloud_bill_id, opened_at_ms, settle_at_ms,
		amount_due, paid, offline FROM sessions WHERE ref=?`, ref).Scan(&s.Ref, &s.RoomID, &s.RoomType, &s.GuestCount,
		&s.Status, &s.CloudID, &s.CloudBillID, &s.OpenedAtMs, &s.SettleAtMs, &s.AmountDue, &s.Paid, &off)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, perr(404, "会话不存在：%s", ref)
	}
	s.Offline = off == 1
	return s, err
}

func applyOpen(tx *sql.Tx, ref string, roomID int64, roomType string, guests int, atMs int64, cloudID *int64, offline bool) error {
	if _, err := tx.Exec(`INSERT INTO sessions(ref, room_id, room_type, guest_count, status, cloud_id, opened_at_ms, offline)
		VALUES(?,?,?,?, 'OPEN', ?,?,?)`, ref, roomID, roomType, guests, cloudID, atMs, store.B2I(offline)); err != nil {
		return err
	}
	_, err := tx.Exec(`INSERT INTO session_segments(session_ref, room_id, room_type, start_us, end_us) VALUES(?,?,?,?,NULL)`,
		ref, roomID, roomType, atMs*1000)
	return err
}

func applyItem(tx *sql.Tx, key, ref, itemType, name string, qty int, price, atMs int64, offline bool) error {
	s, err := loadSession(tx, ref)
	if err != nil {
		return err
	}
	if s.Status != "OPEN" {
		return perr(409, "账单已结账，不能再加单")
	}
	_, err = tx.Exec(`INSERT INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
		VALUES(?,?,?,?,?,?,?,?,?)`, key, ref, itemType, name, qty, price, price*int64(qty), atMs, store.B2I(offline))
	return err
}

// applySettle 结账：追加房费等明细、冻结应收。cloudDue 非空（在线结账）时以云端应收为准，否则按本地正式规则计价
func (p *POS) applySettle(tx *sql.Tx, ref string, atMs int64, cloudDue *int64) (int64, []string, error) {
	s, err := loadSession(tx, ref)
	if err != nil {
		return 0, nil, err
	}
	if s.Status != "OPEN" {
		return 0, nil, perr(409, "账单不在消费中")
	}
	type line struct {
		typ, name string
		amount    int64
	}
	var lines []line
	var due int64
	var reasons []string
	if cloudDue != nil {
		var itemSum int64
		if err := tx.QueryRow(`SELECT COALESCE(SUM(amount),0) FROM items WHERE session_ref=?`, ref).Scan(&itemSum); err != nil {
			return 0, nil, err
		}
		due = *cloudDue
		lines = append(lines, line{"ROOM_FEE", "房费及折扣（云端计价）", due - itemSum})
	} else {
		if n := p.activeClocks(tx, ref); n > 0 {
			return 0, nil, perr(409, "还有 %d 个钟没下钟，请先下钟再结账", n)
		}
		r, err := p.priceSession(tx, ref, atMs)
		if err != nil {
			return 0, nil, err
		}
		for _, l := range r.Lines {
			lines = append(lines, line{"ROOM_FEE", l.Name, l.Amount})
		}
		if r.Discount > 0 {
			lines = append(lines, line{"DISCOUNT", "折扣", -r.Discount})
		}
		if r.TopUp > 0 {
			lines = append(lines, line{"MIN_CHARGE", "低消补足", r.TopUp})
		}
		due, reasons = r.due(), r.Reasons
		if due < 0 {
			return 0, nil, perr(409, "应收为负数，请恢复网络后由店长处理")
		}
	}
	for i, l := range lines {
		if _, err := tx.Exec(`INSERT INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
			VALUES(?,?,?,?,1,?,?,?,?)`, fmt.Sprintf("settle:%s:%d", ref, i), ref, l.typ, l.name, l.amount, l.amount, atMs,
			store.B2I(cloudDue == nil)); err != nil {
			return 0, nil, err
		}
	}
	status := "SETTLING"
	if due == s.Paid {
		status = "CLOSED"
	}
	_, err = tx.Exec(`UPDATE sessions SET status=?, settle_at_ms=?, amount_due=? WHERE ref=?`, status, atMs, due, ref)
	return due, reasons, err
}

// activeClocks 会话上还没下钟的钟数
func (p *POS) activeClocks(q queryer, ref string) int {
	var n int
	_ = q.QueryRow(`SELECT COUNT(*) FROM clock_orders WHERE session_ref=? AND status IN ('DISPATCHED','IN_SERVICE')`, ref).Scan(&n)
	return n
}

func applyPay(tx *sql.Tx, key, ref, method string, amount, atMs int64, offline bool) error {
	s, err := loadSession(tx, ref)
	if err != nil {
		return err
	}
	if s.Status != "SETTLING" || s.Paid+amount > s.AmountDue {
		return perr(409, "账单不在结账中或超付")
	}
	if _, err := tx.Exec(`INSERT INTO payments(key, session_ref, method, amount, at_ms, offline) VALUES(?,?,?,?,?,?)`,
		key, ref, method, amount, atMs, store.B2I(offline)); err != nil {
		return err
	}
	status := "SETTLING"
	if s.Paid+amount == s.AmountDue {
		status = "CLOSED"
	}
	_, err = tx.Exec(`UPDATE sessions SET paid=paid+?, status=? WHERE ref=?`, amount, status, ref)
	return err
}

// ==================== 收银操作（在线转发 / 离线记账） ====================

// PendingCount 待重放的离线命令数
func (p *POS) PendingCount() int { return cmdlog.PendingCount(p.db) }

// canForward 连得上云端、且没有待重放的离线命令（否则必须先按序重放，保证顺序）
func (p *POS) canForward() bool {
	return p.op == nil && p.cloud.Reachable() && cmdlog.PendingCount(p.db) == 0
}

func (p *POS) leaseToken() (asGateway bool, token string) {
	if p.lease == nil {
		return false, ""
	}
	t := p.lease.Token()
	return t != "", t
}

func (p *POS) forward(method, path string, body any) (json.RawMessage, error) {
	asGateway, token := p.leaseToken()
	data, _, err := p.cloud.Call(method, path, asGateway, token, body)
	if cloud.Code(err) == cloud.CodeLeaseTokenStale && p.lease != nil {
		p.lease.Invalidate("在线转发被拒")
	}
	return data, err
}

func (p *POS) offlineAllowed() error {
	if p.lease == nil {
		return perr(503, "网络不通且未启用门店租约，不能离线营业")
	}
	return nil
}

func (p *POS) newCommand(typ, key, ref string, offline bool) *cmdlog.Command {
	cmd := &cmdlog.Command{Type: typ, IdempotencyKey: key, SessionRef: ref, Offline: offline,
		MonoMs: p.clock.MonoMs(), OccurredAtMs: p.clock.NowMs()}
	if p.op != nil {
		cmd.OperatorUserID, cmd.OperatorName = p.op.UserID, p.op.Name
	}
	return cmd
}

// commit 本地记账与命令日志同一事务。apply 可修改 cmd（如结账算出的应收），日志在 apply 之后写入
func (p *POS) commit(cmd *cmdlog.Command, state string, apply func(tx *sql.Tx) error, out map[string]any) (map[string]any, error) {
	tx, err := p.db.Begin()
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	if err := apply(tx); err != nil {
		return nil, err
	}
	var token int64
	valid := false
	if p.lease != nil {
		_, token, valid = p.lease.Snapshot()
	}
	if err := cmdlog.Append(tx, cmd, state, token, valid); err != nil {
		return nil, err
	}
	if err := tx.Commit(); err != nil {
		return nil, err
	}
	if out != nil {
		out["seq"] = cmd.Seq
	}
	return out, nil
}

func (p *POS) Open(roomID int64, guests int) (map[string]any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if guests <= 0 {
		guests = 1
	}
	roomType, ok := p.roomType(roomID)
	if !ok {
		return nil, perr(404, "包房不存在或已停用：%d", roomID)
	}
	if p.roomSession(roomID, `'OPEN','SETTLING'`) != "" {
		return nil, perr(409, "包房已被占用（本地）")
	}
	ref := clock.NewUUIDv7(p.clock.NowMs())
	if p.canForward() {
		data, err := p.forward("POST", "/trade/session/open", map[string]any{"roomId": roomID, "guestCount": guests, "idempotencyKey": ref})
		if err == nil {
			var cloudIDRaw cloud.FlexInt
			if err := json.Unmarshal(data, &cloudIDRaw); err != nil {
				return nil, err
			}
			cloudID := int64(cloudIDRaw)
			openedAt := p.cloudOpenedAt(cloudID)
			cmd := p.newCommand("OPEN", ref, ref, false)
			cmd.RoomID, cmd.GuestCount, cmd.OccurredAtMs = roomID, guests, openedAt
			out, err := p.commit(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
				return applyOpen(tx, ref, roomID, roomType, guests, openedAt, &cloudID, false)
			}, map[string]any{"sessionRef": ref, "cloudId": cloudID, "mode": "ONLINE"})
			if err == nil {
				p.relays.SetRoom(roomID, true, openedAt)
			}
			return out, err
		}
		if !errors.Is(err, cloud.ErrOffline) {
			return nil, err
		}
		p.log("开台转发失败（网络不通），转离线记账")
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	cmd := p.newCommand("OPEN", ref, ref, true)
	cmd.RoomID, cmd.GuestCount = roomID, guests
	out, err := p.commit(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		return applyOpen(tx, ref, roomID, roomType, guests, cmd.OccurredAtMs, nil, true)
	}, map[string]any{"sessionRef": ref, "mode": "OFFLINE"})
	if err == nil {
		p.relays.SetRoom(roomID, true, cmd.OccurredAtMs)
	}
	return out, err
}

// cloudOpenedAt 在线开台后读取云端的开台时间（房费起点以云端为准）
func (p *POS) cloudOpenedAt(cloudID int64) int64 {
	data, err := p.forward("GET", fmt.Sprintf("/trade/session/get?id=%d", cloudID), nil)
	if err == nil {
		var d struct {
			Occupancies []struct {
				StartAtUtc int64 `json:"startAtUtc"`
			} `json:"occupancies"`
		}
		if json.Unmarshal(data, &d) == nil && len(d.Occupancies) > 0 && d.Occupancies[0].StartAtUtc > 0 {
			return d.Occupancies[0].StartAtUtc
		}
	}
	return p.clock.NowMs()
}

func (p *POS) AddItem(ref, itemType, name string, qty int, price int64) (map[string]any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if qty <= 0 {
		qty = 1
	}
	if itemType != "PRODUCT" && itemType != "SERVICE" {
		return nil, perr(400, "网关只支持 PRODUCT / SERVICE 加单")
	}
	s, err := loadSession(p.db, ref)
	if err != nil {
		return nil, err
	}
	key := clock.NewUUIDv7(p.clock.NowMs())
	if p.canForward() && s.CloudID != nil {
		_, err := p.forward("POST", "/trade/bill/add-item", map[string]any{"sessionId": *s.CloudID, "itemType": itemType,
			"name": name, "quantity": qty, "unitPrice": price, "idempotencyKey": key})
		if err == nil {
			cmd := p.newCommand("ADD_ITEM", key, ref, false)
			cmd.ItemType, cmd.Name, cmd.Quantity, cmd.UnitPrice = itemType, name, qty, &price
			return p.commit(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
				return applyItem(tx, key, ref, itemType, name, qty, price, cmd.OccurredAtMs, false)
			}, map[string]any{"key": key, "mode": "ONLINE"})
		}
		if !errors.Is(err, cloud.ErrOffline) {
			return nil, err
		}
		p.log("加单转发失败（网络不通），转离线记账")
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	cmd := p.newCommand("ADD_ITEM", key, ref, true)
	if s.CloudID != nil {
		cmd.SessionID = *s.CloudID
	}
	cmd.ItemType, cmd.Name, cmd.Quantity, cmd.UnitPrice = itemType, name, qty, &price
	return p.commit(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		return applyItem(tx, key, ref, itemType, name, qty, price, cmd.OccurredAtMs, true)
	}, map[string]any{"key": key, "mode": "OFFLINE"})
}

// 云端账单错误码（TradeErrorCodes）：本地状态落后于云端时出现，重新镜像后按云端状态继续
const (
	codeBillNotOpen = 1_101_001_001
	codeBillOverpay = 1_101_001_003
)

// SettleCash 现金结账 = 结账（冻结应收）+ 定金抵扣 + 现金收款；结清后本地分闸。
// 可重复调用：已结清的会话返回原结果，不再收款；结账后没收完款的接着收
func (p *POS) SettleCash(ref string) (map[string]any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	s, err := loadSession(p.db, ref)
	if err != nil {
		return nil, err
	}
	out := map[string]any{"sessionRef": ref, "estimated": false, "reasons": []string{}}
	switch s.Status {
	case "OPEN":
		if err := p.settle(s, out); err != nil {
			return nil, err
		}
	case "SETTLING":
	case "CLOSED":
		out["duplicate"] = true
	default:
		return nil, perr(409, "会话已结束（%s），不能结账", s.Status)
	}
	if s, err = loadSession(p.db, ref); err != nil {
		return nil, err
	}
	if s.Status == "SETTLING" {
		deposits, _, err := p.usableDeposits(p.db, ref, s.AmountDue-s.Paid)
		if err != nil {
			return nil, err
		}
		for _, d := range deposits {
			if _, err := p.collect(s, "RSV_DEPOSIT", d.amount, d.reservationID); err != nil {
				return nil, err
			}
			out["deposit"] = d.amount
		}
		if s, err = loadSession(p.db, ref); err != nil {
			return nil, err
		}
	}
	if remaining := s.AmountDue - s.Paid; s.Status == "SETTLING" && remaining > 0 {
		mode, err := p.collect(s, "CASH", remaining, 0)
		if err != nil {
			return nil, err
		}
		if mode == "" {
			out["duplicate"], out["note"] = true, "云端已结清，没有再收款"
		} else {
			out["payMode"], out["cash"] = mode, remaining
		}
	}
	if s, err = loadSession(p.db, ref); err != nil {
		return nil, err
	}
	out["amountDue"], out["status"], out["paid"] = s.AmountDue, s.Status, s.Paid
	if s.Status == "CLOSED" {
		p.releaseRooms(s)
	}
	return out, nil
}

// settle 结账：能在线就转发云端，否则按本地正式规则冻结应收
func (p *POS) settle(s *sessionRow, out map[string]any) error {
	key := clock.NewUUIDv7(p.clock.NowMs())
	if p.canForward() && s.CloudID != nil {
		data, err := p.forward("POST", fmt.Sprintf("/trade/bill/start-settle?sessionId=%d", *s.CloudID), nil)
		if err == nil {
			var bill struct {
				ID        cloud.FlexInt `json:"id"`
				AmountDue cloud.FlexInt `json:"amountDue"`
			}
			if err := json.Unmarshal(data, &bill); err != nil {
				return err
			}
			due := int64(bill.AmountDue)
			cmd := p.newCommand("SETTLE", key, s.Ref, false)
			cmd.SessionID, cmd.ExpectedAmountDue = *s.CloudID, &due
			out["settleMode"] = "ONLINE"
			return p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
				if _, _, err := p.applySettle(tx, s.Ref, cmd.OccurredAtMs, &due); err != nil {
					return err
				}
				_, err := tx.Exec(`UPDATE sessions SET cloud_bill_id=? WHERE ref=?`, int64(bill.ID), s.Ref)
				return err
			})
		}
		if cloud.Code(err) == codeBillNotOpen {
			out["note"] = "云端账单已进入结账，按云端状态继续"
			return p.resync(s.Ref, err, "SETTLING", "CLOSED")
		}
		if !errors.Is(err, cloud.ErrOffline) {
			return err
		}
		p.log("结账转发失败（网络不通），转离线记账")
	}
	if err := p.offlineAllowed(); err != nil {
		return err
	}
	cmd := p.newCommand("SETTLE", key, s.Ref, true)
	if s.CloudID != nil {
		cmd.SessionID = *s.CloudID
	}
	out["settleMode"] = "OFFLINE"
	return p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		due, reasons, err := p.applySettle(tx, s.Ref, cmd.OccurredAtMs, nil)
		cmd.ExpectedAmountDue = &due
		if len(reasons) > 0 {
			out["estimated"], out["reasons"] = true, reasons
		}
		return err
	})
}

// collect 收一笔款（现金 / 定金抵扣），返回 ONLINE / OFFLINE；空串 = 云端已收齐、这次没有收。同一个幂等键先在线、网络不通再离线，云端按键去重，不会收两次
func (p *POS) collect(s *sessionRow, method string, amount, reservationID int64) (string, error) {
	key := clock.NewUUIDv7(p.clock.NowMs())
	mode, state := "OFFLINE", cmdlog.Pending
	if p.canForward() && s.CloudBillID != nil {
		path, body := "/trade/bill/pay", map[string]any{"billId": *s.CloudBillID, "method": method, "amount": amount, "idempotencyKey": key}
		if reservationID != 0 {
			path, body = "/service/reservation/deposit/apply", map[string]any{"reservationId": reservationID, "billId": *s.CloudBillID, "idempotencyKey": key}
		}
		_, err := p.forward("POST", path, body)
		switch {
		case err == nil:
			mode, state = "ONLINE", cmdlog.Synced
		case cloud.Code(err) == codeBillOverpay:
			return "", p.resync(s.Ref, err, "CLOSED") // 云端已收齐：不再收；没收齐则报错重试
		case !errors.Is(err, cloud.ErrOffline):
			return "", err
		}
	}
	if state == cmdlog.Pending {
		if err := p.offlineAllowed(); err != nil {
			return "", err
		}
	}
	cmd := p.newCommand("PAY", key, s.Ref, state == cmdlog.Pending)
	cmd.Method, cmd.Amount, cmd.ReservationID = method, &amount, reservationID
	if s.CloudID != nil {
		cmd.SessionID = *s.CloudID
	}
	return mode, p.commitOp(cmd, state, func(tx *sql.Tx) error {
		if reservationID != 0 {
			if _, err := tx.Exec(`UPDATE session_deposits SET applied=1 WHERE reservation_id=?`, reservationID); err != nil {
				return err
			}
		}
		return applyPay(tx, key, s.Ref, method, amount, cmd.OccurredAtMs, state == cmdlog.Pending)
	})
}

// resync 云端账单状态与本地不一致（上次请求其实已成功但没收到回应，或别处已操作）：重新镜像，
// 云端确已到期望的状态则按云端继续，否则返回原错误
func (p *POS) resync(ref string, cause error, want ...string) error {
	if p.mirrorCloud() != nil {
		return cause
	}
	if s, err := loadSession(p.db, ref); err != nil || !slices.Contains(want, s.Status) {
		return cause
	}
	return nil
}

type deposit struct{ reservationID, amount int64 }

// usableDeposits 可抵扣的定金：只能整笔抵扣、不能超过还需付的金额（与云端一致）；skipped = 因此用不了的金额
func (p *POS) usableDeposits(q dbq, ref string, remaining int64) (list []deposit, skipped int64, err error) {
	rows, err := q.Query(`SELECT reservation_id, amount FROM session_deposits WHERE session_ref=? AND applied=0 ORDER BY reservation_id`, ref)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	for rows.Next() {
		var d deposit
		if err := rows.Scan(&d.reservationID, &d.amount); err != nil {
			return nil, 0, err
		}
		if d.amount > remaining {
			skipped += d.amount
			continue
		}
		remaining -= d.amount
		list = append(list, d)
	}
	return list, skipped, rows.Err()
}

// releaseRooms 会话结清：它占用的全部包房（含并入的）本地分闸
func (p *POS) releaseRooms(s *sessionRow) {
	rooms := map[int64]bool{s.RoomID: true}
	if rows, err := p.db.Query(`SELECT room_id FROM session_segments WHERE session_ref=? AND end_us IS NULL`, s.Ref); err == nil {
		for rows.Next() {
			var id int64
			if rows.Scan(&id) == nil {
				rooms[id] = true
			}
		}
		rows.Close()
	}
	now := p.clock.NowMs()
	_, _ = p.db.Exec(`UPDATE session_segments SET end_us=? WHERE session_ref=? AND end_us IS NULL`, now*1000, s.Ref)
	for id := range rooms {
		// 重复结账时包房可能已给下一桌用了，不能断它的电
		if p.roomSession(id, `'OPEN','SETTLING'`) == "" {
			p.relays.SetRoom(id, false, now)
		}
	}
}

// roomSession 正占用该包房的本地会话引用（含并入会话的包房）；statuses 为 SQL 常量列表
func (p *POS) roomSession(roomID int64, statuses string) string {
	var ref string
	_ = p.db.QueryRow(`SELECT s.ref FROM sessions s WHERE s.status IN (`+statuses+`) AND (s.room_id=? OR EXISTS(
		SELECT 1 FROM session_segments g WHERE g.session_ref=s.ref AND g.room_id=? AND g.end_us IS NULL)) LIMIT 1`, roomID, roomID).Scan(&ref)
	return ref
}

// ==================== 重放 ====================

// CommandResult 云端逐条结果（EdgeSyncService.CommandResult）
type CommandResult struct {
	Seq            int64          `json:"seq"`
	Type           string         `json:"type"`
	IdempotencyKey string         `json:"idempotencyKey"`
	Status         string         `json:"status"`
	Duplicate      bool           `json:"duplicate"`
	Code           int            `json:"code"`
	Msg            string         `json:"msg"`
	CloudID        *cloud.FlexInt `json:"cloudId"`
	AmountDue      *int64         `json:"amountDue"`
	AmountMismatch bool           `json:"amountMismatch"`
}

type SyncSummary struct {
	BatchID      string          `json:"batchId"`
	LeaseToken   string          `json:"leaseToken"`
	Results      []CommandResult `json:"results"`
	OK           int             `json:"ok"`
	Rejected     int             `json:"rejected"`
	Duplicate    int             `json:"duplicate"`
	NotProcessed int             `json:"notProcessed"`
	Mismatch     int             `json:"amountMismatch"`
	Released     bool            `json:"released"`
}

// Sync 恢复联网后按序重放离线命令；全部处理完交还租约。返回是否做了重放
func (p *POS) Sync() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.lease == nil || !p.cloud.Reachable() || cmdlog.PendingCount(p.db) == 0 {
		return false
	}
	if err := p.lease.Acquire(); err != nil {
		return false
	}
	cmds, err := cmdlog.Load(p.db, `state='PENDING'`, 500)
	if err != nil || len(cmds) == 0 {
		return false
	}
	token := p.lease.Token()
	p.log("开始重放离线命令 %d 条（token %s）", len(cmds), token)
	batchID := clock.NewUUIDv7(p.clock.NowMs())
	data, _, err := p.cloud.Call("POST", "/edge/sync/upload", true, token, map[string]any{"batchId": batchID, "commands": cmds})
	if err != nil {
		if cloud.Code(err) == cloud.CodeLeaseTokenStale {
			p.lease.Invalidate("上传被拒")
		}
		p.log("重放失败：%v", err)
		return false
	}
	var resp struct {
		Results []CommandResult `json:"results"`
	}
	_ = json.Unmarshal(data, &resp)
	sum := &SyncSummary{BatchID: batchID, LeaseToken: token, Results: resp.Results}
	for _, r := range resp.Results {
		res, _ := json.Marshal(r)
		switch {
		case r.Duplicate:
			sum.Duplicate++
		case r.Status == "OK":
			sum.OK++
		case r.Status == "REJECTED":
			sum.Rejected++
		default:
			sum.NotProcessed++
		}
		if r.AmountMismatch {
			sum.Mismatch++
		}
		switch r.Status {
		case "OK":
			_ = cmdlog.Mark(p.db, r.IdempotencyKey, cmdlog.Synced, string(res))
			if r.Type == "OPEN" && r.CloudID != nil {
				_, _ = p.db.Exec(`UPDATE sessions SET cloud_id=? WHERE ref=?`, int64(*r.CloudID), r.IdempotencyKey)
			}
			if r.Type == "SETTLE" && r.CloudID != nil {
				_, _ = p.db.Exec(`UPDATE sessions SET cloud_bill_id=? WHERE ref=(SELECT session_ref FROM command_log WHERE idem_key=?)`,
					int64(*r.CloudID), r.IdempotencyKey)
			}
			p.onOpsReplayed(r)
		case "REJECTED":
			_ = cmdlog.Mark(p.db, r.IdempotencyKey, cmdlog.Rejected, string(res))
			p.log("离线命令 seq=%d %s 被云端拒绝（需人工处理）：%d %s", r.Seq, r.Type, r.Code, r.Msg)
		}
	}
	p.log("重放完成：成功 %d、拒绝 %d、重复 %d、未处理 %d、应收不一致 %d", sum.OK, sum.Rejected, sum.Duplicate,
		sum.NotProcessed, sum.Mismatch)
	if sum.NotProcessed == 0 && cmdlog.PendingCount(p.db) == 0 {
		p.lease.Release()
		sum.Released = true
	}
	p.lastSync = sum
	return true
}

func (p *POS) Status() map[string]any {
	ok, n := cmdlog.Verify(p.db)
	counts := cmdlog.Counts(p.db)
	mirror := map[string]any{"error": p.mirrorErr, "pricingError": p.pricingErr}
	if age, ok := p.catalogAge(p.db, catalogMirror); ok {
		mirror["ageMs"] = age.Milliseconds()
	}
	return map[string]any{"mirror": mirror, "commandStates": counts, "pending": counts[cmdlog.Pending], "lastSync": p.lastSync,
		"hashChainOk": ok, "hashChainLength": n, "hashChainHead": cmdlog.Head(p.db)}
}
