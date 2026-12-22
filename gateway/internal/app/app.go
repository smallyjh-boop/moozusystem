// Package app 组装网关各模块，提供收银台 / 运维本地接口。
package app

import (
	"context"
	"database/sql"
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"path/filepath"
	"sync"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/config"
	"moozu/gateway/internal/devicechan"
	"moozu/gateway/internal/lease"
	"moozu/gateway/internal/pos"
	"moozu/gateway/internal/printer"
	"moozu/gateway/internal/relay"
	"moozu/gateway/internal/store"
)

type App struct {
	cfg     *config.Config
	db      *sql.DB
	clock   *clock.Clock
	cloud   *cloud.Client
	lease   *lease.Manager
	relays  *relay.Manager
	pos     *pos.POS
	channel *devicechan.Client
	// guestBase 网关店内访问地址（上报云端、桌贴码清单用；空 = 顾客手机访问不到）
	guestBase string

	evMu   sync.Mutex
	events []string

	staff staffGuard
	// syncKick 员工断网页写入后立即尝试重放（网络通时操作马上到云端，不等下一次心跳）
	syncKick chan struct{}
}

func New(cfg *config.Config) (*App, error) {
	db, err := store.Open(cfg.DataDir)
	if err != nil {
		return nil, err
	}
	a := &App{cfg: cfg, db: db, clock: clock.New(), syncKick: make(chan struct{}, 1)}
	a.guestBase = GuestBaseURL(cfg.Ops.GuestBaseURL, cfg.Listen, nil)
	a.cloud = cloud.New(cfg.Cloud.BaseURL, cfg.Cloud.TenantID, cfg.Cloud.StoreID, a.clock,
		time.Duration(cfg.Cloud.TimeoutMs)*time.Millisecond)
	// 长轮询的超时要长于轮询等待，否则空闲时每次都"超时"、会被当成断网
	a.cloud.PollHTTP = &http.Client{Timeout: time.Duration(cfg.Channel.PollWaitMs+cfg.Cloud.TimeoutMs) * time.Millisecond}
	a.cloud.Token = cfg.Cloud.Token
	a.cloud.DeviceCode, a.cloud.DeviceSecret = cfg.Cloud.DeviceCode, cfg.Cloud.DeviceSecret
	a.cloud.EdgeSecret = cfg.Cloud.EdgeSharedSecret
	if cfg.Lease.Enabled {
		a.lease = lease.New(a.cloud, time.Duration(cfg.Lease.ReacquireDelayMs)*time.Millisecond, a.event)
	}
	// 继电器状态变化 → 设备通道上报（通道在下面创建，回调里延迟取用）
	a.relays = relay.NewManager(db, func(ch relay.Change) {
		if a.channel != nil {
			a.channel.EnqueueRelayChange(ch)
		}
	})
	for _, r := range cfg.Relays {
		var d relay.Driver
		switch r.Driver {
		case "", "sim":
			d = relay.NewSim(r.FailFirst)
		case "modbus-tcp":
			unit := 1
			if r.UnitID != nil {
				unit = *r.UnitID
			}
			d = &relay.ModbusTCP{Addr: r.Addr, UnitID: byte(unit), Coil: uint16(r.Coil),
				Timeout: time.Duration(r.TimeoutMs) * time.Millisecond, Retries: retries(r.Retries, 2), Verify: r.Verify}
		default:
			return nil, fmt.Errorf("未知继电器驱动 %q（真实驱动实现 relay.Driver 后在这里注册）", r.Driver)
		}
		a.relays.Add(r.DeviceCode, int64(r.RoomID), d)
	}
	printers := map[string]printer.Driver{}
	for _, p := range cfg.Printers {
		switch p.Driver {
		case "", "sim-file":
			path := p.Path
			if path == "" {
				path = filepath.Join(cfg.DataDir, p.DeviceCode+".escpos")
			}
			printers[p.DeviceCode] = &printer.SimFile{Path: path}
		case "tcp9100":
			printers[p.DeviceCode] = &printer.TCP{Addr: p.Addr, Timeout: time.Duration(p.TimeoutMs) * time.Millisecond,
				Retries: retries(p.Retries, 1), StatusQuery: p.StatusQuery}
		default:
			return nil, fmt.Errorf("未知打印驱动 %q", p.Driver)
		}
	}
	var rooms []pos.Room
	for _, r := range cfg.Rooms {
		rooms = append(rooms, pos.Room{ID: int64(r.ID), RoomType: r.RoomType})
	}
	a.pos = pos.New(db, a.cloud, a.clock, a.lease, a.relays,
		pos.Options{Rooms: rooms, AllowPlaceholder: cfg.Pricing.AllowPlaceholder, PerHour: cfg.Pricing.PerHour,
			DefaultPerHour: cfg.Pricing.DefaultPerHour}, a.event)
	a.pos.SetOps(pos.OpsOptions{
		ExtensionConfirmTTL:    time.Duration(cfg.Ops.ExtensionConfirmTTLMinutes) * time.Minute,
		RequireCustomerConfirm: *cfg.Ops.RequireCustomerConfirm,
		TicketPrinter:          cfg.Ops.TicketPrinter,
		StationPrinters:        cfg.Ops.StationPrinters,
		ClockPrinter:           cfg.Ops.ClockPrinter,
		ConfirmURL:             confirmURL(cfg.Ops.ConfirmURL, a.guestBase),
		MaxQuantity:            cfg.Ops.MaxQuantity,
		GuestCallMerge:         time.Duration(cfg.Ops.GuestCallMergeSeconds) * time.Second,
		CallPrinter:            cfg.Ops.CallPrinter,
		GuestPass: pos.GuestPassIdentity{TenantID: cfg.Cloud.TenantID, StoreID: cfg.Cloud.StoreID,
			DeviceCode: cfg.Cloud.DeviceCode, DeviceSecret: cfg.Cloud.DeviceSecret},
	}, printers)
	a.channel = devicechan.New(db, a.cloud, a.clock, a.relays, printers, devicechan.Options{
		PollWait: time.Duration(cfg.Channel.PollWaitMs) * time.Millisecond, FirmwareVersion: cfg.FirmwareVersion,
		GuestBaseURL: a.guestBase}, a.event)
	a.channel.LocalAuthority = func() bool { return a.pos.PendingCount() > 0 }
	a.channel.SvcTicket = a.pos.PrintCloudTicket
	return a, nil
}

