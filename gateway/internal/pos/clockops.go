package pos

// 钟房：派钟（轮钟 / 点钟）、上钟、加钟（发起 / 顾客确认）、下钟、排钟（上班 / 休息 / 下班）、看板、技师"我的钟"、到点提醒。
//
// 离线加钟的顾客确认：网关本地生成一次性确认码（与云端令牌同格式，库里只存摘要），技师端照常显示二维码，
// 二维码内容是店内网关的确认页（ConfirmURL + 码）；顾客手机连店内 Wi-Fi 扫码确认（POST /admin-api/clock/customer/extension/confirm）。
// 顾客没连店内 Wi-Fi 时无法确认：加钟不生效、不计费（与云端"未确认不计费"一致）。恢复后重放"发起 + 确认"两条命令，
// 云端按网关记录的确认时间确认（渠道 GATEWAY），有效期判断与网关一致。

import (
	"crypto/rand"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"strconv"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/printer"
)

// 命令类型（与后端 EdgeStoreOpsReplayer 一致）
const (
	CmdClockDispatch = "CLOCK_DISPATCH"
	CmdClockStart    = "CLOCK_START"
	CmdClockExtend   = "CLOCK_EXTEND"
	CmdClockConfirm  = "CLOCK_CONFIRM"
	CmdClockFinish   = "CLOCK_FINISH"
	CmdClockWork     = "CLOCK_WORK"
	CmdSvcOrder      = "SVC_ORDER"
	CmdSvcCall       = "SVC_CALL"
	CmdSvcCallDone   = "SVC_CALL_DONE"
)

// 钟单状态（与云端一致）
const (
	orderDispatched = "DISPATCHED"
	orderInService  = "IN_SERVICE"
	orderFinished   = "FINISHED"
	orderCancelled  = "CANCELLED"
)

// cloudOrder 云端钟单（ClockOrderDO 的 JSON）
type cloudOrder struct {
	ID              cloud.FlexInt `json:"id"`
	SessionID       cloud.FlexInt `json:"sessionId"`
	RoomID          cloud.FlexInt `json:"roomId"`
	SeatID          cloud.FlexInt `json:"seatId"`
	TechnicianID    cloud.FlexInt `json:"technicianId"`
	ItemID          cloud.FlexInt `json:"itemId"`
	ItemName        string        `json:"itemName"`
	ItemPrice       int64         `json:"itemPrice"`
	DurationMinutes int           `json:"durationMinutes"`
	DispatchType    string        `json:"dispatchType"`
	Status          string        `json:"status"`
	ExtensionUnits  int           `json:"extensionUnits"`
	DispatchedAtUtc *int64        `json:"dispatchedAtUtc"`
	StartedAtUtc    *int64        `json:"startedAtUtc"`
	PlannedEndAtUtc *int64        `json:"plannedEndAtUtc"`
	FinishedAtUtc   *int64        `json:"finishedAtUtc"`
	BillAmount      *int64        `json:"billAmount"`
	IdempotencyKey  string        `json:"idempotencyKey"`
}

// clockOrder 本地钟单
type clockOrder struct {
	Ref            string
	CloudID        int64
	SessionRef     string
	CloudSessionID int64
	RoomID         int64
	SeatID         int64
	TechnicianID   int64
	ItemID         int64
	ItemName       string
	ItemPrice      int64
	Duration       int
	DispatchType   string
	Status         string
	Units          int
	DispatchedAt   int64
	StartedAt      *int64
	PlannedEnd     *int64
	FinishedAt     *int64
	BillAmount     *int64
	Offline        bool
}

const orderCols = `ref, cloud_id, session_ref, cloud_session_id, room_id, seat_id, technician_id, item_id, item_name, item_price,
	duration_minutes, dispatch_type, status, extension_units, dispatched_at_ms, started_at_ms, planned_end_ms, finished_at_ms,
	bill_amount, offline`

func scanOrder(row interface{ Scan(...any) error }) (*clockOrder, error) {
	o := &clockOrder{}
	var cid, csid, room sql.NullInt64
	var off int
	err := row.Scan(&o.Ref, &cid, &o.SessionRef, &csid, &room, &o.SeatID, &o.TechnicianID, &o.ItemID, &o.ItemName,
		&o.ItemPrice, &o.Duration, &o.DispatchType, &o.Status, &o.Units, &o.DispatchedAt, &o.StartedAt, &o.PlannedEnd,
		&o.FinishedAt, &o.BillAmount, &off)
	if err != nil {
		return nil, err
	}
	o.CloudID, o.CloudSessionID, o.RoomID, o.Offline = cid.Int64, csid.Int64, room.Int64, off == 1
	return o, nil
}

// findOrder 按本地编号或云端编号（字符串）找钟单
func (p *POS) findOrder(q queryer, key string) *clockOrder {
	o, err := scanOrder(q.QueryRow(`SELECT `+orderCols+` FROM clock_orders WHERE ref=?`, key))
	if err == nil {
		return o
	}
	if id, perr := strconv.ParseInt(key, 10, 64); perr == nil {
		if o, err := scanOrder(q.QueryRow(`SELECT `+orderCols+` FROM clock_orders WHERE cloud_id=?`, id)); err == nil {
			return o
		}
	}
	return nil
}

func plannedEnd(startMs int64, duration, units int) int64 {
	return startMs + int64(duration)*int64(1+units)*60_000
}

