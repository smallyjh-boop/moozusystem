package pos

// 云端会话镜像（H1）：在线时定期拉取本店全部未结会话（含云端后台开台的）与断网计价配置，写进与本地会话相同的表。
// 断网后镜像会话与经本网关开台的会话一视同仁：加单、派钟、点单、呼叫、结账收现金。
//
// 会话引用：经本网关开台的沿用开台幂等键（UUIDv7）；云端开台的用 "c<云端会话编号>"（UUID 含连字符，不会冲突），
// 重放时云端按编号定位（EdgeSyncService.resolveSession）。
// 只在"在线且没有待重放命令"时执行，此时云端是唯一权威：明细、收款、占用段整体替换，云端已结 / 取消 / 并房的会话在本地关闭。

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"time"

	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
)

type dbq interface {
	queryer
	Query(query string, args ...any) (*sql.Rows, error)
}

type snapPricing struct {
	// Mode RULE 门店绑定的已发布规则 / HOURLY 门店没绑定规则、按云端配置的每小时单价
	Mode           string           `json:"mode"`
	RuleID         string           `json:"ruleId"`
	Timezone       string           `json:"timezone"`
	Currency       string           `json:"currency"`
	RuleSets       []string         `json:"ruleSets"`
	DefaultPerHour int64            `json:"defaultPerHour"`
	PerHour        map[string]int64 `json:"perHour"`
}

type clockPolicy struct {
	EarlyChargeMode        string `json:"earlyChargeMode"`
	EarlyToleranceMinutes  int64  `json:"earlyToleranceMinutes"`
	RequireCustomerConfirm bool   `json:"requireCustomerConfirm"`
	ConfirmTTLMinutes      int64  `json:"confirmTtlMinutes"`
	SeatAllowConcurrent    bool   `json:"seatAllowConcurrent"`
}

type snapRoom struct {
	ID       cloud.FlexInt `json:"id"`
	RoomNo   string        `json:"roomNo"`
	Name     string        `json:"name"`
	RoomType string        `json:"roomType"`
	Status   int           `json:"status"`
}

type snapSession struct {
	ID               cloud.FlexInt   `json:"id"`
	IdempotencyKey   string          `json:"idempotencyKey"`
	Status           string          `json:"status"`
	GuestCount       int             `json:"guestCount"`
	OpenedAtMs       int64           `json:"openedAtMs"`
	RoomID           cloud.FlexInt   `json:"roomId"`
	RoomType         string          `json:"roomType"`
	MergedSessionIDs []cloud.FlexInt `json:"mergedSessionIds"`
	Segments         []struct {
		SessionID cloud.FlexInt  `json:"sessionId"`
		RoomID    cloud.FlexInt  `json:"roomId"`
		RoomType  string         `json:"roomType"`
		StartUs   cloud.FlexInt  `json:"startUs"`
		EndUs     *cloud.FlexInt `json:"endUs"`
	} `json:"segments"`
	BillID     cloud.FlexInt `json:"billId"`
	AmountDue  cloud.FlexInt `json:"amountDue"`
	PaidAmount cloud.FlexInt `json:"paidAmount"`
	Items      []struct {
		ID             cloud.FlexInt `json:"id"`
		IdempotencyKey string        `json:"idempotencyKey"`
		ItemType       string        `json:"itemType"`
		Name           string        `json:"name"`
		Quantity       int           `json:"quantity"`
		UnitPrice      cloud.FlexInt `json:"unitPrice"`
		Amount         cloud.FlexInt `json:"amount"`
		ReversesItemID cloud.FlexInt `json:"reversesItemId"`
		CreatedAtMs    int64         `json:"createdAtMs"`
		Offline        bool          `json:"offline"`
	} `json:"items"`
	Payments []struct {
		ID             cloud.FlexInt `json:"id"`
		IdempotencyKey string        `json:"idempotencyKey"`
		Method         string        `json:"method"`
		Amount         cloud.FlexInt `json:"amount"`
		PaidAtMs       int64         `json:"paidAtMs"`
		Offline        bool          `json:"offline"`
	} `json:"payments"`
	Member *struct {
		ID     cloud.FlexInt `json:"id"`
		Member bool          `json:"member"`
		Level  string        `json:"level"`
	} `json:"member"`
	Deposits []struct {
		ReservationID cloud.FlexInt `json:"reservationId"`
		Amount        cloud.FlexInt `json:"amount"`
	} `json:"deposits"`
	ClockOrders []cloudOrder `json:"clockOrders"`
	Orders      []struct {
		ID             cloud.FlexInt   `json:"id"`
		IdempotencyKey string          `json:"idempotencyKey"`
		Channel        string          `json:"channel"`
		TotalAmount    cloud.FlexInt   `json:"totalAmount"`
		RoomID         cloud.FlexInt   `json:"roomId"`
		PlacedAtMs     int64           `json:"placedAtMs"`
		Lines          json.RawMessage `json:"lines"`
	} `json:"orders"`
}

