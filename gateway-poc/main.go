// 门店网关原型（T6 离线演练）：租约制 + 本地 SQLite 记账 + 命令日志重放。
//
// 收银台接口（店内局域网）：
//
//	POST /pos/open        {"roomId":1,"guestCount":2}
//	POST /pos/add-item    {"sessionRef":"...","itemType":"PRODUCT","name":"啤酒","quantity":2,"unitPrice":1500}
//	POST /pos/settle-cash {"sessionRef":"..."}
//	GET  /pos/session?ref=...   GET /pos/sessions
//
// 运维 / 演练接口：
//
//	GET  /gw/status                 租约、时钟、命令日志状态、事件
//	POST /gw/network {"up":false}   模拟断网（网关停止对云端的一切请求）
//	POST /gw/resync-all             把已同步的离线命令再上传一遍（验证幂等）
//	GET  /gw/log                    本地命令日志
package main

import (
	"database/sql"
	"encoding/json"
	"errors"
	"flag"
	"log"
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

func main() {
	listen := flag.String("listen", "127.0.0.1:18090", "收银台接口监听地址")
	cloudURL := flag.String("cloud", "http://127.0.0.1:48082", "云端地址")
	tenant := flag.String("tenant", "", "租户编号")
	store := flag.String("store", "", "门店编号")
	gatewayID := flag.String("gateway-id", "gw-01", "网关编号")
	dbPath := flag.String("db", "gateway.db", "本地 SQLite 文件")
	heartbeat := flag.Duration("heartbeat", 0, "心跳间隔（默认租约有效期的 1/3）")
	reacquire := flag.Duration("reacquire-delay", 5*time.Second, "交还租约后多久重新获取（回到常态）")
	prices := flag.String("prices", "", "房型每小时单价，如 KTV_MEDIUM=10000,KTV_LARGE=20000")
	defaultPrice := flag.Int64("default-price", 10000, "未配置房型的每小时单价（与云端默认一致）")
	flag.Parse()
	token := os.Getenv("MOOZU_GW_ACCESS_TOKEN")
	secret := os.Getenv("MOOZU_EDGE_SECRET")
	if *tenant == "" || *store == "" || token == "" || secret == "" {
		log.Fatal("需要 -tenant -store，以及环境变量 MOOZU_GW_ACCESS_TOKEN、MOOZU_EDGE_SECRET")
	}

	db, err := sql.Open("sqlite", *dbPath+"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)&_pragma=synchronous(FULL)")
	if err != nil {
		log.Fatal(err)
	}
	db.SetMaxOpenConns(1)
	clock := NewClock()
	cloud := &Cloud{Base: strings.TrimRight(*cloudURL, "/"), Tenant: *tenant, Store: *store, Token: token,
		GatewayID: *gatewayID, Secret: secret, Clock: clock, HTTP: &http.Client{Timeout: 5 * time.Second}}
	cloud.NetUp.Store(true)
	g := &Gateway{db: db, cloud: cloud, clock: clock, perHour: map[string]int64{}, defaultPerHour: *defaultPrice,
		reacquireDelay: *reacquire, leaseTTL: 30 * time.Second}
	for _, kv := range strings.Split(*prices, ",") {
		if k, v, ok := strings.Cut(kv, "="); ok {
			p, _ := strconv.ParseInt(v, 10, 64)
			g.perHour[k] = p
		}
	}
	if err := g.initDB(); err != nil {
		log.Fatal(err)
	}
	if err := g.syncRooms(); err != nil {
		log.Printf("同步包房失败（使用本地缓存）：%v", err)
	}
	g.Tick()
	go func() {
		for {
			interval := *heartbeat
			if interval == 0 {
				interval = g.leaseTTL / 3
			}
			time.Sleep(interval)
			g.Tick()
		}
	}()

	mux := http.NewServeMux()
	mux.HandleFunc("POST /pos/open", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			RoomID     FlexInt `json:"roomId"`
			GuestCount int   `json:"guestCount"`
		}
		if decode(w, r, &req) {
			reply(w)(g.Open(int64(req.RoomID), req.GuestCount))
		}
	})
	mux.HandleFunc("POST /pos/add-item", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			SessionRef string `json:"sessionRef"`
			ItemType   string `json:"itemType"`
			Name       string `json:"name"`
			Quantity   int    `json:"quantity"`
			UnitPrice  int64  `json:"unitPrice"`
		}
		if decode(w, r, &req) {
			reply(w)(g.AddItem(req.SessionRef, req.ItemType, req.Name, req.Quantity, req.UnitPrice))
		}
	})
	mux.HandleFunc("POST /pos/settle-cash", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			SessionRef string `json:"sessionRef"`
		}
		if decode(w, r, &req) {
			reply(w)(g.SettleCash(req.SessionRef))
		}
	})
	mux.HandleFunc("GET /pos/session", func(w http.ResponseWriter, r *http.Request) {
		reply(w)(g.SessionDetail(r.URL.Query().Get("ref")))
	})
	mux.HandleFunc("GET /pos/sessions", func(w http.ResponseWriter, r *http.Request) {
		reply(w)(g.Sessions())
	})
	mux.HandleFunc("GET /gw/status", func(w http.ResponseWriter, r *http.Request) {
		reply(w)(g.Status(), nil)
	})
	mux.HandleFunc("POST /gw/network", func(w http.ResponseWriter, r *http.Request) {
		var req struct {
			Up bool `json:"up"`
		}
		if decode(w, r, &req) {
			cloud.NetUp.Store(req.Up)
			g.mu.Lock()
			g.event("演练：网络 %s", map[bool]string{true: "恢复", false: "断开"}[req.Up])
			g.mu.Unlock()
			if req.Up {
				go g.Tick()
			}
			reply(w)(map[string]any{"netUp": req.Up}, nil)
		}
	})
	mux.HandleFunc("POST /gw/resync-all", func(w http.ResponseWriter, r *http.Request) {
		reply(w)(g.ResyncAll())
	})
	mux.HandleFunc("GET /gw/log", func(w http.ResponseWriter, r *http.Request) {
		reply(w)(g.CommandLog())
	})
	log.Printf("网关 %s 启动：收银台接口 %s，云端 %s，门店 %s", *gatewayID, *listen, *cloudURL, *store)
	log.Fatal(http.ListenAndServe(*listen, mux))
}