// orderView 给收银台 / 技师端的钟单视图（字段与云端 ClockOrderDO 一致；离线钟单 id = 本地编号）
func orderView(o *clockOrder, mode string) map[string]any {
	var id any = o.Ref
	if o.CloudID != 0 {
		id = strconv.FormatInt(o.CloudID, 10)
	}
	return map[string]any{"id": id, "ref": o.Ref, "cloudId": nullInt(o.CloudID), "sessionId": nullInt(o.CloudSessionID),
		"sessionRef": o.SessionRef, "roomId": nullInt(o.RoomID), "seatId": o.SeatID, "technicianId": o.TechnicianID,
		"itemId": o.ItemID, "itemName": o.ItemName, "itemPrice": o.ItemPrice, "durationMinutes": o.Duration,
		"dispatchType": o.DispatchType, "status": o.Status, "extensionUnits": o.Units, "dispatchedAtUtc": o.DispatchedAt,
		"startedAtUtc": o.StartedAt, "plannedEndAtUtc": o.PlannedEnd, "finishedAtUtc": o.FinishedAt,
		"billAmount": o.BillAmount, "offline": o.Offline, "mode": mode}
}

// upsertOrderFromCloud 在线转发成功后把云端钟单写进本地镜像（ref = 云端幂等键）；sessionRef 为空时按云端会话编号找本地会话
func upsertOrderFromCloud(tx *sql.Tx, co *cloudOrder, sessionRef string, dispatchedAt *int64) error {
	ref := co.IdempotencyKey
	if ref == "" {
		ref = fmt.Sprintf("cloud:%d", int64(co.ID))
	}
	if sessionRef == "" {
		if s := findSessionTx(tx, "", int64(co.SessionID)); s != nil {
			sessionRef = s.Ref
		}
	}
	at := int64(0)
	if co.DispatchedAtUtc != nil {
		at = *co.DispatchedAtUtc
	} else if dispatchedAt != nil {
		at = *dispatchedAt
	}
	_, err := tx.Exec(`INSERT INTO clock_orders(`+orderCols+`) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0)
		ON CONFLICT(ref) DO UPDATE SET cloud_id=excluded.cloud_id, status=excluded.status,
		session_ref=CASE WHEN excluded.session_ref<>'' THEN excluded.session_ref ELSE session_ref END, extension_units=excluded.extension_units,
		started_at_ms=excluded.started_at_ms, planned_end_ms=excluded.planned_end_ms, finished_at_ms=excluded.finished_at_ms,
		bill_amount=excluded.bill_amount`,
		ref, int64(co.ID), sessionRef, nullInt(int64(co.SessionID)), nullInt(int64(co.RoomID)), int64(co.SeatID),
		int64(co.TechnicianID), int64(co.ItemID), co.ItemName, co.ItemPrice, co.DurationMinutes, co.DispatchType, co.Status,
		co.ExtensionUnits, at, co.StartedAtUtc, co.PlannedEndAtUtc, co.FinishedAtUtc, co.BillAmount)
	return err
}

// mirrorOrderResult 在线转发的钟单结果：写本地镜像、技师状态，并记一条已同步命令
func (p *POS) mirrorOrderResult(data json.RawMessage, typ, key string, s *opSession, extra func(cmd *cmdlog.Command, tx *sql.Tx, co *cloudOrder) error) (*cloudOrder, error) {
	var co cloudOrder
	if err := json.Unmarshal(data, &co); err != nil {
		return nil, err
	}
	cmd := p.newOpCommand(typ, key, false, s)
	cmd.ClockRef, cmd.OrderID, cmd.TechnicianID = co.IdempotencyKey, int64(co.ID), int64(co.TechnicianID)
	err := p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
		sref := ""
		if s != nil {
			sref = s.Ref
		}
		if err := upsertOrderFromCloud(tx, &co, sref, nil); err != nil {
			return err
		}
		if extra != nil {
			return extra(cmd, tx, &co)
		}
		return nil
	})
	return &co, err
}

// ==================== 派钟 ====================

type DispatchReq struct {
	SessionID      cmdlog.ID `json:"sessionId"`
	SessionRef     string    `json:"sessionRef"`
	SeatID         cmdlog.ID `json:"seatId"`
	ItemID         cmdlog.ID `json:"itemId"`
	TechnicianID   cmdlog.ID `json:"technicianId"`
	IdempotencyKey string    `json:"idempotencyKey"`
}

