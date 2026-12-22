package pos

// 员工断网页（H2）：凭员工断网凭证（staffpass）操作收银 / 钟房 / 点单 / 呼叫，权限由 app 层按凭证校验。
//
// 与 /pos/*、/admin-api/* 的区别：一律"本地记账 + 命令日志（带操作人）"，不在线转发 —— 网关手里只有自己配置的员工令牌，
// 在线转发会把操作记到那个人头上（S16）。网络通时命令随即重放（app 层 kickSync），云端以操作人的身份写入。

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"regexp"
	"strconv"
	"time"

	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
)

// Operator 操作人
type Operator struct {
	UserID int64
	Name   string
}

// QuoteTTL 报价（页面显示的应收）的有效时间：按报价时刻结账，收的钱与记的账一致
const QuoteTTL = 3 * time.Minute

// As 以某员工的身份操作：共用同一份数据与锁，只走本地记账，命令带操作人
func (p *POS) As(op Operator) *POS {
	c := *p
	c.op = &op
	return &c
}

// at 时间固定在某一刻的视图
func (p *POS) at(ms int64) *POS {
	c := *p
	c.clock = p.clock.At(ms)
	return &c
}

// EnsureStaffTables 员工断网页的幂等结果表（同一幂等键重复提交返回第一次的结果）
func (p *POS) EnsureStaffTables() error {
	_, err := p.db.Exec(`CREATE TABLE IF NOT EXISTS staff_requests(idem_key TEXT PRIMARY KEY, user_id INTEGER NOT NULL,
		path TEXT NOT NULL, response TEXT NOT NULL, at_ms INTEGER NOT NULL)`)
	return err
}

// StaffReplay 该幂等键已成功过：返回第一次的结果
func (p *POS) StaffReplay(key string, userID int64, path string) (json.RawMessage, bool, error) {
	var uid int64
	var pth, resp string
	if p.db.QueryRow(`SELECT user_id, path, response FROM staff_requests WHERE idem_key=?`, key).Scan(&uid, &pth, &resp) != nil {
		return nil, false, nil
	}
	if uid != userID || pth != path {
		return nil, false, perr(409, "幂等键重复，请刷新后重试")
	}
	return json.RawMessage(resp), true, nil
}

// StaffRemember 记住成功结果（保留 2 天）
func (p *POS) StaffRemember(key string, userID int64, path string, resp any) {
	b, _ := json.Marshal(resp)
	now := p.clock.NowMs()
	_, _ = p.db.Exec(`INSERT OR IGNORE INTO staff_requests(idem_key, user_id, path, response, at_ms) VALUES(?,?,?,?,?)`,
		key, userID, path, string(b), now)
	_, _ = p.db.Exec(`DELETE FROM staff_requests WHERE at_ms < ?`, now-(48*time.Hour).Milliseconds())
}

// ==================== 名称目录（包房号、客位、门店币种）====================

type cachedRoom struct {
	ID       cloud.FlexInt `json:"id"`
	RoomNo   string        `json:"roomNo"`
	Name     string        `json:"name"`
	RoomType string        `json:"roomType"`
}

type cachedSeat struct {
	ID     cloud.FlexInt `json:"id"`
	RoomID cloud.FlexInt `json:"roomId"`
	SeatNo int           `json:"seatNo"`
	Name   string        `json:"name"`
}

type cachedStore struct {
	Name     string `json:"name"`
	Currency string `json:"currency"`
}

// RefreshStaffCatalog 在线时拉取员工断网页要显示的名称：门店、包房、客位、云端未完成的呼叫。
// 客位逐房查询，不在持锁期间请求云端
func (p *POS) RefreshStaffCatalog() {
	if p.op != nil || !p.canForward() {
		return
	}
	get := func(path string) json.RawMessage {
		if !p.canForward() {
			return nil
		}
		data, err := p.forwardAs("", "GET", path, nil)
		if err != nil {
			return nil
		}
		return data
	}
	if d := get("/store/store/get?id=" + p.cloud.Store); d != nil && string(d) != "null" {
		p.saveCatalog("store.info", d)
	}
	var rooms []cachedRoom
	d := get("/store/room/list")
	if d == nil || json.Unmarshal(d, &rooms) != nil {
		return
	}
	p.saveCatalog("store.rooms", d)
	var seats []cachedSeat
	for _, r := range rooms {
		var list []cachedSeat
		sd := get(fmt.Sprintf("/store/room/seat-list?roomId=%d", int64(r.ID)))
		if sd == nil || json.Unmarshal(sd, &list) != nil {
			return // 半途断网：保留旧的
		}
		seats = append(seats, list...)
	}
	b, _ := json.Marshal(seats)
	p.saveCatalog("store.seats", b)
}

