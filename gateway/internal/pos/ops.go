package pos

// 钟房与包房服务（点单 / 呼叫）的公共部分：选项、云端转发、会话定位、目录缓存、在线镜像刷新、重放结果回填。
//
// 与收银相同的规则：网络通且没有待重放命令 → 用调用方自己的登录令牌转发云端（带网关签名 + fencing token），
// 成功后写本地镜像 + 命令日志（SYNCED）；否则在白名单内本地记录 + 命令日志（PENDING），恢复后按序号随收银命令一起重放。

import (
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"time"

	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/printer"
	"moozu/gateway/internal/store"
)

// OpsOptions 钟房 / 包房服务离线营业选项
type OpsOptions struct {
	// ExtensionConfirmTTL 离线加钟确认码有效期（与云端 clock.extension.confirmTtlMinutes 一致，默认 10 分钟）
	ExtensionConfirmTTL time.Duration
	// RequireCustomerConfirm 加钟是否须顾客确认（与云端 clock.extension.requireCustomerConfirm 一致，默认是）
	RequireCustomerConfirm bool
	// TicketPrinter 出品单默认打印机；StationPrinters 按档口（BAR / KITCHEN …）指定
	TicketPrinter   string
	StationPrinters map[string]string
	// ClockPrinter 到点提醒打印机（空 = 只记事件）
	ClockPrinter string
	// ConfirmURL 离线加钟确认页地址前缀（店内网段，顾客手机连店内 Wi-Fi 打开），确认码拼在后面
	ConfirmURL string
	// MaxQuantity 点单每行最大数量（与云端 service.order.maxQuantity 一致）
	MaxQuantity int
	// GuestCallMerge 顾客断网呼叫：同房同类型在该时间内重复呼叫合并（默认 60 秒）
	GuestCallMerge time.Duration
	// CallPrinter 顾客断网呼叫的呼叫单打印机（空 = 出品默认打印机 TicketPrinter；"none" = 不打印）
	CallPrinter string
	// GuestPass 断网点单凭证校验用的本网关身份（租户、门店、设备编号、设备密钥）；设备密钥为空则一律拒绝店内扫码点单
	GuestPass GuestPassIdentity
}

// GuestPassIdentity 本网关身份：断网点单凭证必须是云端用本网关设备密钥签给本门店的
type GuestPassIdentity struct {
	TenantID     string
	StoreID      string
	DeviceCode   string
	DeviceSecret string
}

func (p *POS) SetOps(o OpsOptions, printers map[string]printer.Driver) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if o.ExtensionConfirmTTL <= 0 {
		o.ExtensionConfirmTTL = 10 * time.Minute
	}
	if o.MaxQuantity <= 0 {
		o.MaxQuantity = 99
	}
	if o.GuestCallMerge <= 0 {
		o.GuestCallMerge = 60 * time.Second
	}
	p.ops = o
	p.printers = printers
}

// forwardAs 用调用方的登录令牌转发云端（bearer 为空用网关配置的令牌）
func (p *POS) forwardAs(bearer, method, path string, body any) (json.RawMessage, error) {
	asGateway, token := p.leaseToken()
	data, _, err := p.cloud.CallAs(bearer, method, path, asGateway, token, body)
	if cloud.Code(err) == cloud.CodeLeaseTokenStale && p.lease != nil {
		p.lease.Invalidate("在线转发被拒")
	}
	return data, err
}

// online 本次操作能否在线转发；不能时检查能否离线营业
func (p *POS) online() bool { return p.canForward() }

// fallback 转发失败：断网则转离线（返回 nil），其他错误原样返回
func (p *POS) fallback(what string, err error) error {
	if errors.Is(err, cloud.ErrOffline) {
		p.log("%s转发失败（网络不通），转离线记录", what)
		return nil
	}
	return err
}

// commitOp 本地记录与命令日志同一事务（与收银 commit 相同，不需要输出）
func (p *POS) commitOp(cmd *cmdlog.Command, state string, apply func(tx *sql.Tx) error) error {
	_, err := p.commit(cmd, state, apply, nil)
	return err
}

func (p *POS) newOpCommand(typ, key string, offline bool, s *opSession) *cmdlog.Command {
	cmd := p.newCommand(typ, key, "", offline)
	if s != nil {
		cmd.SessionRef = s.Ref
		cmd.SessionID = s.CloudID
	}
	return cmd
}

