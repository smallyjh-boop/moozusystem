package main

import (
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"strconv"
	"sync"
	"time"
)

// Command 网关命令（与后端 EdgeSyncService.Command 字段一致）
type Command struct {
	Seq               int64  `json:"seq"`
	Type              string `json:"type"`
	IdempotencyKey    string `json:"idempotencyKey"`
	SessionRef        string `json:"sessionRef"`
	Offline           bool   `json:"offline"`
	MonoMs            int64  `json:"monoMs"`
	OccurredAtMs      int64  `json:"occurredAtMs"`
	RoomID            int64  `json:"roomId,omitempty"`
	GuestCount        int    `json:"guestCount,omitempty"`
	ItemType          string `json:"itemType,omitempty"`
	Name              string `json:"name,omitempty"`
	Quantity          int    `json:"quantity,omitempty"`
	UnitPrice         *int64 `json:"unitPrice,omitempty"`
	ExpectedAmountDue *int64 `json:"expectedAmountDue,omitempty"`
	Method            string `json:"method,omitempty"`
	Amount            *int64 `json:"amount,omitempty"`
}

// CommandResult 云端逐条结果（EdgeSyncService.CommandResult）
type CommandResult struct {
	Seq            int64  `json:"seq"`
	Type           string `json:"type"`
	IdempotencyKey string `json:"idempotencyKey"`
	Status         string `json:"status"`
	Duplicate      bool   `json:"duplicate"`
	Code           int    `json:"code"`
	Msg            string `json:"msg"`
	CloudID        *FlexInt `json:"cloudId"`
	AmountDue      *int64 `json:"amountDue"`
	AmountMismatch bool   `json:"amountMismatch"`
}

type leaseView struct {
	Holder       string `json:"holder"`
	GatewayID    string `json:"gatewayId"`
	Token        int64  `json:"token"`
	TTLMs        int64  `json:"ttlMs"`
	ServerTimeMs int64  `json:"serverTimeMs"`
}

// SyncSummary 最近一次重放的汇总
type SyncSummary struct {
	BatchID      string          `json:"batchId"`
	LeaseToken   int64           `json:"leaseToken"`
	Results      []CommandResult `json:"results"`
	OK           int             `json:"ok"`
	Rejected     int             `json:"rejected"`
	Duplicate    int             `json:"duplicate"`
	NotProcessed int             `json:"notProcessed"`
	Mismatch     int             `json:"amountMismatch"`
	Released     bool            `json:"released"`
}

// Gateway 门店网关：租约续约循环、在线转发、离线本地记账、恢复后重放并交还租约。
// 所有操作用一把锁串行（POC；店内并发很低）。
type Gateway struct {
	mu             sync.Mutex
	db             *sql.DB
	cloud          *Cloud
	clock          *Clock
	perHour        map[string]int64
	defaultPerHour int64
	heartbeat      time.Duration
	reacquireDelay time.Duration

	haveLease     bool
	leaseToken    int64
	leaseTTL      time.Duration
	lastRenewOK   time.Time // 单调时钟
	reacquireAt   time.Time
	localExpired  bool
	lastSync      *SyncSummary
	events        []string
	lastLeaseView *leaseView
}


type posError struct {
	Code int    `json:"code"`
	Msg  string `json:"msg"`
}

func (e *posError) Error() string { return e.Msg }

func perr(code int, format string, a ...any) error {
	return &posError{Code: code, Msg: fmt.Sprintf(format, a...)}
}

func (g *Gateway) event(format string, a ...any) {
	msg := fmt.Sprintf("[mono=%dms] ", g.clock.MonoMs()) + fmt.Sprintf(format, a...)
	log.Println(msg)
	g.events = append(g.events, msg)
	if len(g.events) > 200 {
		g.events = g.events[len(g.events)-200:]
	}
}

// ==================== 本地库 ====================

