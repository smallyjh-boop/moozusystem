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
	Rooms          []Room
	PerHour        map[string]int64
	DefaultPerHour int64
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
	_, err := tx.Exec(`INSERT INTO sessions(ref, room_id, room_type, guest_count, status, cloud_id, opened_at_ms, offline)
		VALUES(?,?,?,?, 'OPEN', ?,?,?)`, ref, roomID, roomType, guests, cloudID, atMs, store.B2I(offline))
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

// applySettle 结账：追加房费行、冻结应收；cloudDue 非空（在线结账）时以云端应收为准
func (p *POS) applySettle(tx *sql.Tx, ref string, atMs int64, cloudDue *int64) (int64, error) {
	s, err := loadSession(tx, ref)
	if err != nil {
		return 0, err
	}
	if s.Status != "OPEN" {
		return 0, perr(409, "账单不在消费中")
	}
	var itemSum int64
	_ = tx.QueryRow(`SELECT COALESCE(SUM(amount),0) FROM items WHERE session_ref=?`, ref).Scan(&itemSum)
	fee := clock.RoomFee(p.price(s.RoomType), s.OpenedAtMs, atMs)
	if cloudDue != nil {
		fee = *cloudDue - itemSum
	}
	name := fmt.Sprintf("房费（%s，%d 分钟）", s.RoomType, clock.RoomMinutes(s.OpenedAtMs, atMs))
	if _, err := tx.Exec(`INSERT INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
		VALUES(?,?, 'ROOM_FEE', ?, 1, ?, ?, ?, ?)`, "roomfee:"+ref, ref, name, fee, fee, atMs, store.B2I(cloudDue == nil)); err != nil {
		return 0, err
	}
	due := itemSum + fee
	status := "SETTLING"
	if due == 0 {
		status = "CLOSED"
	}
	_, err = tx.Exec(`UPDATE sessions SET status=?, settle_at_ms=?, amount_due=? WHERE ref=?`, status, atMs, due, ref)
	return due, err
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

func (p *POS) price(roomType string) int64 {
	if v, ok := p.opts.PerHour[roomType]; ok {
		return v
	}
	return p.opts.DefaultPerHour
}

// ==================== 收银操作（在线转发 / 离线记账） ====================

// PendingCount 待重放的离线命令数
func (p *POS) PendingCount() int { return cmdlog.PendingCount(p.db) }

// canForward 网络通、且没有待重放的离线命令（否则必须先按序重放，保证顺序）
func (p *POS) canForward() bool {
	return p.op == nil && p.cloud.Online() && cmdlog.PendingCount(p.db) == 0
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
	roomType, ok := p.rooms[roomID]
	if !ok {
		return nil, perr(404, "包房不存在：%d", roomID)
	}
	var n int
	_ = p.db.QueryRow(`SELECT COUNT(*) FROM sessions WHERE room_id=? AND status IN ('OPEN','SETTLING')`, roomID).Scan(&n)
	if n > 0 {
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
	cmd.ItemType, cmd.Name, cmd.Quantity, cmd.UnitPrice = itemType, name, qty, &price
	return p.commit(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		return applyItem(tx, key, ref, itemType, name, qty, price, cmd.OccurredAtMs, true)
	}, map[string]any{"key": key, "mode": "OFFLINE"})
}

// SettleCash 现金结账 = 结账（冻结应收）+ 现金收款；结清后本地分闸
func (p *POS) SettleCash(ref string) (map[string]any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	s, err := loadSession(p.db, ref)
	if err != nil {
		return nil, err
	}
	out := map[string]any{"sessionRef": ref}
	if s.Status == "SETTLING" {
		out["settleMode"] = "ALREADY" // 应收已冻结、还没收完（上次收款前中断）：只补收款
	} else if p.canForward() && s.CloudID != nil {
		data, err := p.forward("POST", fmt.Sprintf("/trade/bill/start-settle?sessionId=%d", *s.CloudID), nil)
		if err != nil && !errors.Is(err, cloud.ErrOffline) {
			return nil, err
		}
		if err == nil {
			var bill struct {
				ID        cloud.FlexInt `json:"id"`
				AmountDue int64         `json:"amountDue"`
			}
			_ = json.Unmarshal(data, &bill)
			cmd := p.newCommand("SETTLE", clock.NewUUIDv7(p.clock.NowMs()), ref, false)
			cmd.ExpectedAmountDue = &bill.AmountDue
			if _, err := p.commit(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
				if _, err := p.applySettle(tx, ref, cmd.OccurredAtMs, &bill.AmountDue); err != nil {
					return err
				}
				_, err := tx.Exec(`UPDATE sessions SET cloud_bill_id=? WHERE ref=?`, int64(bill.ID), ref)
				return err
			}, nil); err != nil {
				return nil, err
			}
			out["settleMode"] = "ONLINE"
		} else {
			p.log("结账转发失败（网络不通），转离线记账")
		}
	}
	if _, ok := out["settleMode"]; !ok {
		if err := p.offlineAllowed(); err != nil {
			return nil, err
		}
		cmd := p.newCommand("SETTLE", clock.NewUUIDv7(p.clock.NowMs()), ref, true)
		if _, err := p.commit(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
			due, err := p.applySettle(tx, ref, cmd.OccurredAtMs, nil)
			cmd.ExpectedAmountDue = &due
			return err
		}, nil); err != nil {
			return nil, err
		}
		out["settleMode"] = "OFFLINE"
	}
	s, _ = loadSession(p.db, ref)
	out["amountDue"] = s.AmountDue
	if remaining := s.AmountDue - s.Paid; remaining > 0 {
		key := clock.NewUUIDv7(p.clock.NowMs())
		if p.canForward() && s.CloudBillID != nil {
			_, err := p.forward("POST", "/trade/bill/pay", map[string]any{"billId": *s.CloudBillID, "method": "CASH",
				"amount": remaining, "idempotencyKey": key})
			if err != nil && !errors.Is(err, cloud.ErrOffline) {
				return nil, err
			}
			if err == nil {
				cmd := p.newCommand("PAY", key, ref, false)
				cmd.Method, cmd.Amount = "CASH", &remaining
				if _, err := p.commit(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
					return applyPay(tx, key, ref, "CASH", remaining, cmd.OccurredAtMs, false)
				}, nil); err != nil {
					return nil, err
				}
				out["payMode"] = "ONLINE"
			}
		}
		if _, ok := out["payMode"]; !ok {
			if err := p.offlineAllowed(); err != nil {
				return nil, err
			}
			cmd := p.newCommand("PAY", key, ref, true)
			cmd.Method, cmd.Amount = "CASH", &remaining
			if _, err := p.commit(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
				return applyPay(tx, key, ref, "CASH", remaining, cmd.OccurredAtMs, true)
			}, nil); err != nil {
				return nil, err
			}
			out["payMode"] = "OFFLINE"
		}
	}
	s, _ = loadSession(p.db, ref)
	out["status"] = s.Status
	out["paid"] = s.Paid
	if s.Status == "CLOSED" {
		p.relays.SetRoom(s.RoomID, false, p.clock.NowMs())
	}
	return out, nil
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
	if p.lease == nil || !p.cloud.Online() || cmdlog.PendingCount(p.db) == 0 {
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
	return map[string]any{"commandStates": counts, "pending": counts[cmdlog.Pending], "lastSync": p.lastSync,
		"hashChainOk": ok, "hashChainLength": n, "hashChainHead": cmdlog.Head(p.db)}
}
