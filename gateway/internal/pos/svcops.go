package pos

// 包房服务：员工代下单 / 店内扫码点单（离线）、呼叫、呼叫完成。
// 离线点单按网关缓存的门店菜单报价（门店价、售罄），记本地账单明细，按档口在本地打印出品单；
// 恢复后重放，云端按同一路径写账、拆出品单但不再打印（标记已由网关打印），并核对总额。

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"sort"
	"strconv"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/printer"
)

type PlaceReq struct {
	SessionID      cmdlog.ID     `json:"sessionId"`
	SessionRef     string        `json:"sessionRef"`
	RoomID         cmdlog.ID     `json:"roomId"`
	Lines          []cmdlog.Line `json:"lines"`
	Remark         string        `json:"remark"`
	IdempotencyKey string        `json:"idempotencyKey"`
}

// SvcPlace 员工代下单（channel STAFF，在线转发 / 离线本地）
func (p *POS) SvcPlace(bearer string, r PlaceReq) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	s := p.findSession(p.db, r.SessionRef, int64(r.SessionID))
	return p.place(bearer, s, r, "STAFF")
}

func (p *POS) place(bearer string, s *opSession, r PlaceReq, channel string) (any, error) {
	if len(r.Lines) == 0 {
		return nil, perr(400, "点单不能为空")
	}
	for _, l := range r.Lines {
		if l.SkuID == 0 || l.Quantity < 1 || l.Quantity > p.ops.MaxQuantity {
			return nil, perr(400, "每行数量 1–%d", p.ops.MaxQuantity)
		}
	}
	if s == nil || !s.Open {
		return nil, perr(409, "会话不在消费中（网关本地）")
	}
	key := r.IdempotencyKey
	if key == "" {
		key = clock.NewUUIDv7(p.clock.NowMs())
	}
	var dup int
	if p.db.QueryRow(`SELECT 1 FROM svc_orders WHERE key=?`, key).Scan(&dup) == nil {
		return p.svcOrderView(key, "DUPLICATE"), nil
	}
	if channel == "STAFF" && p.online() && s.CloudID != 0 {
		data, err := p.forwardAs(bearer, "POST", "/service/order/place", map[string]any{"sessionId": s.CloudID,
			"lines": r.Lines, "remark": r.Remark, "idempotencyKey": key})
		if err == nil {
			if err := p.mirrorSvcOrder(data, key, s); err != nil {
				return nil, err
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("点单", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if s.Ref == "" {
		return nil, perr(409, "该会话断网前没有同步到网关，断网时不能点单")
	}
	if st, err := loadSession(p.db, s.Ref); err != nil || st.Status != "OPEN" {
		return nil, perr(409, "账单已结账，不能再点单")
	}
	type priced struct {
		sku *menuSku
		qty int
	}
	var lines []priced
	var total int64
	for _, l := range r.Lines {
		sku, ok := p.sku(int64(l.SkuID))
		if !ok {
			return nil, perr(404, "商品不在网关缓存的门店菜单里：%d", int64(l.SkuID))
		}
		if sku.SoldOut {
			return nil, perr(409, "已售罄：%s（%s）", sku.ProductName, sku.SpecName)
		}
		lines = append(lines, priced{sku, l.Quantity})
		total += sku.Price * int64(l.Quantity)
	}
	cmd := p.newOpCommand(CmdSvcOrder, key, true, s)
	cmd.Lines, cmd.Remark, cmd.Channel, cmd.ExpectedAmount = r.Lines, r.Remark, channel, &total
	now := cmd.OccurredAtMs
	linesJSON, _ := json.Marshal(r.Lines)
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		if _, err := tx.Exec(`INSERT INTO svc_orders(key, cloud_id, session_ref, cloud_session_id, room_id, channel, total, lines, remark, at_ms, offline)
			VALUES(?,NULL,?,?,?,?,?,?,?,?,1)`, key, s.Ref, nullInt(s.CloudID), s.RoomID, channel, total, string(linesJSON), r.Remark, now); err != nil {
			return err
		}
		for i, l := range lines {
			if _, err := tx.Exec(`INSERT INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
				VALUES(?,?, 'PRODUCT', ?,?,?,?,?,1)`, fmt.Sprintf("svc:%s:%d", key, i+1), s.Ref,
				l.sku.ProductName+"（"+l.sku.SpecName+"）", l.qty, l.sku.Price, l.sku.Price*int64(l.qty), now); err != nil {
				return err
			}
		}
		return nil
	}); err != nil {
		return nil, err
	}
	// 出品单：按档口拆分，在本地打印（NONE 档口不出单）
	byStation := map[string][]string{}
	for _, l := range lines {
		if l.sku.Station == "" || l.sku.Station == "NONE" {
			continue
		}
		byStation[l.sku.Station] = append(byStation[l.sku.Station], fmt.Sprintf("%s（%s） × %d", l.sku.ProductName, l.sku.SpecName, l.qty))
	}
	stations := make([]string, 0, len(byStation))
	for st := range byStation {
		stations = append(stations, st)
	}
	sort.Strings(stations)
	for _, st := range stations {
		// 同一点单键 + 档口只打一张（G3）：云端经设备通道下发的同键出品单先到过则不再打印
		if !p.claimTicket(key, st, "LOCAL", ticketMsgID(key, st)) {
			p.log("离线出品单 %s（%s）云端已下发打印过，不重复打印", key, st)
			continue
		}
		dev := p.stationPrinter(st)
		head := fmt.Sprintf("包房 %d｜%s｜离线单 %s", s.RoomID, map[string]string{"GUEST": "扫码", "STAFF": "代下单"}[channel], key)
		body := append([]string{head}, byStation[st]...)
		if r.Remark != "" {
			body = append(body, "备注："+r.Remark)
		}
		p.print(dev, printer.Job{MsgID: ticketMsgID(key, st), Title: "出品单 " + st, Lines: body})
	}
	p.log("离线点单：会话 %s 总额 %d（%s）", s.Ref, total, channel)
	return p.svcOrderView(key, "OFFLINE"), nil
}

// mirrorSvcOrder 在线点单结果写本地镜像：点单 + 账单明细（键与云端账单一致 svc:点单号:行号）
func (p *POS) mirrorSvcOrder(data json.RawMessage, key string, s *opSession) error {
	var v struct {
		Order struct {
			ID          cloud.FlexInt `json:"id"`
			Channel     string        `json:"channel"`
			TotalAmount int64         `json:"totalAmount"`
		} `json:"order"`
		Lines []struct {
			LineNo      int    `json:"lineNo"`
			ProductName string `json:"productName"`
			SpecName    string `json:"specName"`
			Quantity    int    `json:"quantity"`
			UnitPrice   int64  `json:"unitPrice"`
			Amount      int64  `json:"amount"`
		} `json:"lines"`
	}
	if err := json.Unmarshal(data, &v); err != nil {
		return err
	}
	cmd := p.newOpCommand(CmdSvcOrder, key, false, s)
	cmd.Channel, cmd.ExpectedAmount = v.Order.Channel, &v.Order.TotalAmount
	return p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
		if _, err := tx.Exec(`INSERT OR IGNORE INTO svc_orders(key, cloud_id, session_ref, cloud_session_id, room_id, channel, total, lines, remark, at_ms, offline)
			VALUES(?,?,?,?,?,?,?,?,NULL,?,0)`, key, int64(v.Order.ID), s.Ref, nullInt(s.CloudID), s.RoomID, v.Order.Channel,
			v.Order.TotalAmount, string(data), cmd.OccurredAtMs); err != nil {
			return err
		}
		if s.Ref == "" {
			return nil
		}
		for _, l := range v.Lines {
			if _, err := tx.Exec(`INSERT OR IGNORE INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
				VALUES(?,?, 'PRODUCT', ?,?,?,?,?,0)`, fmt.Sprintf("svc:%d:%d", int64(v.Order.ID), l.LineNo), s.Ref,
				l.ProductName+"（"+l.SpecName+"）", l.Quantity, l.UnitPrice, l.Amount, cmd.OccurredAtMs); err != nil {
				return err
			}
		}
		return nil
	})
}