// retries 配置的重试次数：0（未填）取默认值，负数表示不重试
func retries(v, def int) int {
	switch {
	case v < 0:
		return 0
	case v == 0:
		return def
	default:
		return v
	}
}

func (a *App) event(format string, args ...any) {
	msg := fmt.Sprintf("[mono=%dms] ", a.clock.MonoMs()) + fmt.Sprintf(format, args...)
	log.Println(msg)
	a.evMu.Lock()
	a.events = append(a.events, msg)
	if len(a.events) > 200 {
		a.events = a.events[len(a.events)-200:]
	}
	a.evMu.Unlock()
}

// Run 启动后台循环与本地接口，直到 ctx 结束
func (a *App) Run(ctx context.Context) error {
	defer a.db.Close()
	var wg sync.WaitGroup
	if a.lease != nil {
		wg.Add(1)
		go func() {
			defer wg.Done()
			t := time.NewTicker(time.Duration(a.cfg.Lease.HeartbeatMs) * time.Millisecond)
			defer t.Stop()
			for {
				a.lease.Tick()
				a.pos.Sync()
				select {
				case <-ctx.Done():
					return
				case <-t.C:
				case <-a.syncKick:
				}
			}
		}()
	}
	wg.Add(1)
	go func() {
		defer wg.Done()
		a.channel.Run(ctx)
	}()
	// 钟房本地计时（到点提醒、离线确认码过期）+ 在线时定期拉目录、镜像云端未结会话
	wg.Add(1)
	go func() {
		defer wg.Done()
		t := time.NewTicker(time.Second)
		defer t.Stop()
		refreshEvery := time.Duration(a.cfg.Ops.CatalogRefreshMs) * time.Millisecond
		var lastRefresh, lastNames time.Time
		namesWait := time.Duration(0)
		for {
			a.pos.ClockTick()
			if time.Since(lastRefresh) >= refreshEvery {
				if a.pos.RefreshFromCloud() {
					lastRefresh = time.Now()
				}
			}
			if time.Since(lastNames) >= namesWait {
				namesWait = refreshEvery // 没拉全：下一轮再试
				if a.pos.RefreshStaffCatalog() {
					namesWait = 10 * refreshEvery // 门店名、客位变化少，拉得稀一些
				}
				lastNames = time.Now()
			}
			select {
			case <-ctx.Done():
				return
			case <-t.C:
			}
		}
	}()
	srv := &http.Server{Addr: a.cfg.Listen, Handler: a.LocalHandler(), ReadHeaderTimeout: 5 * time.Second}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = srv.Shutdown(shutdown)
	}()
	a.event("网关启动：设备 %s，门店 %s，本地接口 %s，租约 %v，店内访问地址 %q", a.cfg.Cloud.DeviceCode, a.cfg.Cloud.StoreID,
		a.cfg.Listen, a.lease != nil, a.guestBase)
	err := srv.ListenAndServe()
	wg.Wait()
	if err == http.ErrServerClosed {
		return nil
	}
	return err
}