// ==================== 会话 ====================

// opSession 钟房 / 点单引用的会话：本地会话（经网关开台）或只知道云端编号的会话
type opSession struct {
	Ref     string // 本地会话引用（= 云端开台幂等键）；只知道云端编号时为空
	CloudID int64
	RoomID  int64
	Open    bool
}

// findSession 按本地引用或云端编号找会话；都没有返回 nil
func (p *POS) findSession(q queryer, ref string, cloudID int64) *opSession {
	var s opSession
	var cid sql.NullInt64
	var status string
	var err error
	if ref != "" {
		err = q.QueryRow(`SELECT ref, cloud_id, room_id, status FROM sessions WHERE ref=?`, ref).Scan(&s.Ref, &cid, &s.RoomID, &status)
	} else if cloudID != 0 {
		err = q.QueryRow(`SELECT ref, cloud_id, room_id, status FROM sessions WHERE cloud_id=?`, cloudID).Scan(&s.Ref, &cid, &s.RoomID, &status)
	} else {
		return nil
	}
	if err != nil {
		if cloudID != 0 {
			return &opSession{CloudID: cloudID, Open: true} // 不是经本网关开台的会话：只能在线操作（离线时云端重放按编号定位）
		}
		return nil
	}
	s.CloudID = cid.Int64
	s.Open = status == "OPEN"
	return &s
}

func (p *POS) sessionByRoom(roomID int64) *opSession {
	var ref string
	if err := p.db.QueryRow(`SELECT ref FROM sessions WHERE room_id=? AND status='OPEN'`, roomID).Scan(&ref); err != nil {
		return nil
	}
	return p.findSession(p.db, ref, 0)
}

// ==================== 目录缓存 ====================

func (p *POS) saveCatalog(kind string, payload json.RawMessage) {
	_, _ = p.db.Exec(`INSERT INTO catalog(kind, payload, fetched_at_ms) VALUES(?,?,?)
		ON CONFLICT(kind) DO UPDATE SET payload=excluded.payload, fetched_at_ms=excluded.fetched_at_ms`,
		kind, string(payload), p.clock.NowMs())
}

func (p *POS) loadCatalog(kind string, v any) bool {
	var s string
	if p.db.QueryRow(`SELECT payload FROM catalog WHERE kind=?`, kind).Scan(&s) != nil {
		return false
	}
	return json.Unmarshal([]byte(s), v) == nil
}

type cachedItem struct {
	ID              cloud.FlexInt `json:"id"`
	Name            string        `json:"name"`
	Price           int64         `json:"price"`
	DurationMinutes int           `json:"durationMinutes"`
	Status          int           `json:"status"`
}

type cachedTech struct {
	Technician struct {
		ID     cloud.FlexInt `json:"id"`
		UserID cloud.FlexInt `json:"userId"`
		TechNo string        `json:"techNo"`
		Name   string        `json:"name"`
		Status int           `json:"status"`
	} `json:"technician"`
	SkillItemIDs []cloud.FlexInt `json:"skillItemIds"`
}

type boardEntry struct {
	TechnicianID cloud.FlexInt `json:"technicianId"`
	TechNo       string        `json:"techNo"`
	Name         string        `json:"name"`
	WorkStatus   string        `json:"workStatus"`
	QueueAtUtc   *int64        `json:"queueAtUtc"`
	CurrentClock *struct {
		OrderID cloud.FlexInt `json:"orderId"`
	} `json:"currentClock"`
}

type menuSku struct {
	SkuID       cloud.FlexInt `json:"skuId"`
	ProductName string        `json:"productName"`
	SpecName    string        `json:"specName"`
	Station     string        `json:"station"`
	Price       int64         `json:"price"`
	SoldOut     bool          `json:"soldOut"`
}

type menuCategory struct {
	Name  string    `json:"name"`
	Items []menuSku `json:"items"`
}

func (p *POS) item(id int64) (*cachedItem, bool) {
	var items []cachedItem
	p.loadCatalog("clock.items", &items)
	for i := range items {
		if int64(items[i].ID) == id {
			return &items[i], true
		}
	}
	return nil, false
}