func (p *POS) svcOrderView(key, mode string) map[string]any {
	var cid sql.NullInt64
	var sref, channel, lines string
	var total, at int64
	_ = p.db.QueryRow(`SELECT cloud_id, session_ref, channel, total, lines, at_ms FROM svc_orders WHERE key=?`, key).
		Scan(&cid, &sref, &channel, &total, &lines, &at)
	var id any = key
	if cid.Valid {
		id = strconv.FormatInt(cid.Int64, 10)
	}
	return map[string]any{"order": map[string]any{"id": id, "key": key, "sessionRef": sref, "channel": channel,
		"totalAmount": total, "placedAtUtc": at}, "lines": json.RawMessage(lines), "mode": mode}
}

// ==================== 呼叫 ====================

type CallReq struct {
	SessionID  cmdlog.ID `json:"sessionId"`
	SessionRef string    `json:"sessionRef"`
	CallType   string    `json:"callType"`
	Note       string    `json:"note"`
}

var callTypes = map[string]bool{"WATER": true, "BILL": true, "WAITER": true, "TECHNICIAN": true, "OTHER": true}

// SvcCallCreate 员工代登记呼叫：同一会话同一类型同时只有一个未完成的（连按返回同一条）
func (p *POS) SvcCallCreate(bearer string, r CallReq) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if !callTypes[r.CallType] {
		return nil, perr(400, "呼叫类型不正确：%s", r.CallType)
	}
	s := p.findSession(p.db, r.SessionRef, int64(r.SessionID))
	if s == nil || !s.Open {
		return nil, perr(409, "会话不在消费中（网关本地）")
	}
	if p.online() && s.CloudID != 0 {
		data, err := p.forwardAs(bearer, "POST", "/service/call/create", map[string]any{"sessionId": s.CloudID,
			"callType": r.CallType, "note": r.Note})
		if err == nil {
			var c struct {
				ID     cloud.FlexInt `json:"id"`
				Status string        `json:"status"`
			}
			if json.Unmarshal(data, &c) == nil {
				ref := fmt.Sprintf("cloud:%d", int64(c.ID))
				cmd := p.newOpCommand(CmdSvcCall, ref+":"+clock.NewUUIDv7(p.clock.NowMs()), false, s)
				cmd.CallRef, cmd.CallID, cmd.CallType = ref, int64(c.ID), r.CallType
				_ = p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
					_, err := tx.Exec(`INSERT OR IGNORE INTO svc_calls(ref, cloud_id, session_ref, cloud_session_id, room_id, call_type, note, status, at_ms, offline, channel)
						VALUES(?,?,?,?,?,?,?,?,?,0,'STAFF')`, ref, int64(c.ID), s.Ref, nullInt(s.CloudID), s.RoomID, r.CallType, r.Note, c.Status, cmd.OccurredAtMs)
					return err
				})
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("呼叫", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if s.Ref == "" {
		return nil, perr(409, "该会话断网前没有同步到网关，断网时不能登记呼叫")
	}
	var existing string
	if p.db.QueryRow(`SELECT ref FROM svc_calls WHERE session_ref=? AND call_type=? AND status IN ('PENDING','ACCEPTED')`,
		s.Ref, r.CallType).Scan(&existing) == nil {
		return p.callView(existing, "DUPLICATE"), nil
	}
	ref, err := p.createLocalCall(s, r.CallType, r.Note, "STAFF")
	if err != nil {
		return nil, err
	}
	return p.callView(ref, "OFFLINE"), nil
}

// createLocalCall 离线登记一条呼叫（本地 + 命令日志，恢复后重放 SVC_CALL，幂等键 = 本地编号）
func (p *POS) createLocalCall(s *opSession, callType, note, channel string) (string, error) {
	ref := clock.NewUUIDv7(p.clock.NowMs())
	cmd := p.newOpCommand(CmdSvcCall, ref, true, s)
	cmd.CallRef, cmd.CallType, cmd.Note, cmd.Channel = ref, callType, note, channel
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		_, err := tx.Exec(`INSERT INTO svc_calls(ref, cloud_id, session_ref, cloud_session_id, room_id, call_type, note, status, at_ms, offline, channel)
			VALUES(?,NULL,?,?,?,?,?,'PENDING',?,1,?)`, ref, s.Ref, nullInt(s.CloudID), s.RoomID, callType, note, cmd.OccurredAtMs, channel)
		return err
	}); err != nil {
		return "", err
	}
	p.log("离线呼叫：包房 %d %s（%s）", s.RoomID, callType, channel)
	return ref, nil
}

