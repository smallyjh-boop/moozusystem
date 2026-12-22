package app

// 员工断网页（H2）：GET /staff/ 静态页 + /local/staff/* 接口。
//
// 鉴权（安全审查 S17）：店内 http 上的内容可能被同一 Wi-Fi 的人看到，所以凭证不是 bearer。每个请求带
//
//	X-Staff-Pass 凭证（云端用本网关设备密钥派生的子密钥签发）、X-Staff-Ts 时间戳、X-Staff-Nonce 随机数、X-Staff-Sign 签名
//
// 签名用只有员工本人拿到的 key；网关由凭证现算 key 验签，再查时间窗、随机数是否用过、门店 / 过期、该接口需要的权限。

import (
	"bytes"
	"embed"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"rsc.io/qr"

	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/pos"
	"moozu/gateway/internal/staffpass"
)

//go:embed staffpage/index.html staffpage/app.js staffpage/crypto.js staffpage/style.css
var staffPage embed.FS

const (
	staffTsWindowMs = 120_000         // 时间戳允许误差（页面先向网关对时）
	staffNonceKeep  = 5 * time.Minute // 随机数保留时间，须长于时间窗的两倍
	staffNonceMax   = 200_000
	staffBodyMax    = 64 << 10

	codeStaffAuth = 401  // 凭证无效 / 过期：回在线页面重新登录
	codeStaffSkew = 4011 // 时间不对：页面重新对时后重试
)

// staffGuard 验签状态：用过的随机数、写操作串行锁
type staffGuard struct {
	mu     sync.Mutex
	nonces map[string]time.Time
	pruned time.Time
	// opMu 写操作逐个执行：同一幂等键并发提交时，后到的一定能看到先到的结果
	opMu sync.Mutex
}

// useNonce 随机数第一次用返回 true
func (g *staffGuard) useNonce(k string) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	now := time.Now()
	if g.nonces == nil {
		g.nonces = map[string]time.Time{}
	}
	if now.Sub(g.pruned) > 30*time.Second || len(g.nonces) >= staffNonceMax {
		for n, t := range g.nonces {
			if now.Sub(t) > staffNonceKeep {
				delete(g.nonces, n)
			}
		}
		g.pruned = now
	}
	if _, used := g.nonces[k]; used || len(g.nonces) >= staffNonceMax {
		return false
	}
	g.nonces[k] = now
	return true
}

// staffCall 一次已验证的调用
type staffCall struct {
	pass  *staffpass.Pass
	body  []byte
	query url.Values
	p     *pos.POS // 带操作人的视图
}

func (c *staffCall) decode(v any) error {
	if err := json.Unmarshal(c.body, v); err != nil {
		return &pos.Error{Code: 400, Msg: "请求格式不正确"}
	}
	return nil
}

func forbidden(msg string) error { return &pos.Error{Code: 403, Msg: msg} }

type staffRoute struct {
	method, path string
	// perms 有其中任意一个即可；技师只能动自己的钟，在处理函数里再查
	perms []string
	// write 写操作：带幂等键 idempotencyKey、串行执行、完成后立即尝试重放
	write bool
	fn    func(a *App, c *staffCall) (any, error)
}

