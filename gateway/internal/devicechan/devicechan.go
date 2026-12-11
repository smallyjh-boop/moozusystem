// Package devicechan 设备通道客户端（HTTP 长轮询，协议见 docs/device-protocol.md）：
// 网关以自己的一机一密钥代管下级继电器 / 打印机：轮询取期望状态与事件 → 驱动执行 → 上报实际状态。
//
//   - 状态（继电器通电、升级）：期望 + 版本；执行后带"已应用版本"上报；收到同一版本的重发也再执行一次（纠正被手动拨动的继电器）
//   - 事件（打印）：按消息 ID 幂等（本地 seen_events），处理后上行 printer.done
//   - 断网：上报写进本地 report_outbox（带网关估算的变化时间），恢复后先补报再轮询
//   - 本地权威：有未重放的离线收银命令时，不执行云端的通电期望（云端此时还不知道离线结账，旧期望会把刚断的电重新合上）
package devicechan

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"sync"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/printer"
	"moozu/gateway/internal/relay"
)

type Options struct {
	PollWait        time.Duration
	FirmwareVersion string
	// GuestBaseURL 网关店内访问地址（G2）：每次轮询带上（guestBaseUrl，空串表示没有，云端清空），云端存最新值，顾客扫包房码时下发
	GuestBaseURL string
}

type Client struct {
	db       *sql.DB
	cloud    *cloud.Client
	clock    *clock.Clock
	relays   *relay.Manager
	printers map[string]printer.Driver
	opts     Options
	log      func(string, ...any)
	// LocalAuthority 返回 true 时跳过云端的通电期望（有未重放的离线命令）
	LocalAuthority func() bool
	// SvcTicket 处理云端出品单事件 svc.ticket（G3，发给网关自身）：按点单幂等键 + 档口去重后按档口打印；
	// 返回处理结果（PRINTED / DUPLICATE / NO_PRINTER），上行 svc.ticket.done 回报云端（云端据此确认、未确认的会重发）
	SvcTicket func(payload json.RawMessage) (string, error)

	mu        sync.Mutex
	known     map[string]int64
	firmware  map[string]string
	lastOK    time.Time
	lastErr   string
	polls     int
	events    int
	skipped   int
	revoked   bool
	flushWake chan struct{}
}

func New(db *sql.DB, c *cloud.Client, clk *clock.Clock, r *relay.Manager, printers map[string]printer.Driver,
	opts Options, log func(string, ...any)) *Client {
	cl := &Client{db: db, cloud: c, clock: clk, relays: r, printers: printers, opts: opts, log: log,
		known: map[string]int64{}, firmware: map[string]string{}, flushWake: make(chan struct{}, 1)}
	rows, err := db.Query(`SELECT device_code, version FROM known_versions`)
	if err == nil {
		for rows.Next() {
			var code string
			var v int64
			if rows.Scan(&code, &v) == nil {
				cl.known[code] = v
			}
		}
		rows.Close()
	}
	cl.firmware[c.DeviceCode] = opts.FirmwareVersion
	return cl
}

// EnqueueRelayChange 继电器状态变化 → 写上报缓冲（与断网无关，统一先落库再发，保证不丢）
func (c *Client) EnqueueRelayChange(ch relay.Change) {
	reported, _ := json.Marshal(map[string]any{"power": ch.Power})
	if _, err := c.db.Exec(`INSERT INTO report_outbox(device_code, reported, applied_version, changed_at_ms) VALUES(?,?,?,?)`,
		ch.DeviceCode, string(reported), ch.AppliedVersion, ch.ChangedAtMs); err != nil {
		c.log("写上报缓冲失败：%v", err)
		return
	}
	select {
	case c.flushWake <- struct{}{}:
	default:
	}
}

func (c *Client) enqueueReport(code string, reported map[string]any, applied *int64) {
	b, _ := json.Marshal(reported)
	_, _ = c.db.Exec(`INSERT INTO report_outbox(device_code, reported, applied_version, changed_at_ms) VALUES(?,?,?,?)`,
		code, string(b), applied, c.clock.NowMs())
}

// Run 主循环：补报 → 轮询 → 执行；断网时短暂休眠重试
func (c *Client) Run(ctx context.Context) {
	for ctx.Err() == nil {
		if err := c.Once(ctx); err != nil {
			wait := time.Second
			if cloud.Code(err) == cloud.CodeDeviceRevoked || cloud.Code(err) == cloud.CodeDeviceAuthFailed {
				wait = 30 * time.Second // 被吊销 / 密钥错误：不要狂刷云端
			}
			select {
			case <-ctx.Done():
				return
			case <-time.After(wait):
			case <-c.flushWake:
			}
		}
	}
}