// SvcCallDone 呼叫完成（id = 云端编号或本地编号）
func (p *POS) SvcCallDone(bearer, id string) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	ref, cloudID, status := p.findCall(id)
	if p.online() && (ref == "" || cloudID != 0) {
		cid := id
		if cloudID != 0 {
			cid = strconv.FormatInt(cloudID, 10)
		}
		data, err := p.forwardAs(bearer, "POST", "/service/call/done?id="+cid, nil)
		if err == nil {
			if ref != "" {
				cmd := p.newCommand(CmdSvcCallDone, clock.NewUUIDv7(p.clock.NowMs()), "", false)
				cmd.CallID = cloudID
				_ = p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
					_, err := tx.Exec(`UPDATE svc_calls SET status='DONE', done_at_ms=? WHERE ref=?`, cmd.OccurredAtMs, ref)
					return err
				})
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("呼叫完成", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if ref == "" {
		return nil, perr(404, "呼叫不在网关本地")
	}
	if status == "DONE" {
		return p.callView(ref, "OFFLINE"), nil
	}
	if status == "CANCELLED" {
		return nil, perr(409, "呼叫已撤回")
	}
	cmd := p.newCommand(CmdSvcCallDone, clock.NewUUIDv7(p.clock.NowMs()), "", true)
	if cloudID != 0 {
		cmd.CallID = cloudID
	} else {
		cmd.CallRef = ref
	}
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		_, err := tx.Exec(`UPDATE svc_calls SET status='DONE', done_at_ms=? WHERE ref=?`, cmd.OccurredAtMs, ref)
		return err
	}); err != nil {
		return nil, err
	}
	return p.callView(ref, "OFFLINE"), nil
}