const schema = `
CREATE TABLE IF NOT EXISTS rooms(id INTEGER PRIMARY KEY, room_type TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS sessions(ref TEXT PRIMARY KEY, room_id INTEGER NOT NULL, room_type TEXT NOT NULL,
  guest_count INTEGER NOT NULL, status TEXT NOT NULL, cloud_id INTEGER, cloud_bill_id INTEGER,
  opened_at_ms INTEGER NOT NULL, settle_at_ms INTEGER, amount_due INTEGER NOT NULL DEFAULT 0,
  paid INTEGER NOT NULL DEFAULT 0, offline INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS items(key TEXT PRIMARY KEY, session_ref TEXT NOT NULL, item_type TEXT NOT NULL,
  name TEXT NOT NULL, quantity INTEGER NOT NULL, unit_price INTEGER NOT NULL, amount INTEGER NOT NULL,
  at_ms INTEGER NOT NULL, offline INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS payments(key TEXT PRIMARY KEY, session_ref TEXT NOT NULL, method TEXT NOT NULL,
  amount INTEGER NOT NULL, at_ms INTEGER NOT NULL, offline INTEGER NOT NULL);
-- 命令日志：seq 单调递增（AUTOINCREMENT 不复用）；hash 为哈希链（防篡改：hash = sha256(prev_hash | seq | payload)）
CREATE TABLE IF NOT EXISTS command_log(seq INTEGER PRIMARY KEY AUTOINCREMENT, type TEXT NOT NULL,
  idem_key TEXT NOT NULL UNIQUE, session_ref TEXT NOT NULL, payload TEXT NOT NULL, offline INTEGER NOT NULL,
  lease_token INTEGER, lease_valid INTEGER NOT NULL, state TEXT NOT NULL, result TEXT,
  prev_hash TEXT NOT NULL, hash TEXT NOT NULL);
`

func (g *Gateway) initDB() error {
	_, err := g.db.Exec(schema)
	return err
}

func (g *Gateway) pendingCount() int {
	var n int
	g.db.QueryRow(`SELECT COUNT(*) FROM command_log WHERE state='PENDING'`).Scan(&n)
	return n
}

// appendLog 写命令日志（与本地记账同一事务）；返回分配的序号
func (g *Gateway) appendLog(tx *sql.Tx, cmd *Command, state string) error {
	var prev string
	if err := tx.QueryRow(`SELECT hash FROM command_log ORDER BY seq DESC LIMIT 1`).Scan(&prev); err != nil && !errors.Is(err, sql.ErrNoRows) {
		return err
	}
	leaseValid := g.haveLease && !g.localExpired
	res, err := tx.Exec(`INSERT INTO command_log(type, idem_key, session_ref, payload, offline, lease_token, lease_valid, state, prev_hash, hash)
		VALUES(?,?,?,?,?,?,?,?,?,?)`, cmd.Type, cmd.IdempotencyKey, cmd.SessionRef, "", b2i(cmd.Offline),
		g.leaseToken, b2i(leaseValid), state, prev, "")
	if err != nil {
		return err
	}
	cmd.Seq, _ = res.LastInsertId()
	payload, _ := json.Marshal(cmd)
	sum := sha256.Sum256([]byte(prev + "|" + strconv.FormatInt(cmd.Seq, 10) + "|" + string(payload)))
	_, err = tx.Exec(`UPDATE command_log SET payload=?, hash=? WHERE seq=?`, string(payload), hex.EncodeToString(sum[:]), cmd.Seq)
	return err
}

func b2i(b bool) int {
	if b {
		return 1
	}
	return 0
}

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

// ==================== 本地记账 ====================

func (g *Gateway) applyOpen(tx *sql.Tx, ref string, roomID int64, roomType string, guests int, atMs int64, cloudID *int64, offline bool) error {
	_, err := tx.Exec(`INSERT INTO sessions(ref, room_id, room_type, guest_count, status, cloud_id, opened_at_ms, offline)
		VALUES(?,?,?,?, 'OPEN', ?,?,?)`, ref, roomID, roomType, guests, cloudID, atMs, b2i(offline))
	return err
}

func (g *Gateway) applyItem(tx *sql.Tx, key, ref, itemType, name string, qty int, price, atMs int64, offline bool) error {
	s, err := loadSession(tx, ref)
	if err != nil {
		return err
	}
	if s.Status != "OPEN" {
		return perr(409, "账单已结账，不能再加单")
	}
	_, err = tx.Exec(`INSERT INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
		VALUES(?,?,?,?,?,?,?,?,?)`, key, ref, itemType, name, qty, price, price*int64(qty), atMs, b2i(offline))
	return err
}