type snapshot struct {
	Pricing     json.RawMessage `json:"pricing"`
	ClockPolicy json.RawMessage `json:"clockPolicy"`
	Rooms       json.RawMessage `json:"rooms"`
	Sessions    []snapSession   `json:"sessions"`
	Calls       []struct {
		ID          cloud.FlexInt `json:"id"`
		SessionID   cloud.FlexInt `json:"sessionId"`
		RoomID      cloud.FlexInt `json:"roomId"`
		CallType    string        `json:"callType"`
		Note        string        `json:"note"`
		Channel     string        `json:"channel"`
		Status      string        `json:"status"`
		CreatedAtMs int64         `json:"createdAtMs"`
	} `json:"calls"`
}

// 目录缓存里的断网收银配置
const (
	catalogPricing     = "pricing"
	catalogClockPolicy = "clock.policy"
	catalogRooms       = "store.rooms"
	catalogMirror      = "mirror" // 只用 fetched_at_ms：最近一次会话镜像成功的时间
)

// mirrorCloud 拉取会话快照并写入本地（调用方持有 p.mu，且 canForward）。没有持有租约时跳过
func (p *POS) mirrorCloud() error {
	ok, token := p.leaseToken()
	if !ok {
		return errors.New("未持有门店租约")
	}
	data, _, err := p.cloud.Call("GET", "/edge/sync/snapshot", true, token, nil)
	if err != nil {
		return err
	}
	var snap snapshot
	if err := json.Unmarshal(data, &snap); err != nil {
		return fmt.Errorf("会话快照解析失败：%w", err)
	}
	if len(snap.Pricing) == 0 || string(snap.Pricing) == "null" {
		return errors.New("会话快照不完整") // 宁可保留上次镜像，也不能把本地会话误关
	}
	return p.applySnapshot(&snap)
}

func (p *POS) applySnapshot(snap *snapshot) error {
	tx, err := p.db.Begin()
	if err != nil {
		return err
	}
	defer tx.Rollback()
	now := p.clock.NowMs()
	keep := map[string]bool{}
	seenOrders := map[int64]bool{}
	for i := range snap.Sessions {
		s := &snap.Sessions[i]
		ref, err := p.mirrorSession(tx, s, now)
		if err != nil {
			return fmt.Errorf("镜像会话 %d：%w", int64(s.ID), err)
		}
		keep[ref] = true
		for _, o := range s.ClockOrders {
			seenOrders[int64(o.ID)] = true
		}
	}
	if err := p.closeGone(tx, keep, seenOrders, now); err != nil {
		return err
	}
	if err := mirrorCalls(tx, snap, now); err != nil {
		return err
	}
	for kind, payload := range map[string]json.RawMessage{catalogPricing: snap.Pricing, catalogClockPolicy: snap.ClockPolicy,
		catalogRooms: snap.Rooms, catalogMirror: json.RawMessage("{}")} {
		if err := saveCatalogTx(tx, kind, payload, now); err != nil {
			return err
		}
	}
	if err := tx.Commit(); err != nil {
		return err
	}
	if _, err := p.pricer(p.db); err != nil && err.Error() != p.pricingErr {
		p.pricingErr = err.Error()
		p.log("断网计价不可用（断网时将拒绝结账）：%v", err)
	} else if err == nil {
		p.pricingErr = ""
	}
	return nil
}