// ActiveCallsLocal 网关本地未完成的呼叫（断网时员工经网关看呼叫列表；字段同云端 /service/call/active）
func (p *POS) ActiveCallsLocal() []map[string]any {
	p.mu.Lock()
	defer p.mu.Unlock()
	rows, err := p.db.Query(`SELECT ref, cloud_id, cloud_session_id, session_ref, room_id, call_type, note, status, at_ms, channel
		FROM svc_calls WHERE status IN ('PENDING','ACCEPTED') ORDER BY at_ms`)
	if err != nil {
		return nil
	}
	defer rows.Close()
	out := []map[string]any{}
	for rows.Next() {
		var ref, sref, callType, status string
		var cid, csid, room sql.NullInt64
		var note, channel sql.NullString
		var at int64
		if rows.Scan(&ref, &cid, &csid, &sref, &room, &callType, &note, &status, &at, &channel) != nil {
			continue
		}
		var id any = ref
		if cid.Valid {
			id = strconv.FormatInt(cid.Int64, 10)
		}
		var sid any = sref
		if csid.Valid {
			sid = strconv.FormatInt(csid.Int64, 10)
		}
		ch := channel.String
		if ch == "" {
			ch = "STAFF"
		}
		out = append(out, map[string]any{"id": id, "ref": ref, "sessionId": sid, "sessionRef": sref,
			"roomId": strconv.FormatInt(room.Int64, 10), "callType": callType, "note": note.String, "channel": ch,
			"status": status, "timedOut": false, "createdAtUtc": at, "mode": "OFFLINE"})
	}
	return out
}

func (p *POS) findCall(id string) (ref string, cloudID int64, status string) {
	var cid sql.NullInt64
	if p.db.QueryRow(`SELECT ref, cloud_id, status FROM svc_calls WHERE ref=?`, id).Scan(&ref, &cid, &status) == nil {
		return ref, cid.Int64, status
	}
	if n, err := strconv.ParseInt(id, 10, 64); err == nil &&
		p.db.QueryRow(`SELECT ref, cloud_id, status FROM svc_calls WHERE cloud_id=?`, n).Scan(&ref, &cid, &status) == nil {
		return ref, cid.Int64, status
	}
	return "", 0, ""
}

func (p *POS) callView(ref, mode string) map[string]any {
	var cid sql.NullInt64
	var callType, status string
	var at int64
	_ = p.db.QueryRow(`SELECT cloud_id, call_type, status, at_ms FROM svc_calls WHERE ref=?`, ref).Scan(&cid, &callType, &status, &at)
	var id any = ref
	if cid.Valid {
		id = strconv.FormatInt(cid.Int64, 10)
	}
	return map[string]any{"id": id, "ref": ref, "callType": callType, "status": status, "createdAtUtc": at, "mode": mode}
}

// MenuCached 网关缓存的门店菜单（断网时点单页用）
func (p *POS) MenuCached() json.RawMessage {
	var raw json.RawMessage
	p.loadCatalog("service.menu", &raw)
	return raw
}

// CatalogCached 网关缓存的服务项目 / 技师
func (p *POS) CatalogCached(kind string) json.RawMessage {
	var raw json.RawMessage
	p.loadCatalog(kind, &raw)
	return raw
}