// ClockDispatch 派钟：technicianId 为空 = 轮钟（离线按网关本地队列选会做该项目的空闲技师），非空 = 点钟
func (p *POS) ClockDispatch(bearer string, r DispatchReq) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if r.SeatID == 0 || r.ItemID == 0 {
		return nil, perr(400, "派钟必须带客位与服务项目")
	}
	key := r.IdempotencyKey
	if key == "" {
		key = clock.NewUUIDv7(p.clock.NowMs())
	}
	if o := p.findOrder(p.db, key); o != nil {
		return orderView(o, "DUPLICATE"), nil
	}
	s := p.findSession(p.db, r.SessionRef, int64(r.SessionID))
	if s == nil || !s.Open {
		return nil, perr(409, "会话不在消费中（网关本地）")
	}
	if p.online() && s.CloudID != 0 {
		body := map[string]any{"sessionId": s.CloudID, "seatId": int64(r.SeatID), "itemId": int64(r.ItemID),
			"idempotencyKey": key}
		if r.TechnicianID != 0 {
			body["technicianId"] = int64(r.TechnicianID)
		}
		data, err := p.forwardAs(bearer, "POST", "/clock/order/dispatch", body)
		if err == nil {
			co, err := p.mirrorOrderResult(data, CmdClockDispatch, key, s, func(cmd *cmdlog.Command, tx *sql.Tx, co *cloudOrder) error {
				cmd.SeatID, cmd.ItemID, cmd.DispatchType = int64(co.SeatID), int64(co.ItemID), co.DispatchType
				_, err := tx.Exec(`UPDATE tech_rotation SET work_status='BUSY', current_order_ref=? WHERE technician_id=?`,
					key, int64(co.TechnicianID))
				return err
			})
			if err != nil {
				return nil, err
			}
			_ = co
			return json.RawMessage(data), nil
		}
		if err := p.fallback("派钟", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if s.Ref == "" {
		return nil, perr(409, "该会话断网前没有同步到网关，断网时不能派钟")
	}
	item, ok := p.item(int64(r.ItemID))
	if !ok || item.Status != 0 {
		return nil, perr(404, "服务项目不存在或已停用（网关缓存）")
	}
	techID, dispatchType := int64(r.TechnicianID), "REQUESTED"
	if techID == 0 {
		dispatchType = "ROTATION"
		techID = p.pickFromQueue(int64(r.ItemID))
		if techID == 0 {
			return nil, perr(409, "没有会做该项目的空闲技师（网关本地队列）")
		}
	} else if err := p.checkTechIdle(techID, int64(r.ItemID)); err != nil {
		return nil, err
	}
	var busy int
	_ = p.db.QueryRow(`SELECT COUNT(*) FROM clock_orders WHERE seat_id=? AND status IN ('DISPATCHED','IN_SERVICE')`, int64(r.SeatID)).Scan(&busy)
	if busy > 0 && !p.policy(p.db).SeatAllowConcurrent {
		return nil, perr(409, "该客位还有未下钟的钟（网关本地）")
	}
	cmd := p.newOpCommand(CmdClockDispatch, key, true, s)
	cmd.ClockRef, cmd.SeatID, cmd.ItemID, cmd.TechnicianID, cmd.DispatchType = key, int64(r.SeatID), int64(r.ItemID), techID, dispatchType
	now := cmd.OccurredAtMs
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		if _, err := tx.Exec(`INSERT INTO clock_orders(`+orderCols+`) VALUES(?,NULL,?,?,?,?,?,?,?,?,?,?,'DISPATCHED',0,?,NULL,NULL,NULL,NULL,1)`,
			key, s.Ref, nullInt(s.CloudID), s.RoomID, int64(r.SeatID), techID, int64(r.ItemID), item.Name, item.Price,
			item.DurationMinutes, dispatchType, now); err != nil {
			return err
		}
		_, err := tx.Exec(`UPDATE tech_rotation SET work_status='BUSY', current_order_ref=? WHERE technician_id=?`, key, techID)
		return err
	}); err != nil {
		return nil, err
	}
	return orderView(p.findOrder(p.db, key), "OFFLINE"), nil
}

// pickFromQueue 本地轮钟：空闲技师按排队时间先后，第一个会做该项目的
func (p *POS) pickFromQueue(itemID int64) int64 {
	rows, err := p.db.Query(`SELECT technician_id, skills FROM tech_rotation WHERE work_status='IDLE' ORDER BY queue_at_ms, technician_id`)
	if err != nil {
		return 0
	}
	defer rows.Close()
	for rows.Next() {
		var id int64
		var skills string
		if rows.Scan(&id, &skills) != nil {
			continue
		}
		var list []int64
		_ = json.Unmarshal([]byte(skills), &list)
		for _, s := range list {
			if s == itemID {
				return id
			}
		}
	}
	return 0
}

func (p *POS) checkTechIdle(techID, itemID int64) error {
	var status, skills string
	if err := p.db.QueryRow(`SELECT work_status, skills FROM tech_rotation WHERE technician_id=?`, techID).Scan(&status, &skills); err != nil {
		return perr(404, "技师不在网关缓存的排钟看板里")
	}
	if status != "IDLE" {
		return perr(409, "技师不空闲（%s）", status)
	}
	var list []int64
	_ = json.Unmarshal([]byte(skills), &list)
	for _, s := range list {
		if s == itemID {
			return nil
		}
	}
	return perr(409, "技师不会做该项目")
}

// ==================== 技师身份（技师端离线） ====================

// learnTech 在线转发技师端请求成功后，记住"登录令牌摘要 → 技师"，断网时据此认人
func (p *POS) learnTech(bearer string, techID int64) {
	if bearer == "" || techID == 0 {
		return
	}
	_, _ = p.db.Exec(`INSERT INTO tech_tokens(token_hash, technician_id, seen_at_ms) VALUES(?,?,?)
		ON CONFLICT(token_hash) DO UPDATE SET technician_id=excluded.technician_id, seen_at_ms=excluded.seen_at_ms`,
		sha256Hex(bearer), techID, p.clock.NowMs())
}

func (p *POS) techOf(bearer string) (int64, error) {
	var id int64
	if bearer == "" || p.db.QueryRow(`SELECT technician_id FROM tech_tokens WHERE token_hash=?`, sha256Hex(bearer)).Scan(&id) != nil {
		return 0, perr(401, "断网时只认在线时登录过的技师账号，请找前台操作")
	}
	return id, nil
}

// ==================== 上钟 / 下钟 ====================