func decode(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(r.Body).Decode(v); err != nil {
		writeJSON(w, 400, map[string]any{"code": 400, "msg": err.Error()})
		return false
	}
	return true
}

func reply(w http.ResponseWriter) func(any, error) {
	return func(v any, err error) {
		if err == nil {
			writeJSON(w, 200, map[string]any{"code": 0, "data": v})
			return
		}
		var pe *posError
		var ce *CloudError
		switch {
		case errors.As(err, &pe):
			writeJSON(w, 200, map[string]any{"code": pe.Code, "msg": pe.Msg})
		case errors.As(err, &ce):
			writeJSON(w, 200, map[string]any{"code": ce.Code, "msg": ce.Msg})
		default:
			writeJSON(w, 200, map[string]any{"code": 500, "msg": err.Error()})
		}
	}
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(v)
}

// syncRooms 从云端拉包房（房型用于本地计价）
func (g *Gateway) syncRooms() error {
	data, _, err := g.cloud.Call("GET", "/store/room/list", false, "", nil)
	if err != nil {
		return err
	}
	var rooms []struct {
		ID       FlexInt `json:"id"`
		RoomType string `json:"roomType"`
	}
	if err := json.Unmarshal(data, &rooms); err != nil {
		return err
	}
	for _, r := range rooms {
		g.db.Exec(`INSERT INTO rooms(id, room_type) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET room_type=excluded.room_type`, int64(r.ID), r.RoomType)
	}
	log.Printf("同步包房 %d 间", len(rooms))
	return nil
}

func (g *Gateway) SessionDetail(ref string) (map[string]any, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	s, err := loadSession(g.db, ref)
	if err != nil {
		return nil, err
	}
	items, err := queryMaps(g.db, `SELECT key, item_type AS itemType, name, quantity, unit_price AS unitPrice, amount,
		at_ms AS atMs, offline FROM items WHERE session_ref=? ORDER BY at_ms, key`, ref)
	if err != nil {
		return nil, err
	}
	pays, err := queryMaps(g.db, `SELECT key, method, amount, at_ms AS atMs, offline FROM payments WHERE session_ref=? ORDER BY at_ms`, ref)
	if err != nil {
		return nil, err
	}
	return map[string]any{"session": s, "items": items, "payments": pays}, nil
}

func (g *Gateway) Sessions() ([]map[string]any, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	return queryMaps(g.db, `SELECT ref, room_id AS roomId, status, cloud_id AS cloudId, amount_due AS amountDue, paid, offline FROM sessions ORDER BY opened_at_ms`)
}

func (g *Gateway) CommandLog() ([]map[string]any, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	return queryMaps(g.db, `SELECT seq, type, idem_key AS idempotencyKey, session_ref AS sessionRef, offline,
		lease_token AS leaseToken, lease_valid AS leaseValid, state, payload, result FROM command_log ORDER BY seq`)
}

func queryMaps(db *sql.DB, q string, args ...any) ([]map[string]any, error) {
	rows, err := db.Query(q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	cols, _ := rows.Columns()
	out := []map[string]any{}
	for rows.Next() {
		vals := make([]any, len(cols))
		ptrs := make([]any, len(cols))
		for i := range vals {
			ptrs[i] = &vals[i]
		}
		if err := rows.Scan(ptrs...); err != nil {
			return nil, err
		}
		m := map[string]any{}
		for i, c := range cols {
			if b, ok := vals[i].([]byte); ok {
				m[c] = string(b)
			} else {
				m[c] = vals[i]
			}
		}
		out = append(out, m)
	}
	return out, nil
}