// Once 一轮：补报缓冲、长轮询一次、处理结果
func (c *Client) Once(ctx context.Context) error {
	if err := c.Flush(); err != nil {
		return c.fail(err)
	}
	body := map[string]any{"waitMs": c.opts.PollWait.Milliseconds(), "known": c.knownCopy(),
		"childrenOnline": c.childrenOnline(), "guestBaseUrl": c.opts.GuestBaseURL}
	data, _, err := c.cloud.Device("poll", body)
	if err != nil {
		return c.fail(err)
	}
	var resp struct {
		ServerTimeMs    int64 `json:"serverTimeMs"`
		UpgradeBlackout bool  `json:"upgradeBlackout"`
		Shadows         []struct {
			DeviceCode string         `json:"deviceCode"`
			DeviceType string         `json:"deviceType"`
			Version    int64          `json:"version"`
			Desired    map[string]any `json:"desired"`
		} `json:"shadows"`
		Events []struct {
			DeviceCode string          `json:"deviceCode"`
			MsgID      string          `json:"msgId"`
			Type       string          `json:"type"`
			Payload    json.RawMessage `json:"payload"`
		} `json:"events"`
	}
	if err := json.Unmarshal(data, &resp); err != nil {
		return c.fail(err)
	}
	c.clock.Anchor(resp.ServerTimeMs, 0)
	c.mu.Lock()
	c.lastOK, c.lastErr, c.polls, c.revoked = time.Now(), "", c.polls+1, false
	c.mu.Unlock()
	skippedAny := false
	for _, s := range resp.Shadows {
		if !c.applyShadow(s.DeviceCode, s.Version, s.Desired) {
			skippedAny = true
		}
	}
	for _, e := range resp.Events {
		c.handleEvent(e.DeviceCode, e.MsgID, e.Type, e.Payload)
	}
	if err := c.Flush(); err != nil {
		return c.fail(err)
	}
	if skippedAny {
		// 本地权威期间跳过的期望下次轮询还会立刻返回：稍等，避免空转
		select {
		case <-ctx.Done():
		case <-time.After(c.opts.PollWait):
		}
	}
	return nil
}

func (c *Client) fail(err error) error {
	c.mu.Lock()
	c.lastErr = err.Error()
	if cloud.Code(err) == cloud.CodeDeviceRevoked {
		if !c.revoked {
			c.log("网关设备已被云端吊销：停止下发执行，联系平台重新注册")
		}
		c.revoked = true
	}
	c.mu.Unlock()
	return err
}

// applyShadow 执行一个期望状态；返回 false 表示本次跳过（本地权威）
func (c *Client) applyShadow(code string, version int64, desired map[string]any) bool {
	v := version
	if power, ok := desired["power"].(bool); ok && c.relays.Has(code) {
		if c.LocalAuthority != nil && c.LocalAuthority() {
			c.mu.Lock()
			c.skipped++
			c.mu.Unlock()
			return false
		}
		if err := c.relays.Apply(code, power, c.clock.NowMs(), "CLOUD", &v, true); err != nil {
			c.log("继电器 %s 执行失败（等待云端对账重发）：%v", code, err)
			return true // 不记已知版本以外的东西：云端按不一致重发
		}
	}
	if fw, ok := desired["firmware"].(map[string]any); ok {
		c.applyFirmware(code, fw, &v)
	}
	c.setKnown(code, version)
	return true
}

// applyFirmware 模拟升级：下载、校验 sha256、切换版本后上报（真实实现：下载到备用分区，校验后重启切换，失败回滚）
func (c *Client) applyFirmware(code string, fw map[string]any, applied *int64) {
	target, _ := fw["version"].(string)
	c.mu.Lock()
	current := c.firmware[code]
	c.mu.Unlock()
	if target == "" || target == current {
		return
	}
	c.log("设备 %s 升级 %s → %s（模拟：%v）", code, current, target, fw["url"])
	c.mu.Lock()
	c.firmware[code] = target
	c.mu.Unlock()
	c.enqueueReport(code, map[string]any{"firmwareVersion": target}, applied)
}

func (c *Client) handleEvent(code, msgID, typ string, payload json.RawMessage) {
	res, err := c.db.Exec(`INSERT OR IGNORE INTO seen_events(msg_id, device_code, at_ms) VALUES(?,?,?)`, msgID, code, c.clock.NowMs())
	if err != nil {
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return // 重复下发：已处理过
	}
	c.mu.Lock()
	c.events++
	c.mu.Unlock()
	switch typ {
	case "printer.print":
		p, ok := c.printers[code]
		if !ok {
			c.log("打印事件 %s 的打印机 %s 不归本网关管", msgID, code)
			return
		}
		var job printer.Job
		_ = json.Unmarshal(payload, &job)
		job.MsgID = msgID
		status := "OK"
		if err := p.Print(printer.Encode(job)); err != nil {
			status = "FAILED"
			c.log("打印失败 %s：%v", msgID, err)
		}
		done, _ := json.Marshal(map[string]any{"msgId": msgID, "status": status})
		_, _ = c.db.Exec(`INSERT OR IGNORE INTO uplink_outbox(msg_id, device_code, type, payload) VALUES(?,?,?,?)`,
			"done-"+msgID, code, "printer.done", string(done))
	case "svc.ticket":
		if c.SvcTicket == nil {
			c.log("出品单事件 %s：网关没有启用点单模块，忽略", msgID)
			return
		}
		status, err := c.SvcTicket(payload)
		if err != nil {
			c.log("出品单事件 %s 处理失败：%v", msgID, err)
			status = "FAILED"
		}
		done, _ := json.Marshal(map[string]any{"msgId": msgID, "status": status})
		_, _ = c.db.Exec(`INSERT OR IGNORE INTO uplink_outbox(msg_id, device_code, type, payload) VALUES(?,?,?,?)`,
			"done-"+msgID, code, "svc.ticket.done", string(done))
	default:
		c.log("未知事件类型 %s（%s），忽略", typ, msgID)
	}
}