var staffRoutes = []staffRoute{
	{"GET", "/local/staff/state", nil, false, (*App).staffState},
	{"GET", "/local/staff/catalog", []string{staffpass.PermOrder, staffpass.PermClock}, false, func(a *App, c *staffCall) (any, error) {
		return a.pos.StaffCatalog(c.pass.Can(staffpass.PermOrder), c.pass.Can(staffpass.PermClock)), nil
	}},
	{"GET", "/local/staff/bill", []string{staffpass.PermView, staffpass.PermSettle}, false, func(a *App, c *staffCall) (any, error) {
		return a.pos.StaffBill(c.query.Get("ref"))
	}},
	{"POST", "/local/staff/open", []string{staffpass.PermOpen}, true, func(a *App, c *staffCall) (any, error) {
		var r struct {
			RoomID     cmdlog.ID `json:"roomId"`
			GuestCount int       `json:"guestCount"`
		}
		if err := c.decode(&r); err != nil {
			return nil, err
		}
		if r.GuestCount < 1 || r.GuestCount > 200 {
			return nil, &pos.Error{Code: 400, Msg: "人数不正确"}
		}
		return c.p.Open(int64(r.RoomID), r.GuestCount)
	}},
	{"POST", "/local/staff/order", []string{staffpass.PermOrder}, true, func(a *App, c *staffCall) (any, error) {
		var r pos.PlaceReq
		if err := c.decode(&r); err != nil {
			return nil, err
		}
		if strings.HasPrefix(r.IdempotencyKey, "g:") {
			return nil, &pos.Error{Code: 400, Msg: "幂等键不正确"} // g: 只用于顾客点单
		}
		return c.p.SvcPlace("", r)
	}},
	{"POST", "/local/staff/settle", []string{staffpass.PermSettle}, true, func(a *App, c *staffCall) (any, error) {
		var r struct {
			SessionRef  string `json:"sessionRef"`
			AtMs        int64  `json:"atMs"`
			ExpectedDue *int64 `json:"expectedDue"`
		}
		if err := c.decode(&r); err != nil {
			return nil, err
		}
		if r.ExpectedDue == nil {
			return nil, &pos.Error{Code: 400, Msg: "缺少核对金额"}
		}
		return c.p.StaffSettle(r.SessionRef, r.AtMs, *r.ExpectedDue)
	}},
	{"POST", "/local/staff/clock/dispatch", []string{staffpass.PermClock}, true, func(a *App, c *staffCall) (any, error) {
		var r pos.DispatchReq
		if err := c.decode(&r); err != nil {
			return nil, err
		}
		return c.p.ClockDispatch("", r)
	}},
	{"POST", "/local/staff/clock/start", []string{staffpass.PermClock, staffpass.PermTech}, true, func(a *App, c *staffCall) (any, error) {
		id, err := a.staffOrder(c, staffpass.PermClock)
		if err != nil {
			return nil, err
		}
		return c.p.ClockStart("", id, false)
	}},
	{"POST", "/local/staff/clock/finish", []string{staffpass.PermClock, staffpass.PermTech}, true, func(a *App, c *staffCall) (any, error) {
		id, err := a.staffOrder(c, staffpass.PermClock)
		if err != nil {
			return nil, err
		}
		return c.p.ClockFinish("", id, false)
	}},
	{"POST", "/local/staff/clock/extend", []string{staffpass.PermExtend, staffpass.PermTech}, true, func(a *App, c *staffCall) (any, error) {
		if _, err := a.staffOrder(c, staffpass.PermExtend); err != nil {
			return nil, err
		}
		var r pos.ExtensionReq
		if err := c.decode(&r); err != nil {
			return nil, err
		}
		out, err := c.p.ClockExtend("", r, false)
		if m, ok := out.(map[string]any); ok && err == nil {
			if u, _ := m["confirmUrl"].(string); u != "" {
				m["qr"] = qrRows(u)
			}
		}
		return out, err
	}},
	{"GET", "/local/staff/clock/extension", []string{staffpass.PermExtend, staffpass.PermTech}, false, func(a *App, c *staffCall) (any, error) {
		v, tech, err := a.pos.ExtensionStatus(c.query.Get("ref"))
		if err != nil {
			return nil, err
		}
		if !c.pass.Can(staffpass.PermExtend) && tech != c.pass.TechnicianID {
			return nil, forbidden("不是你的钟")
		}
		return v, nil
	}},
	{"POST", "/local/staff/clock/work", []string{staffpass.PermWork, staffpass.PermTech}, true, func(a *App, c *staffCall) (any, error) {
		var r struct {
			TechnicianID cmdlog.ID `json:"technicianId"`
			WorkStatus   string    `json:"workStatus"`
		}
		if err := c.decode(&r); err != nil {
			return nil, err
		}
		id := int64(r.TechnicianID)
		if id == 0 {
			id = c.pass.TechnicianID
		}
		if !c.pass.Can(staffpass.PermWork) && id != c.pass.TechnicianID {
			return nil, forbidden("只能改自己的上下班状态")
		}
		if id == 0 {
			return nil, &pos.Error{Code: 400, Msg: "缺少技师"}
		}
		return c.p.ClockWork("", id, r.WorkStatus, false)
	}},
	{"POST", "/local/staff/call/done", []string{staffpass.PermCall}, true, func(a *App, c *staffCall) (any, error) {
		var r struct {
			ID string `json:"id"`
		}
		if err := c.decode(&r); err != nil {
			return nil, err
		}
		return c.p.SvcCallDone("", r.ID)
	}},
}

// staffPublicPath 自带鉴权、不要求本地口令的员工断网页路径（逐条，不按前缀）
func staffPublicPath(path string) bool {
	switch path {
	case "/staff", "/staff/", "/staff/app.js", "/staff/crypto.js", "/staff/style.css", "/local/staff/time":
		return true
	}
	for _, r := range staffRoutes {
		if r.path == path {
			return true
		}
	}
	return false
}

// staffOrder 取请求里的钟单；没有 mgr 权限的技师只能动自己的钟
func (a *App) staffOrder(c *staffCall, mgr string) (string, error) {
	var r struct {
		OrderID string `json:"orderId"`
	}
	if err := c.decode(&r); err != nil {
		return "", err
	}
	if c.pass.Can(mgr) {
		return r.OrderID, nil
	}
	tech := a.pos.TechOfOrder(r.OrderID)
	if tech == 0 {
		return "", &pos.Error{Code: 404, Msg: "钟单不在网关本地"}
	}
	if !c.pass.Can(staffpass.PermTech) || c.pass.TechnicianID == 0 || tech != c.pass.TechnicianID {
		return "", forbidden("不是你的钟")
	}
	return r.OrderID, nil
}