// Status 运维状态
func (a *App) Status() map[string]any {
	st := a.pos.Status()
	st["deviceCode"] = a.cfg.Cloud.DeviceCode
	st["netUp"] = a.cloud.Reachable()
	st["guestBaseUrl"] = a.guestBase
	st["clockAnchored"] = a.clock.Anchored()
	st["cloudTimeEstimateMs"] = a.clock.NowMs()
	st["monoMs"] = a.clock.MonoMs()
	st["channel"] = a.channel.Status()
	st["relays"] = a.relays.States()
	if a.lease != nil {
		st["lease"] = a.lease.Status()
	} else {
		st["lease"] = map[string]any{"haveLease": false, "disabled": true}
	}
	a.evMu.Lock()
	st["events"] = append([]string(nil), a.events...)
	a.evMu.Unlock()
	return st
}

// LocalHandler 对外监听用的完整处理链：跨源 → 鉴权 → 接口
func (a *App) LocalHandler() http.Handler {
	return withCORS(guardLocalAPI(a.cfg, a.pos.StaffTokenOK, a.Handler()))
}

// Handler 本地接口：只监听店内网段（收银台、运维）；鉴权见 guardLocalAPI（localApiToken），部署时仍用防火墙限制来源
func (a *App) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /status", func(w http.ResponseWriter, r *http.Request) { writeJSON(w, 200, a.Status()) })
	mux.HandleFunc("POST /pos/open", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			RoomID     config.ID `json:"roomId"`
			GuestCount int       `json:"guestCount"`
		}
		if !readJSON(w, r, &req) {
			return
		}
		out, err := a.pos.Open(int64(req.RoomID), req.GuestCount)
		reply(w, out, err)
	})
	mux.HandleFunc("POST /pos/add-item", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			SessionRef string `json:"sessionRef"`
			ItemType   string `json:"itemType"`
			Name       string `json:"name"`
			Quantity   int    `json:"quantity"`
			UnitPrice  int64  `json:"unitPrice"`
		}
		if !readJSON(w, r, &req) {
			return
		}
		out, err := a.pos.AddItem(req.SessionRef, req.ItemType, req.Name, req.Quantity, req.UnitPrice)
		reply(w, out, err)
	})
	mux.HandleFunc("POST /pos/settle-cash", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			SessionRef string `json:"sessionRef"`
		}
		if !readJSON(w, r, &req) {
			return
		}
		out, err := a.pos.SettleCash(req.SessionRef)
		reply(w, out, err)
	})
	// 到此刻的应收（不落库，与断网结账同一算法）：ref = 会话引用或云端会话编号
	mux.HandleFunc("GET /pos/estimate", func(w http.ResponseWriter, r *http.Request) {
		v, err := a.pos.EstimateDue(r.URL.Query().Get("ref"))
		if err != nil {
			reply(w, nil, err)
			return
		}
		writeJSON(w, 200, v)
	})
	a.registerOps(mux)
	a.registerStaff(mux)
	// 演练：模拟断网 / 恢复
	mux.HandleFunc("POST /debug/network", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Up bool `json:"up"`
		}
		if !readJSON(w, r, &req) {
			return
		}
		a.cloud.SetNetUp(req.Up)
		a.event("演练：网络 %s", map[bool]string{true: "恢复", false: "断开"}[req.Up])
		writeJSON(w, 200, map[string]any{"netUp": req.Up})
	})
	return mux
}

func readJSON(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(v); err != nil {
		writeJSON(w, 400, map[string]any{"code": 400, "msg": "请求格式不正确：" + err.Error()})
		return false
	}
	return true
}

func reply(w http.ResponseWriter, out map[string]any, err error) {
	if err != nil {
		if pe, ok := err.(*pos.Error); ok {
			writeJSON(w, 409, pe)
			return
		}
		if ce, ok := err.(*cloud.Error); ok {
			writeJSON(w, 409, map[string]any{"code": ce.Code, "msg": ce.Msg})
			return
		}
		writeJSON(w, 500, map[string]any{"code": 500, "msg": err.Error()})
		return
	}
	writeJSON(w, 200, out)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