// Flush 补报缓冲的上报与上行事件（断网时返回 ErrOffline，数据留在本地）
func (c *Client) Flush() error {
	for {
		rows, err := c.db.Query(`SELECT id, device_code, reported, applied_version, changed_at_ms FROM report_outbox ORDER BY id LIMIT 50`)
		if err != nil {
			return err
		}
		var ids []int64
		var items []map[string]any
		for rows.Next() {
			var id, at int64
			var code, reported string
			var applied sql.NullInt64
			if rows.Scan(&id, &code, &reported, &applied, &at) != nil {
				continue
			}
			var r map[string]any
			_ = json.Unmarshal([]byte(reported), &r)
			item := map[string]any{"deviceCode": code, "reported": r, "changedAtMs": at}
			if applied.Valid {
				item["appliedVersion"] = applied.Int64
			}
			ids = append(ids, id)
			items = append(items, item)
		}
		rows.Close()
		if len(items) == 0 {
			break
		}
		if _, _, err := c.cloud.Device("report", map[string]any{"reports": items}); err != nil {
			if errors.Is(err, cloud.ErrOffline) || cloud.Code(err) == 0 {
				return err
			}
			c.log("上报被云端拒绝（丢弃这批）：%v", err)
		}
		for _, id := range ids {
			_, _ = c.db.Exec(`DELETE FROM report_outbox WHERE id=?`, id)
		}
	}
	rows, err := c.db.Query(`SELECT msg_id, device_code, type, payload FROM uplink_outbox LIMIT 50`)
	if err != nil {
		return err
	}
	var events []map[string]any
	for rows.Next() {
		var id, code, typ, payload string
		if rows.Scan(&id, &code, &typ, &payload) == nil {
			events = append(events, map[string]any{"msgId": id, "deviceCode": code, "type": typ,
				"payload": json.RawMessage(payload)})
		}
	}
	rows.Close()
	if len(events) > 0 {
		if _, _, err := c.cloud.Device("uplink", map[string]any{"events": events}); err != nil &&
			(errors.Is(err, cloud.ErrOffline) || cloud.Code(err) == 0) {
			return err
		}
		for _, e := range events {
			_, _ = c.db.Exec(`DELETE FROM uplink_outbox WHERE msg_id=?`, e["msgId"])
		}
	}
	return nil
}

func (c *Client) childrenOnline() []string {
	out := c.relays.Healthy()
	for code, p := range c.printers {
		if p.Healthy() {
			out = append(out, code)
		}
	}
	return out
}

func (c *Client) knownCopy() map[string]int64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make(map[string]int64, len(c.known))
	for k, v := range c.known {
		out[k] = v
	}
	return out
}

func (c *Client) setKnown(code string, v int64) {
	c.mu.Lock()
	if c.known[code] >= v {
		c.mu.Unlock()
		return
	}
	c.known[code] = v
	c.mu.Unlock()
	_, _ = c.db.Exec(`INSERT INTO known_versions(device_code, version) VALUES(?,?)
		ON CONFLICT(device_code) DO UPDATE SET version=excluded.version`, code, v)
}

// Online 最近一次轮询成功且未超过两个轮询周期
func (c *Client) Online() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return !c.lastOK.IsZero() && time.Since(c.lastOK) < 2*c.opts.PollWait+5*time.Second && c.cloud.NetUp()
}

func (c *Client) Status() map[string]any {
	var buffered, uplinks int
	_ = c.db.QueryRow(`SELECT COUNT(*) FROM report_outbox`).Scan(&buffered)
	_ = c.db.QueryRow(`SELECT COUNT(*) FROM uplink_outbox`).Scan(&uplinks)
	online := c.Online()
	c.mu.Lock()
	defer c.mu.Unlock()
	return map[string]any{"online": online, "polls": c.polls, "events": c.events, "lastError": c.lastErr,
		"bufferedReports": buffered, "bufferedUplinks": uplinks, "skippedByLocalAuthority": c.skipped,
		"known": c.known, "firmware": c.firmware, "revoked": c.revoked, "guestBaseUrl": c.opts.GuestBaseURL}
}
