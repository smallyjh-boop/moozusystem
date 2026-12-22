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

// opSession 钟房 / 点单引用的会话：本地会话（经网关开台，或从云端镜像），或只知道云端编号的会话
type opSession struct {
	Ref     string // 本地会话引用（开台幂等键，或镜像会话的 c<云端编号>）；还没镜像、只知道云端编号时为空
	CloudID int64
	RoomID  int64
	Open    bool
}

// findSession 按本地引用或云端编号找会话（并入的会话返回主会话）；都没有返回 nil
func (p *POS) findSession(q queryer, ref string, cloudID int64) *opSession {
	return findSessionTx(q, ref, cloudID)
}

func findSessionTx(q queryer, ref string, cloudID int64) *opSession {
	const cols = `SELECT ref, cloud_id, room_id, status FROM sessions WHERE `
	var s opSession
	var cid sql.NullInt64
	var status string
	scan := func(where string, arg any) bool {
		return q.QueryRow(cols+where, arg).Scan(&s.Ref, &cid, &s.RoomID, &status) == nil
	}
	found := false
	switch {
	case ref != "":
		found = scan(`ref=?`, ref)
	case cloudID != 0:
		found = scan(`ref=(SELECT session_ref FROM session_merged WHERE cloud_id=?)`, cloudID) || scan(`cloud_id=?`, cloudID)
	}
	if !found {
		if cloudID != 0 {
			return &opSession{CloudID: cloudID, Open: true} // 还没镜像到本地的会话：只能在线操作
		}
		return nil
	}
	s.CloudID = cid.Int64
	s.Open = status == "OPEN"
	return &s
}

func (p *POS) sessionByRoom(roomID int64) *opSession {
	ref := p.roomSession(roomID, `'OPEN'`)
	if ref == "" {
		return nil
	}
	return p.findSession(p.db, ref, 0)
}

// ==================== 目录缓存 ====================

const upsertCatalog = `INSERT INTO catalog(kind, payload, fetched_at_ms) VALUES(?,?,?)
	ON CONFLICT(kind) DO UPDATE SET payload=excluded.payload, fetched_at_ms=excluded.fetched_at_ms`

func (p *POS) saveCatalog(kind string, payload json.RawMessage) {
	_, _ = p.db.Exec(upsertCatalog, kind, string(payload), p.clock.NowMs())
}

func saveCatalogTx(tx *sql.Tx, kind string, payload json.RawMessage, atMs int64) error {
	_, err := tx.Exec(upsertCatalog, kind, string(payload), atMs)
	return err
}

func (p *POS) loadCatalog(kind string, v any) bool { return loadCatalogFrom(p.db, kind, v) }

func loadCatalogFrom(q queryer, kind string, v any) bool {
	var s string
	if q.QueryRow(`SELECT payload FROM catalog WHERE kind=?`, kind).Scan(&s) != nil {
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
// 并镜像本店全部未结会话与计价配置（mirror.go）。网络一断就停下，不让后面的请求逐个等超时、占着锁。
// 返回 false = 还没取得租约（刚启动），调用方应尽快重试，不等下一个周期。
func (p *POS) RefreshFromCloud() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if !p.canForward() {
		return true
	}
	if p.lease != nil && !p.lease.Have() {
		return false
	}
	offline := false
	get := func(path string) json.RawMessage {
		if offline {
			return nil
		}
		data, err := p.forwardAs("", "GET", path, nil)
		if err != nil {
			offline = errors.Is(err, cloud.ErrOffline)
			return nil
		}
		return data
	}
	// 会话镜像放最前：断网结账最依赖它；钟单先镜像，排钟看板才能对上"正在做的钟"
	if err := p.mirrorCloud(); err != nil {
		if err.Error() != p.mirrorErr {
			p.log("镜像云端会话失败：%v", err)
		}
		p.mirrorErr = err.Error()
		offline = errors.Is(err, cloud.ErrOffline)
	} else {
		p.mirrorErr = ""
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
	p.mirrorPendingExtensions(get)
	return true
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