func (p *POS) sku(id int64) (*menuSku, bool) {
	var cats []menuCategory
	p.loadCatalog("service.menu", &cats)
	for _, c := range cats {
		for i := range c.Items {
			if int64(c.Items[i].SkuID) == id {
				return &c.Items[i], true
			}
		}
	}
	return nil, false
}

// RefreshFromCloud 在线且没有待重放命令时：拉取目录（服务项目、技师与技能、排钟看板、菜单），
// 并把云端未结会话上不是经网关写入的明细（顾客 4G 扫码点单等）、云端已确认的加钟镜像到本地，离线结账时应收才完整。
func (p *POS) RefreshFromCloud() {
	p.mu.Lock()
	defer p.mu.Unlock()
	if !p.canForward() {
		return
	}
	get := func(path string) json.RawMessage {
		if !p.cloud.Online() {
			return nil // 拉取途中断网：不再逐个等超时（持锁，会卡住收银）
		}
		data, err := p.forwardAs("", "GET", path, nil)
		if err != nil {
			return nil
		}
		return data
	}
	if d := get("/clock/item/list"); d != nil {
		p.saveCatalog("clock.items", d)
	}
	var techs []cachedTech
	if d := get("/clock/technician/list"); d != nil && json.Unmarshal(d, &techs) == nil {
		p.saveCatalog("clock.technicians", d)
	}
	var board []boardEntry
	if d := get("/clock/board"); d != nil && json.Unmarshal(d, &board) == nil {
		skills := map[int64][]int64{}
		for _, t := range techs {
			var ids []int64
			for _, s := range t.SkillItemIDs {
				ids = append(ids, int64(s))
			}
			skills[int64(t.Technician.ID)] = ids
		}
		now := p.clock.NowMs()
		for _, b := range board {
			q := now
			if b.QueueAtUtc != nil {
				q = *b.QueueAtUtc
			}
			var cur any
			if b.CurrentClock != nil {
				var ref string
				if p.db.QueryRow(`SELECT ref FROM clock_orders WHERE cloud_id=?`, int64(b.CurrentClock.OrderID)).Scan(&ref) == nil {
					cur = ref
				}
			}
			sk, _ := json.Marshal(skills[int64(b.TechnicianID)])
			if skills[int64(b.TechnicianID)] == nil {
				sk = []byte("[]")
			}
			_, _ = p.db.Exec(`INSERT INTO tech_rotation(technician_id, tech_no, name, work_status, queue_at_ms, current_order_ref, skills)
				VALUES(?,?,?,?,?,?,?) ON CONFLICT(technician_id) DO UPDATE SET tech_no=excluded.tech_no, name=excluded.name,
				work_status=excluded.work_status, queue_at_ms=excluded.queue_at_ms, current_order_ref=excluded.current_order_ref,
				skills=excluded.skills`, int64(b.TechnicianID), b.TechNo, b.Name, b.WorkStatus, q, cur, string(sk))
		}
	}
	if d := get("/service/store-menu"); d != nil {
		p.saveCatalog("service.menu", d)
	}
	p.mirrorOpenSessions(get)
	p.mirrorPendingExtensions(get)
}

// mirrorOpenSessions 云端未结会话上本地没有的明细（按幂等键比对）补成镜像行
func (p *POS) mirrorOpenSessions(get func(string) json.RawMessage) {
	rows, err := p.db.Query(`SELECT ref, cloud_id FROM sessions WHERE status='OPEN' AND cloud_id IS NOT NULL`)
	if err != nil {
		return
	}
	type pair struct {
		ref string
		id  int64
	}
	var open []pair
	for rows.Next() {
		var x pair
		if rows.Scan(&x.ref, &x.id) == nil {
			open = append(open, x)
		}
	}
	rows.Close()
	for _, s := range open {
		d := get(fmt.Sprintf("/trade/session/get?id=%d", s.id))
		var detail struct {
			Items []struct {
				ID             cloud.FlexInt `json:"id"`
				ItemType       string        `json:"itemType"`
				Name           string        `json:"name"`
				Quantity       int           `json:"quantity"`
				UnitPrice      int64         `json:"unitPrice"`
				Amount         int64         `json:"amount"`
				IdempotencyKey string        `json:"idempotencyKey"`
				CreatedAtUtc   int64         `json:"createdAtUtc"`
			} `json:"items"`
		}
		if d == nil || json.Unmarshal(d, &detail) != nil {
			continue
		}
		for _, it := range detail.Items {
			key := it.IdempotencyKey
			if key == "" {
				key = "cloud:" + strconv.FormatInt(int64(it.ID), 10)
			}
			res, err := p.db.Exec(`INSERT OR IGNORE INTO items(key, session_ref, item_type, name, quantity, unit_price, amount, at_ms, offline)
				VALUES(?,?,?,?,?,?,?,?,0)`, key, s.ref, it.ItemType, it.Name, it.Quantity, it.UnitPrice, it.Amount, it.CreatedAtUtc)
			if err == nil {
				if n, _ := res.RowsAffected(); n > 0 {
					p.log("镜像云端明细：会话 %s %s %d（%s）", s.ref, it.Name, it.Amount, key)
				}
			}
		}
		p.mirrorSvcOrders(get, s.ref, s.id)
	}
}