func (p *POS) mirrorSession(tx *sql.Tx, s *snapSession, now int64) (string, error) {
	id := int64(s.ID)
	var ref string
	if tx.QueryRow(`SELECT ref FROM sessions WHERE cloud_id=?`, id).Scan(&ref) != nil {
		// 经本网关开台、但还没回填云端编号（在线开台超时其实已成功）的会话按幂等键认
		if tx.QueryRow(`SELECT ref FROM sessions WHERE ref=? AND cloud_id IS NULL`, s.IdempotencyKey).Scan(&ref) != nil {
			ref = "c" + strconv.FormatInt(id, 10)
			p.log("镜像云端会话 %s：包房 %d", ref, int64(s.RoomID))
		}
	}
	var memberID any
	memberOK, level := false, ""
	if s.Member != nil {
		memberID, memberOK, level = int64(s.Member.ID), s.Member.Member, s.Member.Level
	}
	if _, err := tx.Exec(`INSERT INTO sessions(ref, room_id, room_type, guest_count, status, cloud_id, cloud_bill_id, opened_at_ms,
		amount_due, paid, offline, member_id, member_ok, member_level) VALUES(?,?,?,?,?,?,?,?,?,?,0,?,?,?)
		ON CONFLICT(ref) DO UPDATE SET room_id=excluded.room_id, room_type=excluded.room_type, guest_count=excluded.guest_count,
		status=excluded.status, cloud_id=excluded.cloud_id, cloud_bill_id=excluded.cloud_bill_id, opened_at_ms=excluded.opened_at_ms,
		amount_due=excluded.amount_due, paid=excluded.paid, member_id=excluded.member_id, member_ok=excluded.member_ok,
		member_level=excluded.member_level`,
		ref, int64(s.RoomID), s.RoomType, s.GuestCount, s.Status, id, nullInt(int64(s.BillID)), s.OpenedAtMs,
		int64(s.AmountDue), int64(s.PaidAmount), memberID, boolInt(memberOK), level); err != nil {
		return "", err
	}
	for _, m := range s.MergedSessionIDs {
		if _, err := tx.Exec(`UPDATE sessions SET status='MERGED' WHERE cloud_id=? AND status IN ('OPEN','SETTLING')`, int64(m)); err != nil {
			return "", err
		}
		if _, err := tx.Exec(`INSERT INTO session_merged(cloud_id, session_ref) VALUES(?,?)
			ON CONFLICT(cloud_id) DO UPDATE SET session_ref=excluded.session_ref`, int64(m), ref); err != nil {
			return "", err
		}
		// 并入会话的呼叫随主会话走（明细、钟单、点单在下面整体按主会话重写）
		if _, err := tx.Exec(`UPDATE svc_calls SET session_ref=? WHERE cloud_session_id=?`, ref, int64(m)); err != nil {
			return "", err
		}
	}
	for _, table := range []string{"session_segments", "items", "payments", "session_deposits"} {
		if _, err := tx.Exec(`DELETE FROM `+table+` WHERE session_ref=?`, ref); err != nil {
			return "", err
		}
	}
	for _, g := range s.Segments {
		var end any
		if g.EndUs != nil {
			end = int64(*g.EndUs)
		}
		group := int64(g.SessionID) // 0 = 主会话；并入的会话各成一组，分开计价
		if g.SessionID == s.ID {
			group = 0
		}
		if _, err := tx.Exec(`INSERT INTO session_segments(session_ref, room_id, room_type, start_us, end_us, group_id) VALUES(?,?,?,?,?,?)`,
			ref, int64(g.RoomID), g.RoomType, int64(g.StartUs), end, group); err != nil {
			return "", err
		}
	}
	types := map[int64]string{}
	for _, it := range s.Items {
		types[int64(it.ID)] = it.ItemType
	}
	for _, it := range s.Items {
		base := it.ItemType
		if t := types[int64(it.ReversesItemID)]; it.ItemType == "VOID" && t != "" {
			base = t
		}
		key := it.IdempotencyKey
		if key == "" {
			key = "cloud:" + strconv.FormatInt(int64(it.ID), 10)
		}
		// 键相同但原来记在别的会话上（并房）的行由 REPLACE 移过来
		if _, err := tx.Exec(`INSERT OR REPLACE INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline, base_type)
			VALUES(?,?,?,?,?,?,?,?,?,?)`, key, ref, it.ItemType, it.Name, it.Quantity, int64(it.UnitPrice), int64(it.Amount),
			it.CreatedAtMs, boolInt(it.Offline), base); err != nil {
			return "", err
		}
	}
	for _, pay := range s.Payments {
		key := pay.IdempotencyKey
		if key == "" {
			key = "cloud:" + strconv.FormatInt(int64(pay.ID), 10)
		}
		if _, err := tx.Exec(`INSERT OR REPLACE INTO payments(key, session_ref, method, amount, at_ms, offline) VALUES(?,?,?,?,?,?)`,
			key, ref, pay.Method, int64(pay.Amount), pay.PaidAtMs, boolInt(pay.Offline)); err != nil {
			return "", err
		}
	}
	for _, d := range s.Deposits {
		if _, err := tx.Exec(`INSERT OR REPLACE INTO session_deposits(reservation_id, session_ref, amount, applied) VALUES(?,?,?,0)`,
			int64(d.ReservationID), ref, int64(d.Amount)); err != nil {
			return "", err
		}
	}
	for i := range s.ClockOrders {
		if err := upsertOrderFromCloud(tx, &s.ClockOrders[i], ref, nil); err != nil {
			return "", err
		}
	}
	for _, o := range s.Orders {
		// 点单按云端幂等键镜像（G2）：顾客在线点单其实已成功（只是超时）、断网后又经网关用同一键下单时，识别为重复
		if o.IdempotencyKey == "" {
			continue
		}
		if _, err := tx.Exec(`INSERT INTO svc_orders(key, cloud_id, session_ref, cloud_session_id, room_id, channel, total, lines, remark, at_ms, offline)
			VALUES(?,?,?,?,?,?,?,?,NULL,?,0) ON CONFLICT(key) DO UPDATE SET cloud_id=excluded.cloud_id, session_ref=excluded.session_ref`,
			o.IdempotencyKey, int64(o.ID), ref, id, nullInt(int64(o.RoomID)), o.Channel, int64(o.TotalAmount), string(o.Lines),
			o.PlacedAtMs); err != nil {
			return "", err
		}
	}
	return ref, nil
}