// ClockStart 上钟。techPath = 技师端报钟（/clock/tech/report-start，校验是本人的钟）
func (p *POS) ClockStart(bearer, orderKey string, techPath bool) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	o := p.findOrder(p.db, orderKey)
	if p.online() && (o == nil || o.CloudID != 0) {
		id := orderKey
		if o != nil {
			id = strconv.FormatInt(o.CloudID, 10)
		}
		path := "/clock/order/start?orderId=" + id
		if techPath {
			path = "/clock/tech/report-start?orderId=" + id
		}
		data, err := p.forwardAs(bearer, "POST", path, nil)
		if err == nil {
			co, err := p.mirrorOrderResult(data, CmdClockStart, clock.NewUUIDv7(p.clock.NowMs()), p.sessionOf(o), nil)
			if err != nil {
				return nil, err
			}
			if techPath {
				p.learnTech(bearer, int64(co.TechnicianID))
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("上钟", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if o == nil {
		return nil, perr(404, "钟单不在网关本地")
	}
	if techPath {
		if err := p.checkMine(bearer, o); err != nil {
			return nil, err
		}
	}
	if o.Status == orderInService {
		return orderView(o, "OFFLINE"), nil
	}
	if o.Status != orderDispatched {
		return nil, perr(409, "钟单状态 %s 不能上钟", o.Status)
	}
	cmd := p.orderCommand(CmdClockStart, o)
	now := cmd.OccurredAtMs
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		_, err := tx.Exec(`UPDATE clock_orders SET status='IN_SERVICE', started_at_ms=?, planned_end_ms=? WHERE ref=?`,
			now, plannedEnd(now, o.Duration, o.Units), o.Ref)
		return err
	}); err != nil {
		return nil, err
	}
	p.log("离线上钟：钟单 %s 技师 %d，%d 分钟后到点", o.Ref, o.TechnicianID, o.Duration*(1+o.Units))
	return orderView(p.findOrder(p.db, o.Ref), "OFFLINE"), nil
}

// ClockFinish 下钟：离线按项目价 ×（1 + 已确认加钟）（提前下钟按门店配置）记一行服务明细到本地账单（提成由云端重放时按规则计算）
func (p *POS) ClockFinish(bearer, orderKey string, techPath bool) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	o := p.findOrder(p.db, orderKey)
	if p.online() && (o == nil || o.CloudID != 0) {
		id := orderKey
		if o != nil {
			id = strconv.FormatInt(o.CloudID, 10)
		}
		path := "/clock/order/finish?orderId=" + id
		if techPath {
			path = "/clock/tech/report-finish?orderId=" + id
		}
		data, err := p.forwardAs(bearer, "POST", path, nil)
		if err == nil {
			s := p.sessionOf(o)
			co, err := p.mirrorOrderResult(data, CmdClockFinish, clock.NewUUIDv7(p.clock.NowMs()), s,
				func(cmd *cmdlog.Command, tx *sql.Tx, co *cloudOrder) error {
					cmd.ExpectedAmount = co.BillAmount
					return p.afterFinishTx(tx, co.IdempotencyKey, fmt.Sprintf("clock:%d", int64(co.ID)), false)
				})
			if err != nil {
				return nil, err
			}
			if techPath {
				p.learnTech(bearer, int64(co.TechnicianID))
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("下钟", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if o == nil {
		return nil, perr(404, "钟单不在网关本地")
	}
	if techPath {
		if err := p.checkMine(bearer, o); err != nil {
			return nil, err
		}
	}
	if o.Status == orderFinished {
		return orderView(o, "OFFLINE"), nil
	}
	if o.Status != orderInService || o.StartedAt == nil {
		return nil, perr(409, "钟单状态 %s 不能下钟（请先上钟）", o.Status)
	}
	if o.SessionRef != "" {
		if s, err := loadSession(p.db, o.SessionRef); err != nil || s.Status != "OPEN" {
			return nil, perr(409, "账单已结账，不能下钟（网关本地）")
		}
	}
	cmd := p.orderCommand(CmdClockFinish, o)
	amount := clockBill(p.policy(p.db), o.ItemPrice, 1+o.Units, o.Duration, *o.StartedAt, cmd.OccurredAtMs)
	cmd.ExpectedAmount = &amount
	now := cmd.OccurredAtMs
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		if _, err := tx.Exec(`UPDATE clock_orders SET status='FINISHED', finished_at_ms=?, bill_amount=? WHERE ref=?`,
			now, amount, o.Ref); err != nil {
			return err
		}
		return p.afterFinishTx(tx, o.Ref, "clock:"+o.Ref, true)
	}); err != nil {
		return nil, err
	}
	return orderView(p.findOrder(p.db, o.Ref), "OFFLINE"), nil
}

// afterFinishTx 下钟后：本地账单记服务明细（会话在本地时）、未确认的加钟作废、技师回到队尾
func (p *POS) afterFinishTx(tx *sql.Tx, ref, itemKey string, offline bool) error {
	o := p.findOrder(tx, ref)
	if o == nil {
		return nil
	}
	now := p.clock.NowMs()
	if o.SessionRef != "" && o.BillAmount != nil {
		name := fmt.Sprintf("%s（技师 %d，%s%s）", o.ItemName, o.TechnicianID, map[string]string{"REQUESTED": "点钟", "ROTATION": "轮钟"}[o.DispatchType],
			map[bool]string{true: fmt.Sprintf("，加钟 %d", o.Units), false: ""}[o.Units > 0])
		if _, err := tx.Exec(`INSERT OR IGNORE INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
			VALUES(?,?, 'SERVICE', ?, 1, ?, ?, ?, ?)`, itemKey, o.SessionRef, name, *o.BillAmount, *o.BillAmount, now, boolInt(offline)); err != nil {
			return err
		}
	}
	if _, err := tx.Exec(`UPDATE clock_extensions SET status='CANCELLED', resolved_at_ms=? WHERE order_ref=? AND status='PENDING'`, now, ref); err != nil {
		return err
	}
	_, err := tx.Exec(`UPDATE tech_rotation SET work_status='IDLE', queue_at_ms=?, current_order_ref=NULL
		WHERE technician_id=? AND work_status='BUSY'`, now, o.TechnicianID)
	return err
}

func (p *POS) orderCommand(typ string, o *clockOrder) *cmdlog.Command {
	cmd := p.newCommand(typ, clock.NewUUIDv7(p.clock.NowMs()), o.SessionRef, true)
	cmd.SessionID = o.CloudSessionID
	cmd.ClockRef, cmd.OrderID = o.Ref, o.CloudID
	return cmd
}

func (p *POS) sessionOf(o *clockOrder) *opSession {
	if o == nil {
		return nil
	}
	return &opSession{Ref: o.SessionRef, CloudID: o.CloudSessionID, RoomID: o.RoomID, Open: true}
}

func (p *POS) checkMine(bearer string, o *clockOrder) error {
	tech, err := p.techOf(bearer)
	if err != nil {
		return err
	}
	if tech != o.TechnicianID {
		return perr(403, "不是你的钟")
	}
	return nil
}

// ==================== 加钟 ====================

type ExtensionReq struct {
	OrderID        string `json:"orderId"`
	Units          int    `json:"units"`
	IdempotencyKey string `json:"idempotencyKey"`
}

// UnmarshalJSON orderId 可以是数字（云端编号）或字符串（本地编号 / 大数字）
func (r *ExtensionReq) UnmarshalJSON(b []byte) error {
	var raw struct {
		OrderID        json.RawMessage `json:"orderId"`
		Units          int             `json:"units"`
		IdempotencyKey string          `json:"idempotencyKey"`
	}
	if err := json.Unmarshal(b, &raw); err != nil {
		return err
	}
	r.OrderID = string(trimQuotes(raw.OrderID))
	r.Units, r.IdempotencyKey = raw.Units, raw.IdempotencyKey
	return nil
}

func trimQuotes(b []byte) []byte {
	if len(b) >= 2 && b[0] == '"' && b[len(b)-1] == '"' {
		return b[1 : len(b)-1]
	}
	return b
}

func newConfirmToken() string {
	b := make([]byte, 24)
	_, _ = rand.Read(b)
	return base64.RawURLEncoding.EncodeToString(b)
}

// ClockExtend 发起加钟：返回一次性确认码（技师端生成二维码）；顾客确认后才计费
func (p *POS) ClockExtend(bearer string, r ExtensionReq, techPath bool) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if r.Units <= 0 {
		r.Units = 1
	}
	if r.Units > 10 {
		return nil, perr(400, "一次最多加 10 个钟")
	}
	key := r.IdempotencyKey
	if key == "" {
		key = clock.NewUUIDv7(p.clock.NowMs())
	}
	o := p.findOrder(p.db, r.OrderID)
	if p.online() && (o == nil || o.CloudID != 0) {
		id := r.OrderID
		if o != nil {
			id = strconv.FormatInt(o.CloudID, 10)
		}
		path := "/clock/extension/request"
		if techPath {
			path = "/clock/tech/request-extension"
		}
		data, err := p.forwardAs(bearer, "POST", path, map[string]any{"orderId": json.Number(id), "units": r.Units, "idempotencyKey": key})
		if err == nil {
			if err := p.mirrorExtension(data, key, o); err != nil {
				return nil, err
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("加钟", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if o == nil {
		return nil, perr(404, "钟单不在网关本地")
	}
	if techPath {
		if err := p.checkMine(bearer, o); err != nil {
			return nil, err
		}
	}
	var dup string
	if p.db.QueryRow(`SELECT ref FROM clock_extensions WHERE ref=?`, key).Scan(&dup) == nil {
		return p.extensionView(key, "", "DUPLICATE"), nil
	}
	if o.Status != orderDispatched && o.Status != orderInService {
		return nil, perr(409, "钟已结束，不能加钟")
	}
	now := p.clock.NowMs()
	var pending int
	_ = p.db.QueryRow(`SELECT COUNT(*) FROM clock_extensions WHERE order_ref=? AND status='PENDING' AND expires_at_ms>?`, o.Ref, now).Scan(&pending)
	if pending > 0 {
		return nil, perr(409, "已有待顾客确认的加钟")
	}
	token := newConfirmToken()
	policy := p.policy(p.db)
	applied := !policy.RequireCustomerConfirm
	ttl := policy.ConfirmTTLMinutes * 60_000
	cmd := p.orderCommand(CmdClockExtend, o)
	cmd.IdempotencyKey, cmd.ExtensionRef, cmd.Units = key, key, r.Units
	err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		_, _ = tx.Exec(`UPDATE clock_extensions SET status='EXPIRED', resolved_at_ms=? WHERE order_ref=? AND status='PENDING'`, now, o.Ref)
		status := "PENDING"
		if applied {
			status = "CONFIRMED"
		}
		if _, err := tx.Exec(`INSERT INTO clock_extensions(ref, cloud_id, order_ref, units, amount, status, token_hash, requested_at_ms,
			expires_at_ms, resolved_at_ms, channel, offline) VALUES(?,NULL,?,?,?,?,?,?,?,?,?,1)`, key, o.Ref, r.Units,
			o.ItemPrice*int64(r.Units), status, sha256Hex(token), now, now+ttl,
			map[bool]any{true: now, false: nil}[applied], map[bool]any{true: "AUTO", false: nil}[applied]); err != nil {
			return err
		}
		if applied {
			return applyExtensionTx(tx, o.Ref, r.Units)
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	p.log("离线发起加钟：钟单 %s 加 %d 个，确认码有效 %d 分钟", o.Ref, r.Units, policy.ConfirmTTLMinutes)
	return p.extensionView(key, token, "OFFLINE"), nil
}

// applyExtensionTx 加钟生效：钟单加钟数 + 1，已上钟的重算到点时间、到点提醒重新计
func applyExtensionTx(tx *sql.Tx, orderRef string, units int) error {
	_, err := tx.Exec(`UPDATE clock_orders SET extension_units=extension_units+?,
		planned_end_ms=CASE WHEN started_at_ms IS NULL THEN NULL ELSE started_at_ms + duration_minutes*60000*(1+extension_units+?) END,
		reminded=0 WHERE ref=?`, units, units, orderRef)
	return err
}

// mirrorExtension 在线发起加钟的结果写本地镜像（明文令牌只存摘要，离线时顾客凭它在网关确认）
func (p *POS) mirrorExtension(data json.RawMessage, key string, o *clockOrder) error {
	var resp struct {
		Extension struct {
			ID          cloud.FlexInt `json:"id"`
			OrderID     cloud.FlexInt `json:"orderId"`
			Units       int           `json:"units"`
			Amount      int64         `json:"amount"`
			Status      string        `json:"status"`
			RequestedAt *int64        `json:"requestedAtUtc"`
			ExpiresAt   *int64        `json:"expiresAtUtc"`
		} `json:"extension"`
		Token   string `json:"token"`
		Applied bool   `json:"applied"`
	}
	if err := json.Unmarshal(data, &resp); err != nil {
		return err
	}
	if o == nil {
		o = p.findOrder(p.db, strconv.FormatInt(int64(resp.Extension.OrderID), 10))
	}
	if o == nil {
		return nil // 钟单不在本地镜像（不是经网关派的）：不镜像
	}
	cmd := p.orderCommand(CmdClockExtend, o)
	cmd.Offline = false
	cmd.IdempotencyKey, cmd.ExtensionRef, cmd.Units = key, key, resp.Extension.Units
	now := p.clock.NowMs()
	exp := now + p.ops.ExtensionConfirmTTL.Milliseconds()
	if resp.Extension.ExpiresAt != nil {
		exp = *resp.Extension.ExpiresAt
	}
	var hash any
	if resp.Token != "" {
		hash = sha256Hex(resp.Token)
	}
	return p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
		res, err := tx.Exec(`INSERT OR IGNORE INTO clock_extensions(ref, cloud_id, order_ref, units, amount, status, token_hash,
			requested_at_ms, expires_at_ms, resolved_at_ms, channel, offline) VALUES(?,?,?,?,?,?,?,?,?,NULL,NULL,0)`,
			key, int64(resp.Extension.ID), o.Ref, resp.Extension.Units, resp.Extension.Amount, resp.Extension.Status, hash, now, exp)
		if err != nil {
			return err
		}
		if n, _ := res.RowsAffected(); n > 0 && resp.Applied {
			return applyExtensionTx(tx, o.Ref, resp.Extension.Units)
		}
		return nil
	})
}

func (p *POS) extensionView(ref, token, mode string) map[string]any {
	var cid sql.NullInt64
	var orderRef, status string
	var units int
	var amount, requested, expires int64
	_ = p.db.QueryRow(`SELECT cloud_id, order_ref, units, amount, status, requested_at_ms, expires_at_ms FROM clock_extensions WHERE ref=?`,
		ref).Scan(&cid, &orderRef, &units, &amount, &status, &requested, &expires)
	var id any = ref
	if cid.Valid {
		id = strconv.FormatInt(cid.Int64, 10)
	}
	out := map[string]any{"extension": map[string]any{"id": id, "ref": ref, "orderRef": orderRef, "units": units,
		"amount": amount, "status": status, "requestedAtUtc": requested, "expiresAtUtc": expires},
		"applied": status == "CONFIRMED", "mode": mode}
	if token != "" {
		out["token"] = token
		if p.ops.ConfirmURL != "" {
			out["confirmUrl"] = p.ops.ConfirmURL + token
		}
	}
	return out
}

// ClockConfirm 顾客凭确认码确认加钟（店内网关的确认页 / 顾客手机连店内 Wi-Fi）
func (p *POS) ClockConfirm(token string) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if token == "" {
		return nil, perr(404, "确认码无效")
	}
	hash := sha256Hex(token)
	var ref, orderRef, status string
	var units, local int
	var expires int64
	var cid sql.NullInt64
	err := p.db.QueryRow(`SELECT ref, cloud_id, order_ref, units, status, expires_at_ms, offline FROM clock_extensions WHERE token_hash=?`, hash).
		Scan(&ref, &cid, &orderRef, &units, &status, &expires, &local)
	found := err == nil
	// 确认码是网关本地生成的（离线发起，云端不认识这个码）：恢复联网后也在本地确认，再重放给云端
	if p.online() && (!found || (cid.Valid && local == 0)) {
		data, err := p.forwardAs("", "POST", "/clock/customer/extension/confirm", map[string]any{"token": token})
		if err == nil {
			if o := p.findOrder(p.db, orderRef); found && o != nil {
				cmd := p.orderCommand(CmdClockConfirm, o)
				cmd.Offline, cmd.ExtensionRef = false, ref
				_ = p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
					res, err := tx.Exec(`UPDATE clock_extensions SET status='CONFIRMED', resolved_at_ms=?, channel='QR' WHERE ref=? AND status='PENDING'`,
						cmd.OccurredAtMs, ref)
					if err != nil {
						return err
					}
					if n, _ := res.RowsAffected(); n > 0 {
						return applyExtensionTx(tx, orderRef, units)
					}
					return nil
				})
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("确认加钟", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if !found {
		return nil, perr(404, "确认码无效（网关本地）")
	}
	o := p.findOrder(p.db, orderRef)
	if status == "CONFIRMED" {
		return confirmView(o, ref, units, status), nil
	}
	if status != "PENDING" {
		return nil, perr(409, "加钟已%s", map[string]string{"EXPIRED": "过期作废", "CANCELLED": "作废"}[status])
	}
	now := p.clock.NowMs()
	if now >= expires {
		_, _ = p.db.Exec(`UPDATE clock_extensions SET status='EXPIRED', resolved_at_ms=? WHERE ref=?`, now, ref)
		return nil, perr(409, "确认码已过期，加钟作废不计费")
	}
	if o == nil || (o.Status != orderDispatched && o.Status != orderInService) {
		return nil, perr(409, "钟已结束，加钟作废")
	}
	cmd := p.orderCommand(CmdClockConfirm, o)
	cmd.ExtensionRef = ref
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		if _, err := tx.Exec(`UPDATE clock_extensions SET status='CONFIRMED', resolved_at_ms=?, channel='GATEWAY' WHERE ref=?`,
			cmd.OccurredAtMs, ref); err != nil {
			return err
		}
		return applyExtensionTx(tx, orderRef, units)
	}); err != nil {
		return nil, err
	}
	p.log("离线确认加钟：钟单 %s 加 %d 个（顾客凭网关确认码）", orderRef, units)
	return confirmView(p.findOrder(p.db, orderRef), ref, units, "CONFIRMED"), nil
}

func confirmView(o *clockOrder, extRef string, units int, status string) map[string]any {
	out := map[string]any{"extensionId": extRef, "units": units, "status": status, "mode": "OFFLINE"}
	if o != nil {
		out["orderId"] = orderView(o, "")["id"]
		out["itemName"] = o.ItemName
		out["minutes"] = o.Duration * units
		out["amount"] = o.ItemPrice * int64(units)
		out["plannedEndAtUtc"] = o.PlannedEnd
	}
	return out
}

// ==================== 排钟（上班 / 休息 / 下班） ====================

// ClockWork 设置技师工作状态。techID = 0 时按登录令牌认技师（技师端 /clock/tech/work-status）
func (p *POS) ClockWork(bearer string, techID int64, status string, techPath bool) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if status != "IDLE" && status != "RESTING" && status != "OFF" {
		return nil, perr(400, "工作状态只能是 IDLE / RESTING / OFF")
	}
	if p.online() {
		path, body := "/clock/rotation/work-status", map[string]any{"technicianId": techID, "workStatus": status}
		if techPath {
			path, body = "/clock/tech/work-status", map[string]any{"workStatus": status}
		}
		data, err := p.forwardAs(bearer, "POST", path, body)
		if err == nil {
			var row struct {
				TechnicianID cloud.FlexInt `json:"technicianId"`
				WorkStatus   string        `json:"workStatus"`
				QueueAtUtc   *int64        `json:"queueAtUtc"`
			}
			if json.Unmarshal(data, &row) == nil {
				if techPath {
					p.learnTech(bearer, int64(row.TechnicianID))
				}
				cmd := p.newCommand(CmdClockWork, clock.NewUUIDv7(p.clock.NowMs()), "", false)
				cmd.TechnicianID, cmd.WorkStatus = int64(row.TechnicianID), row.WorkStatus
				_ = p.commitOp(cmd, cmdlog.Synced, func(tx *sql.Tx) error {
					q := cmd.OccurredAtMs
					if row.QueueAtUtc != nil {
						q = *row.QueueAtUtc
					}
					_, err := tx.Exec(`UPDATE tech_rotation SET work_status=?, queue_at_ms=? WHERE technician_id=?`, row.WorkStatus, q, int64(row.TechnicianID))
					return err
				})
			}
			return json.RawMessage(data), nil
		}
		if err := p.fallback("排钟", err); err != nil {
			return nil, err
		}
	}
	if err := p.offlineAllowed(); err != nil {
		return nil, err
	}
	if techPath {
		id, err := p.techOf(bearer)
		if err != nil {
			return nil, err
		}
		techID = id
	}
	var cur string
	if err := p.db.QueryRow(`SELECT work_status FROM tech_rotation WHERE technician_id=?`, techID).Scan(&cur); err != nil {
		return nil, perr(404, "技师不在网关缓存的排钟看板里")
	}
	if cur == "BUSY" {
		return nil, perr(409, "技师上钟中，下钟后再改状态")
	}
	cmd := p.newCommand(CmdClockWork, clock.NewUUIDv7(p.clock.NowMs()), "", true)
	cmd.TechnicianID, cmd.WorkStatus = techID, status
	if err := p.commitOp(cmd, cmdlog.Pending, func(tx *sql.Tx) error {
		// 上班 / 休息回来进入队尾；已在队列中（IDLE → IDLE）保持位置
		_, err := tx.Exec(`UPDATE tech_rotation SET queue_at_ms=CASE WHEN work_status='IDLE' AND ?='IDLE' THEN queue_at_ms ELSE ? END,
			work_status=? WHERE technician_id=?`, status, cmd.OccurredAtMs, status, techID)
		return err
	}); err != nil {
		return nil, err
	}
	return map[string]any{"technicianId": techID, "workStatus": status, "mode": "OFFLINE"}, nil
}

// ==================== 看板 / 我的钟 ====================

// Board 钟房看板（离线：网关本地）
func (p *POS) Board() []map[string]any {
	p.mu.Lock()
	defer p.mu.Unlock()
	rows, err := p.db.Query(`SELECT technician_id, tech_no, COALESCE(name,''), work_status, queue_at_ms, COALESCE(current_order_ref,'')
		FROM tech_rotation ORDER BY CASE work_status WHEN 'IDLE' THEN 0 WHEN 'BUSY' THEN 1 WHEN 'RESTING' THEN 2 ELSE 3 END, queue_at_ms, technician_id`)
	if err != nil {
		return nil
	}
	type tr struct {
		id                         int64
		no, name, status, orderRef string
		queue                      int64
	}
	var list []tr
	for rows.Next() {
		var t tr
		if rows.Scan(&t.id, &t.no, &t.name, &t.status, &t.queue, &t.orderRef) == nil {
			list = append(list, t)
		}
	}
	rows.Close()
	now := p.clock.NowMs()
	var out []map[string]any
	pos := 0
	for _, t := range list {
		e := map[string]any{"technicianId": t.id, "techNo": t.no, "name": t.name, "workStatus": t.status, "queueAtUtc": t.queue}
		if t.status == "IDLE" {
			pos++
			e["queuePosition"] = pos
		}
		if t.orderRef != "" {
			if o := p.findOrder(p.db, t.orderRef); o != nil {
				e["currentClock"] = currentClock(o, now)
			}
		}
		out = append(out, e)
	}
	return out
}

func currentClock(o *clockOrder, now int64) map[string]any {
	c := map[string]any{"orderId": orderView(o, "")["id"], "orderRef": o.Ref, "sessionId": nullInt(o.CloudSessionID),
		"roomId": nullInt(o.RoomID), "seatId": o.SeatID, "itemName": o.ItemName, "status": o.Status,
		"dispatchType": o.DispatchType, "extensionUnits": o.Units, "dispatchedAtUtc": o.DispatchedAt,
		"startedAtUtc": o.StartedAt, "plannedEndAtUtc": o.PlannedEnd}
	if o.PlannedEnd != nil {
		c["remainingSeconds"] = (*o.PlannedEnd - now) / 1000
	}
	return c
}

// MyStatus 技师端"我的钟"：在线转发（并记住令牌 → 技师），离线按本地
func (p *POS) MyStatus(bearer string) (any, error) {
	if p.online() {
		p.mu.Lock()
		data, err := p.forwardAs(bearer, "GET", "/clock/tech/my", nil)
		if err == nil {
			var my struct {
				TechnicianID cloud.FlexInt `json:"technicianId"`
			}
			if json.Unmarshal(data, &my) == nil {
				p.learnTech(bearer, int64(my.TechnicianID))
			}
		}
		p.mu.Unlock()
		if err == nil {
			return json.RawMessage(data), nil
		}
		if !errors.Is(err, cloud.ErrOffline) {
			return nil, err
		}
	}
	p.mu.Lock()
	tech, err := p.techOf(bearer)
	p.mu.Unlock()
	if err != nil {
		return nil, err
	}
	for _, e := range p.Board() {
		if e["technicianId"].(int64) == tech {
			out := map[string]any{"technicianId": tech, "techNo": e["techNo"], "workStatus": e["workStatus"],
				"queuePosition": e["queuePosition"], "currentClock": e["currentClock"], "mode": "OFFLINE"}
			return out, nil
		}
	}
	return nil, perr(404, "技师不在网关缓存的排钟看板里")
}

// ==================== 到点提醒（本地计时） ====================

// ClockTick 本地计时：上钟到点（含已确认的加钟）提醒一次（事件 + 打印到点单）；离线待确认加钟过期作废
func (p *POS) ClockTick() {
	p.mu.Lock()
	defer p.mu.Unlock()
	now := p.clock.NowMs()
	_, _ = p.db.Exec(`UPDATE clock_extensions SET status='EXPIRED', resolved_at_ms=? WHERE status='PENDING' AND offline=1 AND expires_at_ms<=?`, now, now)
	rows, err := p.db.Query(`SELECT `+orderCols+` FROM clock_orders WHERE status='IN_SERVICE' AND reminded=0 AND planned_end_ms<=?`, now)
	if err != nil {
		return
	}
	var due []*clockOrder
	for rows.Next() {
		if o, err := scanOrder(rows); err == nil {
			due = append(due, o)
		}
	}
	rows.Close()
	for _, o := range due {
		_, _ = p.db.Exec(`UPDATE clock_orders SET reminded=1 WHERE ref=?`, o.Ref)
		p.log("到点：包房 %d 客位 %d 技师 %d 的 %s 已到点（加钟 %d）", o.RoomID, o.SeatID, o.TechnicianID, o.ItemName, o.Units)
		p.print(p.ops.ClockPrinter, printer.Job{MsgID: "clock-due-" + o.Ref, Title: "到点提醒",
			Lines: []string{fmt.Sprintf("包房 %d 客位 %d", o.RoomID, o.SeatID), fmt.Sprintf("技师 %d %s", o.TechnicianID, o.ItemName),
				fmt.Sprintf("加钟 %d，请确认下钟或加钟", o.Units)}})
	}
}