// applySettle 结账：追加房费行、冻结应收；cloudDue 非空（在线结账）时以云端应收为准
func (g *Gateway) applySettle(tx *sql.Tx, ref string, atMs int64, cloudDue *int64) (int64, error) {
	s, err := loadSession(tx, ref)
	if err != nil {
		return 0, err
	}
	if s.Status != "OPEN" {
		return 0, perr(409, "账单不在消费中")
	}
	var itemSum int64
	tx.QueryRow(`SELECT COALESCE(SUM(amount),0) FROM items WHERE session_ref=?`, ref).Scan(&itemSum)
	fee := RoomFee(g.price(s.RoomType), s.OpenedAtMs, atMs)
	if cloudDue != nil {
		fee = *cloudDue - itemSum
	}
	name := fmt.Sprintf("房费（%s，%d 分钟）", s.RoomType, RoomMinutes(s.OpenedAtMs, atMs))
	if _, err := tx.Exec(`INSERT INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
		VALUES(?,?, 'ROOM_FEE', ?, 1, ?, ?, ?, ?)`, "roomfee:"+ref, ref, name, fee, fee, atMs, b2i(cloudDue == nil)); err != nil {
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

func (g *Gateway) applyPay(tx *sql.Tx, key, ref, method string, amount, atMs int64, offline bool) error {
	s, err := loadSession(tx, ref)
	if err != nil {
		return err
	}
	if s.Status != "SETTLING" || s.Paid+amount > s.AmountDue {
		return perr(409, "账单不在结账中或超付")
	}
	if _, err := tx.Exec(`INSERT INTO payments(key, session_ref, method, amount, at_ms, offline) VALUES(?,?,?,?,?,?)`,
		key, ref, method, amount, atMs, b2i(offline)); err != nil {
		return err
	}
	status := "SETTLING"
	if s.Paid+amount == s.AmountDue {
		status = "CLOSED"
	}
	_, err = tx.Exec(`UPDATE sessions SET paid=paid+?, status=? WHERE ref=?`, amount, status, ref)
	return err
}

func (g *Gateway) price(roomType string) int64 {
	if p, ok := g.perHour[roomType]; ok {
		return p
	}
	return g.defaultPerHour
}

// ==================== 收银台操作（在线转发 / 离线记账） ====================

// canForward 网络通、且没有待重放的离线命令（否则必须先按序重放，保证顺序）
func (g *Gateway) canForward() bool {
	return g.cloud.NetUp.Load() && g.pendingCount() == 0
}

func (g *Gateway) tokenStr() string {
	if !g.haveLease {
		return ""
	}
	return strconv.FormatInt(g.leaseToken, 10)
}

// forward 在线转发：持有租约时带网关签名和 fencing token；未持有时按普通渠道转发（云端为权威）
func (g *Gateway) forward(method, path string, body any) (json.RawMessage, error) {
	data, _, err := g.cloud.Call(method, path, g.haveLease, g.tokenStr(), body)
	if cloudCode(err) == CodeLeaseTokenStale {
		g.haveLease = false
		g.event("在线转发被拒：租约令牌失效，转为无租约状态")
	}
	return data, err
}

func (g *Gateway) newCommand(typ, key, ref string, offline bool) *Command {
	return &Command{Type: typ, IdempotencyKey: key, SessionRef: ref, Offline: offline,
		MonoMs: g.clock.MonoMs(), OccurredAtMs: g.clock.NowMs()}
}

func (g *Gateway) Open(roomID int64, guests int) (map[string]any, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if guests <= 0 {
		guests = 1
	}
	var roomType string
	if err := g.db.QueryRow(`SELECT room_type FROM rooms WHERE id=?`, roomID).Scan(&roomType); err != nil {
		return nil, perr(404, "包房不存在：%d", roomID)
	}
	var n int
	g.db.QueryRow(`SELECT COUNT(*) FROM sessions WHERE room_id=? AND status IN ('OPEN','SETTLING')`, roomID).Scan(&n)
	if n > 0 {
		return nil, perr(409, "包房已被占用（本地）")
	}
	ref := NewUUIDv7(g.clock.NowMs())
	if g.canForward() {
		data, err := g.forward("POST", "/trade/session/open", map[string]any{"roomId": roomID, "guestCount": guests, "idempotencyKey": ref})
		if err == nil {
			var cloudIDRaw FlexInt
			if err := json.Unmarshal(data, &cloudIDRaw); err != nil {
				return nil, err
			}
			cloudID := int64(cloudIDRaw)
			openedAt := g.cloudOpenedAt(cloudID)
			cmd := g.newCommand("OPEN", ref, ref, false)
			cmd.RoomID, cmd.GuestCount, cmd.OccurredAtMs = roomID, guests, openedAt
			return g.commit(cmd, "SYNCED", func(tx *sql.Tx) error {
				return g.applyOpen(tx, ref, roomID, roomType, guests, openedAt, &cloudID, false)
			}, map[string]any{"sessionRef": ref, "cloudId": cloudID, "mode": "ONLINE"})
		}
		if !errors.Is(err, ErrOffline) {
			return nil, err
		}
		g.event("开台转发失败（网络不通），转离线记账")
	}
	cmd := g.newCommand("OPEN", ref, ref, true)
	cmd.RoomID, cmd.GuestCount = roomID, guests
	return g.commit(cmd, "PENDING", func(tx *sql.Tx) error {
		return g.applyOpen(tx, ref, roomID, roomType, guests, cmd.OccurredAtMs, nil, true)
	}, map[string]any{"sessionRef": ref, "mode": "OFFLINE"})
}

// cloudOpenedAt 在线开台后读取云端的开台时间（房费起点以云端为准，离线结账时网关与云端计价一致）
func (g *Gateway) cloudOpenedAt(cloudID int64) int64 {
	data, err := g.forward("GET", fmt.Sprintf("/trade/session/get?id=%d", cloudID), nil)
	if err == nil {
		var d struct {
			Occupancies []struct {
				StartAtUtc int64 `json:"startAtUtc"`
			} `json:"occupancies"`
		}
		if json.Unmarshal(data, &d) == nil && len(d.Occupancies) > 0 {
			return d.Occupancies[0].StartAtUtc
		}
	}
	return g.clock.NowMs()
}

func (g *Gateway) AddItem(ref, itemType, name string, qty int, price int64) (map[string]any, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if qty <= 0 {
		qty = 1
	}
	if itemType != "PRODUCT" && itemType != "SERVICE" {
		return nil, perr(400, "网关只支持 PRODUCT / SERVICE 加单")
	}
	s, err := loadSession(g.db, ref)
	if err != nil {
		return nil, err
	}
	key := NewUUIDv7(g.clock.NowMs())
	if g.canForward() && s.CloudID != nil {
		_, err := g.forward("POST", "/trade/bill/add-item", map[string]any{"sessionId": *s.CloudID, "itemType": itemType,
			"name": name, "quantity": qty, "unitPrice": price, "idempotencyKey": key})
		if err == nil {
			cmd := g.newCommand("ADD_ITEM", key, ref, false)
			cmd.ItemType, cmd.Name, cmd.Quantity, cmd.UnitPrice = itemType, name, qty, &price
			return g.commit(cmd, "SYNCED", func(tx *sql.Tx) error {
				return g.applyItem(tx, key, ref, itemType, name, qty, price, cmd.OccurredAtMs, false)
			}, map[string]any{"key": key, "mode": "ONLINE"})
		}
		if !errors.Is(err, ErrOffline) {
			return nil, err
		}
		g.event("加单转发失败（网络不通），转离线记账")
	}
	cmd := g.newCommand("ADD_ITEM", key, ref, true)
	cmd.ItemType, cmd.Name, cmd.Quantity, cmd.UnitPrice = itemType, name, qty, &price
	return g.commit(cmd, "PENDING", func(tx *sql.Tx) error {
		return g.applyItem(tx, key, ref, itemType, name, qty, price, cmd.OccurredAtMs, true)
	}, map[string]any{"key": key, "mode": "OFFLINE"})
}

// SettleCash 现金结账 = 结账（冻结应收）+ 现金收款（应收为 0 时不收款）
func (g *Gateway) SettleCash(ref string) (map[string]any, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	s, err := loadSession(g.db, ref)
	if err != nil {
		return nil, err
	}
	out := map[string]any{"sessionRef": ref}
	// 1. 结账
	if g.canForward() && s.CloudID != nil {
		data, err := g.forward("POST", fmt.Sprintf("/trade/bill/start-settle?sessionId=%d", *s.CloudID), nil)
		if err != nil && !errors.Is(err, ErrOffline) {
			return nil, err
		}
		if err == nil {
			var bill struct {
				ID        FlexInt `json:"id"`
				AmountDue int64 `json:"amountDue"`
			}
			json.Unmarshal(data, &bill)
			cmd := g.newCommand("SETTLE", NewUUIDv7(g.clock.NowMs()), ref, false)
			cmd.ExpectedAmountDue = &bill.AmountDue
			if _, err := g.commit(cmd, "SYNCED", func(tx *sql.Tx) error {
				if _, err := g.applySettle(tx, ref, cmd.OccurredAtMs, &bill.AmountDue); err != nil {
					return err
				}
				_, err := tx.Exec(`UPDATE sessions SET cloud_bill_id=? WHERE ref=?`, int64(bill.ID), ref)
				return err
			}, nil); err != nil {
				return nil, err
			}
			out["settleMode"] = "ONLINE"
		} else {
			g.event("结账转发失败（网络不通），转离线记账")
		}
	}
	if _, ok := out["settleMode"]; !ok {
		cmd := g.newCommand("SETTLE", NewUUIDv7(g.clock.NowMs()), ref, true)
		if _, err := g.commit(cmd, "PENDING", func(tx *sql.Tx) error {
			due, err := g.applySettle(tx, ref, cmd.OccurredAtMs, nil)
			cmd.ExpectedAmountDue = &due
			return err
		}, nil); err != nil {
			return nil, err
		}
		out["settleMode"] = "OFFLINE"
	}
	s, _ = loadSession(g.db, ref)
	out["amountDue"] = s.AmountDue
	remaining := s.AmountDue - s.Paid
	if remaining <= 0 {
		out["status"] = s.Status
		return out, nil
	}
	// 2. 现金收款
	key := NewUUIDv7(g.clock.NowMs())
	if g.canForward() && s.CloudBillID != nil {
		_, err := g.forward("POST", "/trade/bill/pay", map[string]any{"billId": *s.CloudBillID, "method": "CASH",
			"amount": remaining, "idempotencyKey": key})
		if err != nil && !errors.Is(err, ErrOffline) {
			return nil, err
		}
		if err == nil {
			cmd := g.newCommand("PAY", key, ref, false)
			cmd.Method, cmd.Amount = "CASH", &remaining
			if _, err := g.commit(cmd, "SYNCED", func(tx *sql.Tx) error {
				return g.applyPay(tx, key, ref, "CASH", remaining, cmd.OccurredAtMs, false)
			}, nil); err != nil {
				return nil, err
			}
			out["payMode"] = "ONLINE"
		}
	}
	if _, ok := out["payMode"]; !ok {
		cmd := g.newCommand("PAY", key, ref, true)
		cmd.Method, cmd.Amount = "CASH", &remaining
		if _, err := g.commit(cmd, "PENDING", func(tx *sql.Tx) error {
			return g.applyPay(tx, key, ref, "CASH", remaining, cmd.OccurredAtMs, true)
		}, nil); err != nil {
			return nil, err
		}
		out["payMode"] = "OFFLINE"
	}
	s, _ = loadSession(g.db, ref)
	out["status"] = s.Status
	out["paid"] = s.Paid
	return out, nil
}

// commit 本地记账与命令日志同一事务。apply 可修改 cmd（如结账算出的应收），日志在 apply 之后写入
func (g *Gateway) commit(cmd *Command, state string, apply func(tx *sql.Tx) error, out map[string]any) (map[string]any, error) {
	tx, err := g.db.Begin()
	if err != nil {
		return nil, err
	}
	defer tx.Rollback()
	if err := apply(tx); err != nil {
		return nil, err
	}
	if err := g.appendLog(tx, cmd, state); err != nil {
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

// ==================== 租约与同步 ====================

// Tick 一次心跳：续约 / 获取租约；在线且持有租约时重放离线命令，全部成功后交还租约
func (g *Gateway) Tick() {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.haveLease && !g.localExpired && time.Since(g.lastRenewOK) > g.leaseTTL {
		g.localExpired = true
		g.event("本地判断租约已过期（单调时钟超过 %v 未续约成功）：云端可能已收回，之后的离线单据标记 lease_valid=0", g.leaseTTL)
	}
	if !g.cloud.NetUp.Load() {
		return
	}
	if g.haveLease {
		data, rtt, err := g.cloud.Call("POST", "/edge/lease/renew", true, g.tokenStr(), nil)
		switch {
		case err == nil:
			g.onLease(data, rtt)
		case errors.Is(err, ErrOffline):
			return
		case cloudCode(err) == CodeLeaseTokenStale:
			g.event("续约被拒（令牌 %d 已失效：租约已被云端收回）", g.leaseToken)
			g.haveLease = false
		default:
			g.event("续约失败：%v", err)
			return
		}
	}
	if !g.haveLease && time.Now().After(g.reacquireAt) {
		if err := g.acquire(); err != nil {
			return
		}
	}
	if g.haveLease && g.pendingCount() > 0 {
		g.syncPending()
	}
}

func (g *Gateway) acquire() error {
	data, rtt, err := g.cloud.Call("POST", "/edge/lease/acquire", true, "", nil)
	if err != nil {
		if !errors.Is(err, ErrOffline) {
			g.event("获取租约失败：%v", err)
		}
		return err
	}
	old := g.leaseToken
	g.onLease(data, rtt)
	g.haveLease = true
	g.event("获取租约成功：token %d（之前 %d）", g.leaseToken, old)
	return nil
}

func (g *Gateway) onLease(data json.RawMessage, rtt time.Duration) {
	var v leaseView
	json.Unmarshal(data, &v)
	g.lastLeaseView = &v
	g.leaseToken = v.Token
	if v.TTLMs > 0 {
		g.leaseTTL = time.Duration(v.TTLMs) * time.Millisecond
	}
	g.lastRenewOK = time.Now()
	g.localExpired = false
	g.clock.Anchor(v.ServerTimeMs, rtt)
}

func (g *Gateway) release() {
	_, _, err := g.cloud.Call("POST", "/edge/lease/release", true, g.tokenStr(), nil)
	if err != nil {
		g.event("交还租约失败：%v", err)
		return
	}
	g.event("离线单据已全部同步，交还租约（token %d 作废）；%v 后重新获取租约回到常态", g.leaseToken, g.reacquireDelay)
	g.haveLease = false
	g.reacquireAt = time.Now().Add(g.reacquireDelay)
}

// upload 上传一批命令（按序号）
func (g *Gateway) upload(cmds []Command) (*SyncSummary, error) {
	batchID := NewUUIDv7(g.clock.NowMs())
	data, _, err := g.cloud.Call("POST", "/edge/sync/upload", true, g.tokenStr(),
		map[string]any{"batchId": batchID, "commands": cmds})
	if err != nil {
		if cloudCode(err) == CodeLeaseTokenStale {
			g.haveLease = false
			g.event("上传被拒：租约令牌失效")
		}
		return nil, err
	}
	var resp struct {
		Results []CommandResult `json:"results"`
	}
	json.Unmarshal(data, &resp)
	sum := &SyncSummary{BatchID: batchID, LeaseToken: g.leaseToken, Results: resp.Results}
	for _, r := range resp.Results {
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
	}
	return sum, nil
}

func (g *Gateway) loadCommands(where string) ([]Command, error) {
	rows, err := g.db.Query(`SELECT payload FROM command_log WHERE ` + where + ` ORDER BY seq LIMIT 500`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var cmds []Command
	for rows.Next() {
		var p string
		rows.Scan(&p)
		var c Command
		json.Unmarshal([]byte(p), &c)
		cmds = append(cmds, c)
	}
	return cmds, nil
}

// syncPending 恢复联网后按序重放离线命令（命令日志 + 幂等键）
func (g *Gateway) syncPending() {
	cmds, err := g.loadCommands(`state='PENDING'`)
	if err != nil || len(cmds) == 0 {
		return
	}
	g.event("开始重放离线命令 %d 条（token %d）", len(cmds), g.leaseToken)
	sum, err := g.upload(cmds)
	if err != nil {
		g.event("重放失败：%v", err)
		return
	}
	for _, r := range sum.Results {
		res, _ := json.Marshal(r)
		switch r.Status {
		case "OK":
			g.db.Exec(`UPDATE command_log SET state='SYNCED', result=? WHERE idem_key=?`, string(res), r.IdempotencyKey)
			if r.Type == "OPEN" && r.CloudID != nil {
				g.db.Exec(`UPDATE sessions SET cloud_id=? WHERE ref=?`, int64(*r.CloudID), r.IdempotencyKey)
			}
			if r.Type == "SETTLE" && r.CloudID != nil {
				g.db.Exec(`UPDATE sessions SET cloud_bill_id=? WHERE ref=(SELECT session_ref FROM command_log WHERE idem_key=?)`,
					int64(*r.CloudID), r.IdempotencyKey)
			}
		case "REJECTED":
			g.db.Exec(`UPDATE command_log SET state='REJECTED', result=? WHERE idem_key=?`, string(res), r.IdempotencyKey)
			g.event("离线命令 seq=%d %s 被云端拒绝（需人工处理）：%d %s", r.Seq, r.Type, r.Code, r.Msg)
		}
	}
	g.event("重放完成：成功 %d、拒绝 %d、重复 %d、未处理 %d、应收不一致 %d", sum.OK, sum.Rejected, sum.Duplicate, sum.NotProcessed, sum.Mismatch)
	if sum.NotProcessed == 0 && g.pendingCount() == 0 {
		g.release()
		sum.Released = true
	}
	g.lastSync = sum
}

// ResyncAll 演练用：把所有已同步的离线命令再上传一遍，验证云端幂等（应全部返回 duplicate）
func (g *Gateway) ResyncAll() (*SyncSummary, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if !g.cloud.NetUp.Load() {
		return nil, ErrOffline
	}
	if !g.haveLease {
		if err := g.acquire(); err != nil {
			return nil, err
		}
	}
	cmds, err := g.loadCommands(`offline=1 AND state<>'PENDING'`)
	if err != nil {
		return nil, err
	}
	sum, err := g.upload(cmds)
	if err != nil {
		return nil, err
	}
	g.event("重复重放 %d 条：成功 %d、重复 %d、拒绝 %d", len(cmds), sum.OK, sum.Duplicate, sum.Rejected)
	g.release()
	sum.Released = true
	return sum, nil
}

// VerifyChain 校验本地命令日志哈希链
func (g *Gateway) VerifyChain() (bool, int) {
	rows, err := g.db.Query(`SELECT seq, payload, prev_hash, hash FROM command_log ORDER BY seq`)
	if err != nil {
		return false, 0
	}
	defer rows.Close()
	prev, n := "", 0
	for rows.Next() {
		var seq int64
		var payload, p, h string
		rows.Scan(&seq, &payload, &p, &h)
		sum := sha256.Sum256([]byte(p + "|" + strconv.FormatInt(seq, 10) + "|" + payload))
		if p != prev || hex.EncodeToString(sum[:]) != h {
			return false, n
		}
		prev, n = h, n+1
	}
	return true, n
}

func (g *Gateway) Status() map[string]any {
	g.mu.Lock()
	defer g.mu.Unlock()
	counts := map[string]int{}
	rows, _ := g.db.Query(`SELECT state, COUNT(*) FROM command_log GROUP BY state`)
	for rows.Next() {
		var s string
		var n int
		rows.Scan(&s, &n)
		counts[s] = n
	}
	rows.Close()
	chainOK, chainLen := g.VerifyChain()
	return map[string]any{
		"gatewayId": g.cloud.GatewayID, "netUp": g.cloud.NetUp.Load(), "haveLease": g.haveLease,
		"leaseToken": g.leaseToken, "leaseLocallyExpired": g.localExpired, "leaseTtlMs": g.leaseTTL.Milliseconds(),
		"clockAnchored": g.clock.Anchored(), "cloudTimeEstimateMs": g.clock.NowMs(), "monoMs": g.clock.MonoMs(),
		"commandStates": counts, "pending": counts["PENDING"], "lastSync": g.lastSync,
		"hashChainOk": chainOK, "hashChainLength": chainLen, "events": g.events,
	}
}