// staffState 员工页主轮询：网络 / 待同步状态 + 按权限给包房、看板、呼叫、我的钟
func (a *App) staffState(c *staffCall) (any, error) {
	ps := c.pass
	pending, rejected := a.pos.SyncCounts()
	out := map[string]any{
		"me":     map[string]any{"userId": ps.UserID, "name": ps.Name, "perms": ps.Perms, "technicianId": ps.TechnicianID, "expiresAtMs": ps.ExpiresAtMs},
		"store":  a.pos.StoreInfo(),
		"online": a.cloud.Reachable(), "pending": pending, "rejected": rejected, "leaseEnabled": a.pos.LeaseEnabled(),
		"nowMs": a.clock.NowMs(), "returnOrigin": ps.ReturnOrigin,
	}
	money := ps.Can(staffpass.PermView) || ps.Can(staffpass.PermSettle)
	if money || ps.Can(staffpass.PermOpen) || ps.Can(staffpass.PermOrder) || ps.Can(staffpass.PermClock) {
		out["rooms"] = a.pos.StaffRooms(money)
	}
	if ps.Can(staffpass.PermBoard) || ps.Can(staffpass.PermClock) {
		out["board"] = a.pos.StaffBoard()
	}
	if ps.Can(staffpass.PermCallQuery) || ps.Can(staffpass.PermCall) {
		out["calls"] = a.pos.StaffCalls()
	}
	if ps.Can(staffpass.PermTech) && ps.TechnicianID != 0 {
		out["my"] = a.pos.StaffMy(ps.TechnicianID)
	}
	return out, nil
}

var staffKeyRe = regexp.MustCompile(`^[A-Za-z0-9_-]{8,60}$`)

func (a *App) registerStaff(mux *http.ServeMux) {
	for name, ctype := range map[string]string{"": "text/html", "app.js": "text/javascript", "crypto.js": "text/javascript", "style.css": "text/css"} {
		file := "staffpage/" + name
		pattern := "GET /staff/" + name
		if name == "" {
			file, pattern = "staffpage/index.html", "GET /staff/{$}"
		}
		data, err := staffPage.ReadFile(file)
		if err != nil {
			panic(err)
		}
		mux.HandleFunc(pattern, func(w http.ResponseWriter, r *http.Request) {
			h := w.Header()
			h.Set("Content-Type", ctype+"; charset=utf-8")
			h.Set("Cache-Control", "no-store")
			h.Set("Referrer-Policy", "no-referrer")
			h.Set("X-Content-Type-Options", "nosniff")
			// 只允许自带脚本（没有内联脚本、页面不用 innerHTML）；connect-src 放开是为了返回前探测原页面能否打开
			// （原页面可能是 https 后台，也可能是店内 http 部署的技师端）
			h.Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; "+
				"connect-src 'self' https: http:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
			_, _ = w.Write(data)
		})
	}
	mux.HandleFunc("GET /staff", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/staff/", http.StatusFound)
	})
	// 对时：手机时钟可能不准，页面先取网关时间算偏移再签名
	mux.HandleFunc("GET /local/staff/time", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, map[string]any{"code": 0, "data": map[string]any{"nowMs": a.clock.NowMs()}, "msg": ""})
	})
	for _, rt := range staffRoutes {
		mux.HandleFunc(rt.method+" "+rt.path, func(w http.ResponseWriter, r *http.Request) {
			c, code, msg := a.staffAuth(w, r)
			if c == nil {
				writeJSON(w, http.StatusUnauthorized, map[string]any{"code": code, "msg": msg, "nowMs": a.clock.NowMs()})
				return
			}
			if !anyPerm(c.pass, rt.perms) {
				writeJSON(w, http.StatusForbidden, map[string]any{"code": 403, "msg": "没有这个操作的权限"})
				return
			}
			data, err := a.staffRun(rt, c)
			writeResult(w, jsSafe(data), err)
		})
	}
}

func anyPerm(p *staffpass.Pass, perms []string) bool {
	if len(perms) == 0 {
		return true
	}
	for _, x := range perms {
		if p.Can(x) {
			return true
		}
	}
	return false
}