// closeGone 快照里没有的会话 / 钟单：云端已结清、取消或并房，本地随之关闭
func (p *POS) closeGone(tx *sql.Tx, keep map[string]bool, seenOrders map[int64]bool, now int64) error {
	rows, err := tx.Query(`SELECT ref, cloud_id, room_id FROM sessions WHERE status IN ('OPEN','SETTLING')`)
	if err != nil {
		return err
	}
	type row struct {
		ref   string
		cloud sql.NullInt64
		room  int64
	}
	var gone []row
	for rows.Next() {
		var r row
		if rows.Scan(&r.ref, &r.cloud, &r.room) == nil && !keep[r.ref] {
			gone = append(gone, r)
		}
	}
	rows.Close()
	for _, r := range gone {
		status := "CLOSED"
		if !r.cloud.Valid {
			// 没有云端编号：离线开台的命令被云端拒绝（已进离线日报 / 异常，人工处理），本地不再占用包房
			var state string
			if tx.QueryRow(`SELECT state FROM command_log WHERE idem_key=?`, r.ref).Scan(&state) != nil || state != cmdlog.Rejected {
				continue
			}
			status = "REJECTED"
		}
		if _, err := tx.Exec(`UPDATE sessions SET status=? WHERE ref=?`, status, r.ref); err != nil {
			return err
		}
		if err := endSegments(tx, r.ref, now); err != nil {
			return err
		}
		p.log("会话 %s（包房 %d）云端已结束，本地关闭（%s）", r.ref, r.room, status)
	}
	orows, err := tx.Query(`SELECT ref, cloud_id FROM clock_orders WHERE status IN ('DISPATCHED','IN_SERVICE') AND cloud_id IS NOT NULL`)
	if err != nil {
		return err
	}
	var stale []string
	for orows.Next() {
		var ref string
		var id int64
		if orows.Scan(&ref, &id) == nil && !seenOrders[id] {
			stale = append(stale, ref)
		}
	}
	orows.Close()
	for _, ref := range stale {
		if _, err := tx.Exec(`UPDATE clock_orders SET status='FINISHED', finished_at_ms=COALESCE(finished_at_ms, ?) WHERE ref=?`, now, ref); err != nil {
			return err
		}
	}
	return nil
}