// mirrorSvcOrders 云端该会话的点单（含顾客 4G 扫码点单）按云端幂等键镜像到本地 svc_orders（G2）：
// 顾客在线点单其实已成功（只是超时）、随后门店断网又经网关用同一幂等键下单时，网关按键识别为重复，不再记账、不再打印
func (p *POS) mirrorSvcOrders(get func(string) json.RawMessage, ref string, cloudSession int64) {
	d := get(fmt.Sprintf("/service/order/list-by-session?sessionId=%d", cloudSession))
	var list []struct {
		Order struct {
			ID             cloud.FlexInt `json:"id"`
			IdempotencyKey string        `json:"idempotencyKey"`
			Channel        string        `json:"channel"`
			TotalAmount    int64         `json:"totalAmount"`
			RoomID         cloud.FlexInt `json:"roomId"`
		} `json:"order"`
		Lines json.RawMessage `json:"lines"`
	}
	if d == nil || json.Unmarshal(d, &list) != nil {
		return
	}
	for _, o := range list {
		if o.Order.IdempotencyKey == "" {
			continue
		}
		_, _ = p.db.Exec(`INSERT OR IGNORE INTO svc_orders(key, cloud_id, session_ref, cloud_session_id, room_id, channel, total, lines, remark, at_ms, offline)
			VALUES(?,?,?,?,?,?,?,?,NULL,?,0)`, o.Order.IdempotencyKey, int64(o.Order.ID), ref, cloudSession, nullInt(int64(o.Order.RoomID)),
			o.Order.Channel, o.Order.TotalAmount, string(o.Lines), p.clock.NowMs())
	}
}

// mirrorPendingExtensions 本地待确认的加钟：顾客在线（4G）确认后云端已生效，镜像到本地钟单
func (p *POS) mirrorPendingExtensions(get func(string) json.RawMessage) {
	rows, err := p.db.Query(`SELECT e.ref, o.ref, o.cloud_id FROM clock_extensions e JOIN clock_orders o ON o.ref=e.order_ref
		WHERE e.status='PENDING' AND e.cloud_id IS NOT NULL AND o.cloud_id IS NOT NULL`)
	if err != nil {
		return
	}
	type ext struct {
		ref, orderRef string
		orderCloud    int64
	}
	var list []ext
	for rows.Next() {
		var e ext
		if rows.Scan(&e.ref, &e.orderRef, &e.orderCloud) == nil {
			list = append(list, e)
		}
	}
	rows.Close()
	for _, e := range list {
		d := get(fmt.Sprintf("/clock/order/get?id=%d", e.orderCloud))
		var detail struct {
			Order      cloudOrder `json:"order"`
			Extensions []struct {
				IdempotencyKey string `json:"idempotencyKey"`
				Status         string `json:"status"`
			} `json:"extensions"`
		}
		if d == nil || json.Unmarshal(d, &detail) != nil {
			continue
		}
		for _, x := range detail.Extensions {
			if x.IdempotencyKey == e.ref && x.Status != "PENDING" {
				_, _ = p.db.Exec(`UPDATE clock_extensions SET status=?, resolved_at_ms=? WHERE ref=? AND status='PENDING'`,
					x.Status, p.clock.NowMs(), e.ref)
				tx, err := p.db.Begin()
				if err == nil {
					_ = upsertOrderFromCloud(tx, &detail.Order, "", nil)
					_ = tx.Commit()
				}
				p.log("镜像云端加钟结果：%s → %s", e.ref, x.Status)
			}
		}
	}
}