// staffAuth 验凭证与请求签名；失败返回 nil 与提示
func (a *App) staffAuth(w http.ResponseWriter, r *http.Request) (*staffCall, int, string) {
	secret := a.cfg.Cloud.DeviceSecret
	raw := r.Header.Get("X-Staff-Pass")
	ps, err := staffpass.Verify(secret, raw)
	if err != nil {
		return nil, codeStaffAuth, "断网凭证无效，请在网络恢复后重新登录后台"
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, staffBodyMax))
	if err != nil {
		return nil, codeStaffAuth, "请求内容过大"
	}
	ts, nonce := r.Header.Get("X-Staff-Ts"), r.Header.Get("X-Staff-Nonce")
	if len(nonce) < 16 || len(nonce) > 64 ||
		!staffpass.CheckRequest(staffpass.Key(secret, raw), r.Method, r.URL.RequestURI(), ts, nonce, body, r.Header.Get("X-Staff-Sign")) {
		return nil, codeStaffAuth, "请求签名不正确"
	}
	cc := a.cfg.Cloud
	if ps.TenantID != cc.TenantID || ps.StoreID != cc.StoreID || ps.GatewayCode != cc.DeviceCode {
		return nil, codeStaffAuth, "断网凭证不属于本门店"
	}
	now := a.clock.NowMs()
	if ps.ExpiresAtMs <= now {
		return nil, codeStaffAuth, "断网凭证已过期，请在网络恢复后重新登录后台"
	}
	// 时间窗；网关重启后内存里的随机数没了，所以重启前签的请求一律不认
	t, err := strconv.ParseInt(ts, 10, 64)
	if err != nil || t < now-staffTsWindowMs || t > now+staffTsWindowMs || t < now-a.clock.MonoMs() {
		return nil, codeStaffSkew, "本机时间与网关不一致"
	}
	if !a.staff.useNonce(raw[len(raw)-16:] + ":" + nonce) {
		return nil, codeStaffAuth, "重复的请求"
	}
	return &staffCall{pass: ps, body: body, query: r.URL.Query(), p: a.pos.As(pos.Operator{UserID: ps.UserID, Name: ps.Name})}, 0, ""
}

// staffRun 执行；写操作按幂等键只做一次，完成后立即尝试重放
func (a *App) staffRun(rt staffRoute, c *staffCall) (any, error) {
	if !rt.write {
		return rt.fn(a, c)
	}
	var k struct {
		IdempotencyKey string `json:"idempotencyKey"`
	}
	if err := c.decode(&k); err != nil {
		return nil, err
	}
	if !staffKeyRe.MatchString(k.IdempotencyKey) {
		return nil, &pos.Error{Code: 400, Msg: "缺少幂等键"}
	}
	a.staff.opMu.Lock()
	defer a.staff.opMu.Unlock()
	if prev, ok, err := a.pos.StaffReplay(k.IdempotencyKey, c.pass.UserID, rt.path); ok || err != nil {
		return prev, err
	}
	out, err := rt.fn(a, c)
	if err != nil {
		return nil, err
	}
	a.pos.StaffRemember(k.IdempotencyKey, c.pass.UserID, rt.path, out)
	a.event("员工断网页：%s（%d）%s", c.pass.Name, c.pass.UserID, strings.TrimPrefix(rt.path, "/local/staff/"))
	a.kickSync()
	return out, nil
}

func (a *App) kickSync() {
	select {
	case a.syncKick <- struct{}{}:
	default:
	}
}

// jsSafe 把超过 JS 安全整数的数字（雪花编号）转成字符串
func jsSafe(v any) any {
	b, err := json.Marshal(v)
	if err != nil {
		return v
	}
	d := json.NewDecoder(bytes.NewReader(b))
	d.UseNumber()
	var x any
	if d.Decode(&x) != nil {
		return v
	}
	var walk func(any) any
	walk = func(x any) any {
		switch t := x.(type) {
		case map[string]any:
			for k, e := range t {
				t[k] = walk(e)
			}
		case []any:
			for i, e := range t {
				t[i] = walk(e)
			}
		case json.Number:
			if len(strings.TrimPrefix(t.String(), "-")) > 15 {
				return t.String()
			}
		}
		return x
	}
	return walk(x)
}

// qrRows 二维码点阵：每行一个 0/1 字符串（页面画出来，离线可用）
func qrRows(text string) []string {
	c, err := qr.Encode(text, qr.M)
	if err != nil {
		return nil
	}
	rows := make([]string, c.Size)
	for y := range rows {
		b := make([]byte, c.Size)
		for x := range b {
			b[x] = '0'
			if c.Black(x, y) {
				b[x] = '1'
			}
		}
		rows[y] = string(b)
	}
	return rows
}

// confirmURL 加钟确认页前缀：没配置时默认值是 http://<listen>/…，监听 0.0.0.0 时顾客手机打不开，换成店内访问地址
func confirmURL(configured, guestBase string) string {
	const path = "/local/clock/confirm?token="
	if guestBase != "" && (strings.HasPrefix(configured, "http://0.0.0.0:") || strings.HasPrefix(configured, "http://:")) {
		return guestBase + path
	}
	return configured
}