// MirrorActiveCalls 在线时镜像云端未完成的呼叫，断网那一刻已有的呼叫员工页也能看到并完成
func (p *POS) MirrorActiveCalls() {
	if p.op != nil || !p.canForward() {
		return
	}
	data, err := p.forwardAs("", "GET", "/service/call/active", nil)
	if err != nil {
		return
	}
	var list []struct {
		ID           cloud.FlexInt `json:"id"`
		SessionID    cloud.FlexInt `json:"sessionId"`
		RoomID       cloud.FlexInt `json:"roomId"`
		CallType     string        `json:"callType"`
		Note         string        `json:"note"`
		Channel      string        `json:"channel"`
		Status       string        `json:"status"`
		CreatedAtUtc int64         `json:"createdAtUtc"`
	}
	if json.Unmarshal(data, &list) != nil {
		return
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if !p.canForward() {
		return // 请求期间有了离线命令：云端结果已旧
	}
	active := map[int64]bool{}
	for _, c := range list {
		id := int64(c.ID)
		active[id] = true
		if ref, _, _ := p.findCall(strconv.FormatInt(id, 10)); ref != "" {
			continue
		}
		var sref string
		_ = p.db.QueryRow(`SELECT ref FROM sessions WHERE cloud_id=?`, int64(c.SessionID)).Scan(&sref)
		_, _ = p.db.Exec(`INSERT OR IGNORE INTO svc_calls(ref, cloud_id, session_ref, cloud_session_id, room_id, call_type, note, status, at_ms, offline, channel)
			VALUES(?,?,?,?,?,?,?,?,?,0,?)`, fmt.Sprintf("cloud:%d", id), id, sref, nullInt(int64(c.SessionID)), nullInt(int64(c.RoomID)),
			c.CallType, c.Note, c.Status, c.CreatedAtUtc, c.Channel)
	}
	rows, err := p.db.Query(`SELECT ref, cloud_id FROM svc_calls WHERE status IN ('PENDING','ACCEPTED') AND cloud_id IS NOT NULL`)
	if err != nil {
		return
	}
	var gone []string
	for rows.Next() {
		var ref string
		var id int64
		if rows.Scan(&ref, &id) == nil && !active[id] {
			gone = append(gone, ref)
		}
	}
	rows.Close()
	for _, ref := range gone {
		_, _ = p.db.Exec(`UPDATE svc_calls SET status='DONE', done_at_ms=? WHERE ref=?`, p.clock.NowMs(), ref)
	}
}

func (p *POS) roomNames() ([]cachedRoom, map[int64]string) {
	var rooms []cachedRoom
	p.loadCatalog("store.rooms", &rooms)
	names := map[int64]string{}
	for _, r := range rooms {
		n := r.Name
		if n == "" {
			n = r.RoomNo
		}
		names[int64(r.ID)] = n
	}
	return rooms, names
}

func roomLabel(names map[int64]string, id int64) string {
	if n := names[id]; n != "" {
		return n
	}
	s := strconv.FormatInt(id, 10)
	if len(s) > 4 {
		s = s[len(s)-4:]
	}
	return "包房 " + s
}

// StoreInfo 门店名称与币种（云端没拉到过时按菜单 / 人民币）
func (p *POS) StoreInfo() map[string]any {
	var s cachedStore
	p.loadCatalog("store.info", &s)
	if s.Currency == "" {
		var cats []struct {
			Items []struct {
				Currency string `json:"currency"`
			} `json:"items"`
		}
		p.loadCatalog("service.menu", &cats)
		for _, c := range cats {
			for _, it := range c.Items {
				if s.Currency == "" {
					s.Currency = it.Currency
				}
			}
		}
	}
	if s.Currency == "" {
		s.Currency = "CNY"
	}
	return map[string]any{"name": s.Name, "currency": s.Currency}
}

// StaffCatalog 员工页下单 / 派钟用的目录（菜单、服务项目、客位）
func (p *POS) StaffCatalog(order, clockMgr bool) map[string]any {
	out := map[string]any{"maxQuantity": p.ops.MaxQuantity}
	if order {
		out["menu"] = p.MenuCached()
	}
	if clockMgr {
		out["items"] = p.CatalogCached("clock.items")
		out["seats"] = p.CatalogCached("store.seats")
	}
	return out
}

// ==================== 收银 ====================

// StaffRooms 包房列表：空闲 / 消费中 / 结账中、已消费时长；money = 是否带金额
func (p *POS) StaffRooms(money bool) []map[string]any {
	rooms, names := p.roomNames()
	type sess struct {
		sessionRow
	}
	open := map[int64]*sess{}
	p.mu.Lock()
	rows, err := p.db.Query(`SELECT ref FROM sessions WHERE status IN ('OPEN','SETTLING')`)
	var refs []string
	if err == nil {
		for rows.Next() {
			var r string
			if rows.Scan(&r) == nil {
				refs = append(refs, r)
			}
		}
		rows.Close()
	}
	for _, r := range refs {
		if s, err := loadSession(p.db, r); err == nil {
			open[s.RoomID] = &sess{*s}
		}
	}
	p.mu.Unlock()
	now := p.clock.NowMs()
	out := []map[string]any{}
	seen := map[int64]bool{}
	add := func(id int64, typ string) {
		if seen[id] {
			return
		}
		seen[id] = true
		_, can := p.rooms[id]
		m := map[string]any{"roomId": id, "name": roomLabel(names, id), "roomType": typ, "status": "IDLE", "canOpen": can}
		if s := open[id]; s != nil {
			m["status"] = s.Status
			m["sessionRef"] = s.Ref
			m["guestCount"] = s.GuestCount
			m["openedAtMs"] = s.OpenedAtMs
			m["minutes"] = (now - s.OpenedAtMs) / 60000
			if money {
				if due, err := p.EstimateDue(s.Ref); err == nil {
					m["due"] = due
				}
			}
		}
		out = append(out, m)
	}
	for _, r := range rooms {
		if _, cfg := p.rooms[int64(r.ID)]; cfg || open[int64(r.ID)] != nil {
			add(int64(r.ID), r.RoomType)
		}
	}
	for _, r := range p.opts.Rooms {
		add(r.ID, r.RoomType)
	}
	for id, s := range open {
		add(id, s.RoomType)
	}
	return out
}

// StaffBill 账单与报价（atMs = 报价时刻，结账时原样带回）
func (p *POS) StaffBill(ref string) (map[string]any, error) {
	now := p.clock.NowMs()
	v := p.at(now)
	due, err := v.EstimateDue(ref)
	if err != nil {
		return nil, err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	s, err := loadSession(p.db, ref)
	if err != nil {
		return nil, err
	}
	techNo := map[string]string{}
	if tr, err := p.db.Query(`SELECT technician_id, tech_no FROM tech_rotation`); err == nil {
		for tr.Next() {
			var id, no string
			if tr.Scan(&id, &no) == nil {
				techNo[id] = no
			}
		}
		tr.Close()
	}
	rows, err := p.db.Query(`SELECT item_type, name, quantity, unit_price, amount, at_ms FROM items WHERE session_ref=? ORDER BY at_ms, key`, ref)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	items := []map[string]any{}
	for rows.Next() {
		var typ, name string
		var qty int
		var price, amount, at int64
		if rows.Scan(&typ, &name, &qty, &price, &amount, &at) == nil {
			// 本地记的钟费明细名称里是技师编号，显示成工号
			name = techIDRe.ReplaceAllStringFunc(name, func(m string) string {
				if no := techNo[m[len("技师 "):]]; no != "" {
					return "技师 " + no
				}
				return m
			})
			items = append(items, map[string]any{"itemType": typ, "name": name, "quantity": qty, "unitPrice": price,
				"amount": amount, "atMs": at})
		}
	}
	_, names := p.roomNames()
	return map[string]any{"sessionRef": ref, "roomId": s.RoomID, "roomName": roomLabel(names, s.RoomID), "status": s.Status,
		"guestCount": s.GuestCount, "openedAtMs": s.OpenedAtMs, "minutes": (now - s.OpenedAtMs) / 60000,
		"items": items, "due": due, "atMs": now, "activeClocks": p.activeClocks(ref)}, nil
}

var techIDRe = regexp.MustCompile(`技师 \d+`)

func (p *POS) activeClocks(ref string) int {
	var n int
	_ = p.db.QueryRow(`SELECT COUNT(*) FROM clock_orders WHERE session_ref=? AND status IN ('DISPATCHED','IN_SERVICE')`, ref).Scan(&n)
	return n
}

// StaffSettle 收现金结账：按报价时刻结账，金额变了（有新点单、报价过期）就拒绝并要求重新核对
func (p *POS) StaffSettle(ref string, atMs, expected int64) (map[string]any, error) {
	now := p.clock.NowMs()
	if atMs <= 0 || atMs > now+1000 || now-atMs > QuoteTTL.Milliseconds() {
		return nil, perr(409, "金额已过期，请按最新金额重新核对")
	}
	if n := p.activeClocks(ref); n > 0 {
		return nil, perr(409, "还有 %d 个未下钟的钟，请先下钟再结账", n)
	}
	v := p.at(atMs)
	due, err := v.EstimateDue(ref)
	if err != nil {
		return nil, err
	}
	if due.Remaining != expected {
		return nil, perr(409, "金额有变化，请按最新金额重新核对")
	}
	return v.SettleCash(ref)
}

// ==================== 钟房 / 呼叫（补名称）====================

// StaffBoard 本地看板 + 包房名、待确认加钟
func (p *POS) StaffBoard() []map[string]any {
	_, names := p.roomNames()
	board := p.Board()
	p.mu.Lock()
	defer p.mu.Unlock()
	for _, e := range board {
		c, ok := e["currentClock"].(map[string]any)
		if !ok {
			continue
		}
		if id, ok := c["roomId"].(int64); ok {
			c["roomName"] = roomLabel(names, id)
		}
		var ref string
		if p.db.QueryRow(`SELECT ref FROM clock_extensions WHERE order_ref=? AND status='PENDING' AND expires_at_ms>?`,
			c["orderRef"], p.clock.NowMs()).Scan(&ref) == nil {
			c["pendingExtension"] = true
		}
	}
	if board == nil {
		board = []map[string]any{}
	}
	return board
}

// StaffMy 技师"我的钟"
func (p *POS) StaffMy(techID int64) map[string]any {
	idle := 0
	var me map[string]any
	for _, e := range p.StaffBoard() {
		if e["workStatus"] == "IDLE" {
			idle++
		}
		if e["technicianId"] == techID {
			me = e
		}
	}
	if me != nil {
		me["idleCount"] = idle
	}
	return me
}

// StaffCalls 未完成呼叫 + 包房名
func (p *POS) StaffCalls() []map[string]any {
	_, names := p.roomNames()
	calls := p.ActiveCallsLocal()
	for _, c := range calls {
		if s, ok := c["roomId"].(string); ok {
			id, _ := strconv.ParseInt(s, 10, 64)
			c["roomName"] = roomLabel(names, id)
		}
	}
	return calls
}

// TechOfOrder 钟单的技师（0 = 钟单不在本地）
func (p *POS) TechOfOrder(orderKey string) int64 {
	p.mu.Lock()
	defer p.mu.Unlock()
	if o := p.findOrder(p.db, orderKey); o != nil {
		return o.TechnicianID
	}
	return 0
}

// ExtensionStatus 加钟确认进度（二维码页轮询）；techID = 该钟的技师
func (p *POS) ExtensionStatus(ref string) (view map[string]any, techID int64, err error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	var orderRef string
	if e := p.db.QueryRow(`SELECT order_ref FROM clock_extensions WHERE ref=?`, ref).Scan(&orderRef); e != nil {
		if e == sql.ErrNoRows {
			return nil, 0, perr(404, "加钟请求不存在")
		}
		return nil, 0, e
	}
	if o := p.findOrder(p.db, orderRef); o != nil {
		techID = o.TechnicianID
	}
	return p.extensionView(ref, "", "OFFLINE"), techID, nil
}

// SyncCounts 待同步的命令数、近 24 小时被云端拒绝（需人工处理）的命令数
func (p *POS) SyncCounts() (pending, rejected int) {
	_ = p.db.QueryRow(`SELECT COUNT(*) FROM command_log WHERE state=? AND json_extract(payload,'$.occurredAtMs') > ?`,
		cmdlog.Rejected, p.clock.NowMs()-(24*time.Hour).Milliseconds()).Scan(&rejected)
	return cmdlog.PendingCount(p.db), rejected
}

// LeaseEnabled 是否启用门店租约（没启用不能离线营业）
func (p *POS) LeaseEnabled() bool { return p.lease != nil }