func endSegments(tx *sql.Tx, ref string, atMs int64) error {
	_, err := tx.Exec(`UPDATE session_segments SET end_us=? WHERE session_ref=? AND end_us IS NULL`, atMs*1000, ref)
	return err
}

// mirrorCalls 云端未完成的呼叫：断网后员工经网关的呼叫列表仍能看到并完成
func mirrorCalls(tx *sql.Tx, snap *snapshot, now int64) error {
	seen := map[int64]bool{}
	for _, c := range snap.Calls {
		id := int64(c.ID)
		seen[id] = true
		var ref string
		if tx.QueryRow(`SELECT ref FROM svc_calls WHERE cloud_id=?`, id).Scan(&ref) == nil {
			if _, err := tx.Exec(`UPDATE svc_calls SET status=? WHERE ref=?`, c.Status, ref); err != nil {
				return err
			}
			continue
		}
		s := findSessionTx(tx, "", int64(c.SessionID))
		if s == nil || s.Ref == "" {
			continue
		}
		if _, err := tx.Exec(`INSERT OR IGNORE INTO svc_calls(ref, cloud_id, session_ref, cloud_session_id, room_id, call_type, note, status, at_ms, offline, channel)
			VALUES(?,?,?,?,?,?,?,?,?,0,?)`, "cloud:"+strconv.FormatInt(id, 10), id, s.Ref, int64(c.SessionID), nullInt(int64(c.RoomID)),
			c.CallType, c.Note, c.Status, c.CreatedAtMs, c.Channel); err != nil {
			return err
		}
	}
	rows, err := tx.Query(`SELECT ref, cloud_id FROM svc_calls WHERE status IN ('PENDING','ACCEPTED') AND cloud_id IS NOT NULL`)
	if err != nil {
		return err
	}
	var done []string
	for rows.Next() {
		var ref string
		var id int64
		if rows.Scan(&ref, &id) == nil && !seen[id] {
			done = append(done, ref)
		}
	}
	rows.Close()
	for _, ref := range done {
		if _, err := tx.Exec(`UPDATE svc_calls SET status='DONE', done_at_ms=? WHERE ref=?`, now, ref); err != nil {
			return err
		}
	}
	return nil
}

// catalogAge 目录缓存距今多久；没有返回 false
func (p *POS) catalogAge(q queryer, kind string) (time.Duration, bool) {
	var at int64
	if q.QueryRow(`SELECT fetched_at_ms FROM catalog WHERE kind=?`, kind).Scan(&at) != nil {
		return 0, false
	}
	return time.Duration(p.clock.NowMs()-at) * time.Millisecond, true
}

// roomType 包房房型：以云端同步的为准（配置里的可能过期），没同步过用配置
func (p *POS) roomType(roomID int64) (string, bool) {
	var rooms []snapRoom
	if loadCatalogFrom(p.db, catalogRooms, &rooms) {
		for _, r := range rooms {
			if int64(r.ID) == roomID {
				return r.RoomType, r.Status == 0
			}
		}
	}
	t, ok := p.rooms[roomID]
	return t, ok
}

// policy 钟房配置：没同步过时按默认（提前下钟收整钟）
func (p *POS) policy(q queryer) clockPolicy {
	c := clockPolicy{EarlyChargeMode: "FULL", EarlyToleranceMinutes: 5, RequireCustomerConfirm: p.ops.RequireCustomerConfirm,
		ConfirmTTLMinutes: int64(p.ops.ExtensionConfirmTTL / time.Minute)}
	loadCatalogFrom(q, catalogClockPolicy, &c)
	return c
}