// ==================== 重放结果回填 ====================

// onOpsReplayed 钟房 / 点单命令重放成功：回填云端编号；本地明细的幂等键改成云端账单上的键（后续镜像比对不重复）
func (p *POS) onOpsReplayed(r CommandResult) {
	if r.CloudID == nil {
		return
	}
	id := int64(*r.CloudID)
	cmd, err := cmdlog.Get(p.db, r.IdempotencyKey)
	if err != nil {
		return
	}
	switch r.Type {
	case CmdClockDispatch:
		_, _ = p.db.Exec(`UPDATE clock_orders SET cloud_id=? WHERE ref=?`, id, cmd.ClockRef)
	case CmdClockFinish:
		_, _ = p.db.Exec(`UPDATE items SET key=? WHERE key=?`, fmt.Sprintf("clock:%d", id), "clock:"+cmd.ClockRef)
	case CmdClockExtend:
		_, _ = p.db.Exec(`UPDATE clock_extensions SET cloud_id=? WHERE ref=?`, id, cmd.ExtensionRef)
	case CmdSvcOrder:
		_, _ = p.db.Exec(`UPDATE svc_orders SET cloud_id=? WHERE key=?`, id, cmd.IdempotencyKey)
		prefix := "svc:" + cmd.IdempotencyKey + ":"
		cloudPrefix := fmt.Sprintf("svc:%d:", id)
		var mirrored int
		_ = p.db.QueryRow(`SELECT COUNT(*) FROM items WHERE substr(key, 1, ?)=?`, len(cloudPrefix), cloudPrefix).Scan(&mirrored)
		if mirrored > 0 {
			// 云端按幂等键去重（同一单已在线成功、本地也已镜像）：去掉离线重复记的明细，本地账单与云端一致
			_, _ = p.db.Exec(`DELETE FROM items WHERE substr(key, 1, ?)=?`, len(prefix), prefix)
			p.log("点单 %s 云端已有（%d），去掉本地重复明细", cmd.IdempotencyKey, id)
		} else {
			_, _ = p.db.Exec(`UPDATE items SET key=? || substr(key, ?) WHERE substr(key, 1, ?)=?`,
				cloudPrefix, len(prefix)+1, len(prefix), prefix)
		}
	case CmdSvcCall:
		_, _ = p.db.Exec(`UPDATE svc_calls SET cloud_id=? WHERE ref=?`, id, cmd.CallRef)
	}
}

// ==================== 打印 ====================

func (p *POS) print(deviceCode string, job printer.Job) {
	if deviceCode == "" {
		return
	}
	d, ok := p.printers[deviceCode]
	if !ok {
		p.log("打印机 %s 未配置，跳过：%s", deviceCode, job.Title)
		return
	}
	if err := d.Print(printer.Encode(job)); err != nil {
		p.log("打印失败（%s）：%v", deviceCode, err)
	}
}

// ==================== 工具 ====================

func sha256Hex(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

func nullInt(v int64) any {
	if v == 0 {
		return nil
	}
	return v
}

func boolInt(b bool) int { return store.B2I(b) }

// ProxyGet 只读接口：在线（且没有待重放命令）转发云端，否则用网关本地数据
func (p *POS) ProxyGet(bearer, path string, local func() any) (any, error) {
	if p.online() {
		p.mu.Lock()
		data, err := p.forwardAs(bearer, "GET", path, nil)
		p.mu.Unlock()
		if err == nil {
			return data, nil
		}
		if !errors.Is(err, cloud.ErrOffline) {
			return nil, err
		}
	}
	return local(), nil
}

// LocalOrders 本地钟单（演练、排障）
func (p *POS) LocalOrders() []map[string]any {
	p.mu.Lock()
	defer p.mu.Unlock()
	rows, err := p.db.Query(`SELECT ` + orderCols + ` FROM clock_orders ORDER BY dispatched_at_ms`)
	if err != nil {
		return nil
	}
	defer rows.Close()
	var out []map[string]any
	for rows.Next() {
		if o, err := scanOrder(rows); err == nil {
			out = append(out, orderView(o, ""))
		}
	}
	return out
}
