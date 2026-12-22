package app

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"

	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/config"
	"moozu/gateway/internal/guestpass"
	"moozu/gateway/internal/staffpass"
)

const staffSecret = "dev-secret"

// staffEnv 按真实部署配置（监听 0.0.0.0 + localApiToken）建网关，请求都走完整处理链 LocalHandler
type staffEnv struct {
	t  *testing.T
	a  *App
	h  http.Handler
	n  int
	mu sync.Mutex
}

func newStaffEnv(t *testing.T) *staffEnv {
	t.Helper()
	cfg := &config.Config{
		Cloud: config.Cloud{BaseURL: "http://127.0.0.1:1", TenantID: "1", StoreID: "2", Token: "manager-token", DeviceCode: "gw",
			DeviceSecret: staffSecret, EdgeSharedSecret: "e"},
		Lease: config.Lease{Enabled: true}, Rooms: []config.Room{{ID: 100, RoomType: "KTV"}, {ID: 200, RoomType: "KTV"}},
		DataDir: filepath.Join(t.TempDir(), "d"), Listen: "0.0.0.0:8090", LocalAPIToken: "0123456789abcdef-local",
		Ops: config.Ops{GuestBaseURL: "http://192.168.1.2:8090"}, Pricing: config.Pricing{AllowPlaceholder: true},
	}
	cfg.ApplyDefaults()
	a, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { a.db.Close() })
	a.cloud.SetNetUp(false)
	a.pos.SeedCatalog("service.menu", `[{"name":"酒水","items":[{"skuId":"1900000000000000801","productName":"啤酒","specName":"瓶","station":"BAR","price":1500,"currency":"TWD","soldOut":false}]}]`)
	a.pos.SeedCatalog("clock.items", `[{"id":"1900000000000000501","name":"足疗","price":19800,"durationMinutes":60,"status":0}]`)
	a.pos.SeedCatalog("store.rooms", `[{"id":"100","roomNo":"A01","name":"A01","roomType":"KTV"},{"id":"200","roomNo":"A02","name":"A02","roomType":"KTV"}]`)
	for i, id := range []int64{11, 12} {
		if _, err := a.db.Exec(`INSERT INTO tech_rotation(technician_id, tech_no, name, work_status, queue_at_ms, skills) VALUES(?,?,?,'IDLE',?,'[1900000000000000501]')`,
			id, fmt.Sprintf("%03d", i+1), "技师", i); err != nil {
			t.Fatal(err)
		}
	}
	return &staffEnv{t: t, a: a, h: a.LocalHandler()}
}

func (e *staffEnv) pass(mod func(p *staffpass.Pass)) string {
	now := e.a.clock.NowMs()
	p := staffpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", UserID: 7, Name: "小王", IssuedAtMs: now, ExpiresAtMs: now + 3600_000,
		ReturnOrigin: "https://admin.example.com",
		Perms: []string{staffpass.PermOpen, staffpass.PermView, staffpass.PermSettle, staffpass.PermOrder, staffpass.PermCall,
			staffpass.PermCallQuery, staffpass.PermBoard, staffpass.PermClock, staffpass.PermExtend, staffpass.PermWork}}
	if mod != nil {
		mod(&p)
	}
	return staffpass.Sign(staffSecret, p)
}

func perms(list ...string) func(*staffpass.Pass) {
	return func(p *staffpass.Pass) { p.Perms = list }
}

type staffResp struct {
	status int
	code   int
	msg    string
	data   map[string]any
	raw    string
}

func (e *staffEnv) send(req *http.Request) staffResp {
	rec := httptest.NewRecorder()
	e.h.ServeHTTP(rec, req)
	var m struct {
		Code int             `json:"code"`
		Msg  string          `json:"msg"`
		Data json.RawMessage `json:"data"`
	}
	_ = json.Unmarshal(rec.Body.Bytes(), &m)
	r := staffResp{status: rec.Code, code: m.Code, msg: m.Msg, raw: rec.Body.String()}
	_ = json.Unmarshal(m.Data, &r.data)
	return r
}

func (e *staffEnv) nonce() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.n++
	return fmt.Sprintf("nonce-0123456789-%d", e.n)
}

// signed 构造正确签名的请求；mod 可在签名后篡改
func (e *staffEnv) signed(pass, method, uri, body string, mod func(r *http.Request)) *http.Request {
	r := httptest.NewRequest(method, uri, strings.NewReader(body))
	ts, n := strconv.FormatInt(e.a.clock.NowMs(), 10), e.nonce()
	r.Header.Set("X-Staff-Pass", pass)
	r.Header.Set("X-Staff-Ts", ts)
	r.Header.Set("X-Staff-Nonce", n)
	r.Header.Set("X-Staff-Sign", staffpass.SignRequest(staffpass.Key(staffSecret, pass), method, uri, ts, n, []byte(body)))
	if mod != nil {
		mod(r)
	}
	return r
}

func (e *staffEnv) call(pass, method, uri, body string) staffResp {
	return e.send(e.signed(pass, method, uri, body, nil))
}

// post 带新幂等键的写请求，要求成功
func (e *staffEnv) post(pass, path string, body map[string]any) staffResp {
	e.t.Helper()
	if body["idempotencyKey"] == nil {
		body["idempotencyKey"] = e.nonce()
	}
	b, _ := json.Marshal(body)
	r := e.call(pass, "POST", path, string(b))
	if r.code != 0 || r.status != 200 {
		e.t.Fatalf("%s 应成功：%d %s", path, r.status, r.raw)
	}
	return r
}

func TestStaffAuthRejects(t *testing.T) {
	e := newStaffEnv(t)
	good := e.pass(nil)
	if r := e.call(good, "GET", "/local/staff/state", ""); r.code != 0 {
		t.Fatalf("正确签名应通过：%s", r.raw)
	}
	now := e.a.clock.NowMs()
	reject := func(name string, want int, req *http.Request) {
		t.Helper()
		if r := e.send(req); r.status != 401 || r.code != want {
			t.Errorf("%s 应拒绝（401 / %d），得到 %d %s", name, want, r.status, r.raw)
		}
	}
	get := func(pass string, mod func(r *http.Request)) *http.Request {
		return e.signed(pass, "GET", "/local/staff/state", "", mod)
	}
	reject("没有凭证", 401, httptest.NewRequest("GET", "/local/staff/state", nil))
	reject("只有嗅探到的凭证、没有签名", 401, get(good, func(r *http.Request) { r.Header.Del("X-Staff-Sign") }))
	reject("拿凭证当 key 签名", 401, get(good, func(r *http.Request) {
		r.Header.Set("X-Staff-Sign", staffpass.SignRequest(good, "GET", "/local/staff/state", r.Header.Get("X-Staff-Ts"), r.Header.Get("X-Staff-Nonce"), nil))
	}))
	reject("别的设备密钥签的凭证", 401, get(staffpass.Sign("other", staffpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", UserID: 7, ExpiresAtMs: now + 1e6}), nil))
	reject("篡改权限的凭证", 401, get(good[:30]+"A"+good[31:], nil))
	reject("过期", 401, get(e.pass(func(p *staffpass.Pass) { p.ExpiresAtMs = now - 1 }), nil))
	reject("别的门店", 401, get(e.pass(func(p *staffpass.Pass) { p.StoreID = "3" }), nil))
	reject("别的品牌", 401, get(e.pass(func(p *staffpass.Pass) { p.TenantID = "9" }), nil))
	reject("别的网关", 401, get(e.pass(func(p *staffpass.Pass) { p.GatewayCode = "gw2" }), nil))
	reject("顾客凭证冒充", 401, get(guestpass.Sign(staffSecret, guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", SessionID: 1, RoomID: 100, ExpiresAtMs: now + 1e6}), nil))
	reject("随机数太短", 401, get(good, func(r *http.Request) {
		r.Header.Set("X-Staff-Nonce", "a")
		r.Header.Set("X-Staff-Sign", staffpass.SignRequest(staffpass.Key(staffSecret, good), "GET", "/local/staff/state", r.Header.Get("X-Staff-Ts"), "a", nil))
	}))
	for name, ts := range map[string]int64{"时间戳太旧": now - 200_000, "时间戳太新": now + 200_000, "网关启动前签的": now - e.a.clock.MonoMs() - 50} {
		s := strconv.FormatInt(ts, 10)
		reject(name, 4011, get(good, func(r *http.Request) {
			r.Header.Set("X-Staff-Ts", s)
			r.Header.Set("X-Staff-Sign", staffpass.SignRequest(staffpass.Key(staffSecret, good), "GET", "/local/staff/state", s, r.Header.Get("X-Staff-Nonce"), nil))
		}))
	}
	// 重放：原样重发
	one := get(good, nil)
	if r := e.send(one.Clone(one.Context())); r.code != 0 {
		t.Fatalf("第一次应通过：%s", r.raw)
	}
	reject("重放", 401, one.Clone(one.Context()))
	// 篡改请求体 / 路径 / 查询
	body := `{"roomId":"100","guestCount":2,"idempotencyKey":"abcdefgh1"}`
	reject("请求体被改", 401, func() *http.Request {
		r := e.signed(good, "POST", "/local/staff/open", body, nil)
		r2 := httptest.NewRequest("POST", "/local/staff/open", strings.NewReader(strings.Replace(body, "100", "200", 1)))
		r2.Header = r.Header
		return r2
	}())
	reject("签名挪到别的接口", 401, func() *http.Request {
		r := e.signed(good, "GET", "/local/staff/state", "", nil)
		r2 := httptest.NewRequest("GET", "/local/staff/catalog", nil)
		r2.Header = r.Header
		return r2
	}())
	reject("查询被改", 401, func() *http.Request {
		r := e.signed(good, "GET", "/local/staff/bill?ref=a", "", nil)
		r2 := httptest.NewRequest("GET", "/local/staff/bill?ref=b", nil)
		r2.Header = r.Header
		return r2
	}())
	if n := cmdlog.PendingCount(e.a.db); n != 0 {
		t.Fatalf("被拒的请求不能产生命令：%d", n)
	}
	// 员工凭证不能换来其他接口：本地口令、顾客接口照旧要各自的凭证；/local/staff/ 前缀下没登记的路径不放行
	for _, p := range []string{"/status", "/local/ops/printed-tickets", "/local/guest/stickers", "/local/staff/other", "/local/staff/../ops/sync", "/admin-api/clock/board"} {
		if r := e.call(good, "GET", p, ""); r.status != 401 {
			t.Errorf("%s 应 401，得到 %d", p, r.status)
		}
	}
	req := httptest.NewRequest("GET", "/local/guest/menu", nil)
	req.Header.Set(GuestPassHeader, good)
	if r := e.send(req); r.code != 401 {
		t.Errorf("员工凭证不能当顾客凭证：%s", r.raw)
	}
}

// 每个接口只认自己需要的权限
func TestStaffPermissionMatrix(t *testing.T) {
	e := newStaffEnv(t)
	all := []string{staffpass.PermOpen, staffpass.PermView, staffpass.PermSettle, staffpass.PermOrder, staffpass.PermCallQuery, staffpass.PermCall,
		staffpass.PermBoard, staffpass.PermClock, staffpass.PermExtend, staffpass.PermWork, staffpass.PermTech}
	want := map[string][]string{
		"/local/staff/catalog":         {staffpass.PermOrder, staffpass.PermClock},
		"/local/staff/bill":            {staffpass.PermView, staffpass.PermSettle},
		"/local/staff/open":            {staffpass.PermOpen},
		"/local/staff/order":           {staffpass.PermOrder},
		"/local/staff/settle":          {staffpass.PermSettle},
		"/local/staff/clock/dispatch":  {staffpass.PermClock},
		"/local/staff/clock/start":     {staffpass.PermClock, staffpass.PermTech},
		"/local/staff/clock/finish":    {staffpass.PermClock, staffpass.PermTech},
		"/local/staff/clock/extend":    {staffpass.PermExtend, staffpass.PermTech},
		"/local/staff/clock/extension": {staffpass.PermExtend, staffpass.PermTech},
		"/local/staff/clock/work":      {staffpass.PermWork, staffpass.PermTech},
		"/local/staff/call/done":       {staffpass.PermCall},
	}
	for _, rt := range staffRoutes {
		if rt.path == "/local/staff/state" {
			continue
		}
		allowed, ok := want[rt.path]
		if !ok {
			t.Errorf("新接口 %s 没有写进权限表", rt.path)
			continue
		}
		for _, p := range all {
			has := false
			for _, a := range allowed {
				has = has || a == p
			}
			// 空请求体：有权限时走到参数检查（非 403 状态），没权限时 403
			r := e.call(e.pass(func(ps *staffpass.Pass) { ps.Perms = []string{p}; ps.TechnicianID = 11 }), rt.method, rt.path, "{}")
			if (r.status == 403) == has {
				t.Errorf("%s 用权限 %s：允许=%v，得到 %d %s", rt.path, p, has, r.status, r.raw)
			}
		}
	}
	// 状态接口按权限裁剪
	r := e.call(e.pass(perms(staffpass.PermCallQuery)), "GET", "/local/staff/state", "")
	if r.data["rooms"] != nil || r.data["board"] != nil || r.data["my"] != nil || r.data["calls"] == nil {
		t.Errorf("只有呼叫权限的人只能看到呼叫：%s", r.raw)
	}
}

// 前台全流程：开台 → 点单 → 派钟 → 上钟 → 加钟出码 → 顾客确认 → 下钟 → 收现金；命令都带操作人
func TestStaffFullFlow(t *testing.T) {
	e := newStaffEnv(t)
	ps := e.pass(nil)
	key := map[string]any{"roomId": "100", "guestCount": 2, "idempotencyKey": "open-key-1"}
	open := e.post(ps, "/local/staff/open", key)
	ref := open.data["sessionRef"].(string)
	if again := e.post(ps, "/local/staff/open", key); again.data["sessionRef"] != ref {
		t.Fatal("同一幂等键重复开台应返回第一次的结果")
	}
	other := e.pass(func(p *staffpass.Pass) { p.UserID = 8 })
	if r := e.call(other, "POST", "/local/staff/open", `{"roomId":"100","guestCount":2,"idempotencyKey":"open-key-1"}`); r.code != 409 {
		t.Fatalf("别人用同一幂等键不能拿到结果：%s", r.raw)
	}
	e.post(ps, "/local/staff/order", map[string]any{"sessionRef": ref, "lines": []any{map[string]any{"skuId": "1900000000000000801", "quantity": 2}}})
	d := e.post(ps, "/local/staff/clock/dispatch", map[string]any{"sessionRef": ref, "seatId": "5", "itemId": "1900000000000000501"})
	id := d.data["id"].(string)
	if fmt.Sprint(d.data["technicianId"]) != "11" || d.data["itemId"] != "1900000000000000501" {
		t.Fatalf("轮钟派给排第一的技师，雪花编号以字符串返回：%s", d.raw)
	}
	if r := e.call(ps, "POST", "/local/staff/settle", fmt.Sprintf(`{"sessionRef":%q,"atMs":%d,"expectedDue":3000,"idempotencyKey":"settle-1x"}`, ref, e.a.clock.NowMs())); r.code != 409 || !strings.Contains(r.msg, "未下钟") {
		t.Fatalf("有未下钟的钟不能结账：%s", r.raw)
	}

	// 技师视角：别人的钟动不了，自己的可以
	tech := func(id int64) string {
		return e.pass(func(p *staffpass.Pass) {
			p.Perms = []string{staffpass.PermTech}
			p.TechnicianID = id
			p.UserID = 100 + id
			p.Name = "技师"
		})
	}
	for _, path := range []string{"start", "finish", "extend"} {
		if r := e.call(tech(12), "POST", "/local/staff/clock/"+path, fmt.Sprintf(`{"orderId":%q,"idempotencyKey":"other-%s"}`, id, path)); r.code != 403 {
			t.Errorf("技师动别人的钟 %s 应 403：%s", path, r.raw)
		}
	}
	if r := e.call(tech(12), "POST", "/local/staff/clock/work", `{"technicianId":"11","workStatus":"OFF","idempotencyKey":"work-other"}`); r.code != 403 {
		t.Errorf("技师不能改别人的上下班：%s", r.raw)
	}
	if r := e.call(tech(0), "POST", "/local/staff/clock/start", fmt.Sprintf(`{"orderId":%q,"idempotencyKey":"no-tech-1"}`, id)); r.code != 403 {
		t.Errorf("没有技师档案的人不能凭技师权限操作：%s", r.raw)
	}
	e.post(tech(12), "/local/staff/clock/work", map[string]any{"workStatus": "RESTING"})
	e.post(tech(11), "/local/staff/clock/start", map[string]any{"orderId": id})
	my := e.call(tech(11), "GET", "/local/staff/state", "")
	if my.data["rooms"] != nil || my.data["board"] != nil || my.data["my"].(map[string]any)["currentClock"].(map[string]any)["roomName"] != "A01" {
		t.Fatalf("技师只看到自己的钟：%s", my.raw)
	}
	ext := e.post(tech(11), "/local/staff/clock/extend", map[string]any{"orderId": id, "units": 1})
	if rows, _ := ext.data["qr"].([]any); len(rows) < 21 || !strings.HasPrefix(ext.data["confirmUrl"].(string), "http://192.168.1.2:8090/local/clock/confirm?token=") {
		t.Fatalf("加钟应返回店内可打开的确认地址与二维码点阵：%s", ext.raw)
	}
	extRef := ext.data["extension"].(map[string]any)["ref"].(string)
	if r := e.call(tech(12), "GET", "/local/staff/clock/extension?ref="+extRef, ""); r.code != 403 {
		t.Errorf("技师不能看别人的加钟：%s", r.raw)
	}
	if _, err := e.a.pos.ClockConfirm(ext.data["token"].(string)); err != nil {
		t.Fatal(err)
	}
	if r := e.call(tech(11), "GET", "/local/staff/clock/extension?ref="+extRef, ""); r.data["applied"] != true {
		t.Fatalf("顾客确认后二维码页能看到：%s", r.raw)
	}
	e.post(ps, "/local/staff/clock/finish", map[string]any{"orderId": id})

	bill := e.call(ps, "GET", "/local/staff/bill?ref="+ref, "")
	due := bill.data["due"].(map[string]any)
	if due["remaining"].(float64) != 3000+19800*2 || due["estimated"] != true || len(due["reasons"].([]any)) == 0 {
		t.Fatalf("应收 = 啤酒 2 + 足疗 2 钟，且标明是估算：%s", bill.raw)
	}
	settle := map[string]any{"sessionRef": ref, "atMs": bill.data["atMs"], "expectedDue": due["remaining"].(float64) - 1, "idempotencyKey": "settle-key-1"}
	b, _ := json.Marshal(settle)
	if r := e.call(ps, "POST", "/local/staff/settle", string(b)); r.code != 409 {
		t.Fatalf("金额与网关算的不一致要重新核对：%s", r.raw)
	}
	settle["expectedDue"] = due["remaining"]
	settle["atMs"] = bill.data["atMs"].(float64) - 200_000
	b, _ = json.Marshal(settle)
	if r := e.call(ps, "POST", "/local/staff/settle", string(b)); r.code != 409 {
		t.Fatalf("报价过期要重新核对：%s", r.raw)
	}
	settle["atMs"] = bill.data["atMs"]
	// 双击：并发提交同一幂等键，只收一次
	b, _ = json.Marshal(settle)
	var wg sync.WaitGroup
	res := make([]staffResp, 5)
	for i := range res {
		wg.Add(1)
		go func() { defer wg.Done(); res[i] = e.call(ps, "POST", "/local/staff/settle", string(b)) }()
	}
	wg.Wait()
	for _, r := range res {
		if r.code != 0 || r.data["status"] != "CLOSED" || r.data["paid"].(float64) != 42600 {
			t.Fatalf("并发收款都应返回同一结果：%s", r.raw)
		}
	}
	var pays int
	_ = e.a.db.QueryRow(`SELECT COUNT(*) FROM payments`).Scan(&pays)
	if pays != 1 {
		t.Fatalf("只能收一次款，实际 %d", pays)
	}

	cmds, err := cmdlog.Load(e.a.db, "1=1", 100)
	if err != nil {
		t.Fatal(err)
	}
	ops := map[string]int64{}
	for _, c := range cmds {
		if !c.Offline {
			t.Errorf("员工断网页的命令一律走重放：%s", c.Type)
		}
		ops[c.Type] = c.OperatorUserID
	}
	want := map[string]int64{"OPEN": 7, "SVC_ORDER": 7, "CLOCK_DISPATCH": 7, "CLOCK_START": 111, "CLOCK_EXTEND": 111, "CLOCK_CONFIRM": 0,
		"CLOCK_FINISH": 7, "SETTLE": 7, "PAY": 7, "CLOCK_WORK": 112}
	for k, v := range want {
		if got, ok := ops[k]; !ok || got != v {
			t.Errorf("%s 的操作人应为 %d，得到 %d（有=%v）", k, v, got, ok)
		}
	}
}

// 联网时员工页的操作也不借用网关的店长令牌转发，而是本地记账后重放（带操作人）
func TestStaffOnlineNeverForwardsAsManager(t *testing.T) {
	var forwarded []string
	var uploaded []cmdlog.Command
	cloudSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case strings.HasSuffix(r.URL.Path, "/edge/lease/acquire"):
			_, _ = w.Write([]byte(`{"code":0,"data":{"holder":"GATEWAY","token":3,"ttlMs":30000}}`))
		case strings.HasSuffix(r.URL.Path, "/edge/sync/upload"):
			var b struct{ Commands []cmdlog.Command }
			_ = json.NewDecoder(r.Body).Decode(&b)
			uploaded = b.Commands
			_, _ = fmt.Fprintf(w, `{"code":0,"data":{"results":[{"seq":1,"type":"OPEN","idempotencyKey":%q,"status":"OK","cloudId":"1900000000000000001"}]}}`, b.Commands[0].IdempotencyKey)
		case r.Method == "POST" && !strings.Contains(r.URL.Path, "/edge/"):
			forwarded = append(forwarded, r.URL.Path)
			_, _ = w.Write([]byte(`{"code":0,"data":"1"}`))
		default:
			_, _ = w.Write([]byte(`{"code":0,"data":{}}`))
		}
	}))
	defer cloudSrv.Close()
	e := newStaffEnv(t)
	e.a.cloud.Base = cloudSrv.URL
	e.a.cloud.SetNetUp(true)
	e.post(e.pass(nil), "/local/staff/open", map[string]any{"roomId": "100", "guestCount": 1})
	if len(forwarded) != 0 {
		t.Fatalf("不能用网关令牌转发：%v", forwarded)
	}
	select {
	case <-e.a.syncKick:
	default:
		t.Fatal("写操作后应立即触发重放")
	}
	if !e.a.pos.Sync() || len(uploaded) != 1 || uploaded[0].OperatorUserID != 7 || uploaded[0].OperatorName != "小王" {
		t.Fatalf("重放命令应带操作人：%+v", uploaded)
	}
	if r := e.call(e.pass(nil), "GET", "/local/staff/state", ""); r.data["online"] != true || r.data["pending"].(float64) != 0 {
		t.Fatalf("同步完：%s", r.raw)
	}
}

// 断网时发起的加钟，恢复联网、发起命令已重放后顾客才扫码：云端不认识网关生成的确认码，必须在本地确认再重放
func TestOfflineExtensionConfirmedAfterRecovery(t *testing.T) {
	var confirmForwarded bool
	cloudSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		confirmForwarded = confirmForwarded || strings.Contains(r.URL.Path, "extension/confirm")
		_, _ = w.Write([]byte(`{"code":1103003000,"msg":"确认码无效"}`))
	}))
	defer cloudSrv.Close()
	e := newStaffEnv(t)
	ps := e.pass(nil)
	ref := e.post(ps, "/local/staff/open", map[string]any{"roomId": "100", "guestCount": 1}).data["sessionRef"]
	id := e.post(ps, "/local/staff/clock/dispatch", map[string]any{"sessionRef": ref, "seatId": "5", "itemId": "1900000000000000501"}).data["id"]
	e.post(ps, "/local/staff/clock/start", map[string]any{"orderId": id})
	ext := e.post(ps, "/local/staff/clock/extend", map[string]any{"orderId": id, "units": 1})
	// 模拟重放完成：命令都已同步，加钟回填了云端编号
	if _, err := e.a.db.Exec(`UPDATE command_log SET state='SYNCED'`); err != nil {
		t.Fatal(err)
	}
	if _, err := e.a.db.Exec(`UPDATE clock_extensions SET cloud_id=99`); err != nil {
		t.Fatal(err)
	}
	e.a.cloud.Base = cloudSrv.URL
	e.a.cloud.SetNetUp(true)
	if _, err := e.a.pos.ClockConfirm(ext.data["token"].(string)); err != nil || confirmForwarded {
		t.Fatalf("应在本地确认：%v 转发=%v", err, confirmForwarded)
	}
	if cmdlog.PendingCount(e.a.db) != 1 {
		t.Fatal("确认命令应待重放")
	}
}

// 没同步到计价规则：包房列表与账单给出原因、不给金额，结账拒绝；并入的包房指向主会话
func TestStaffDueErrorAndMergedRoom(t *testing.T) {
	e := newStaffEnv(t)
	ps := e.pass(nil)
	ref := e.post(ps, "/local/staff/open", map[string]any{"roomId": "100", "guestCount": 1}).data["sessionRef"].(string)
	if _, err := e.a.db.Exec(`INSERT INTO session_segments(session_ref, room_id, room_type, start_us) VALUES(?,200,'KTV',1)`, ref); err != nil {
		t.Fatal(err)
	}
	e.a.pos.SeedCatalog("pricing", `{"mode":"RULE","ruleId":"r1","ruleSets":[]}`)
	st := e.call(ps, "GET", "/local/staff/state", "")
	rooms := st.data["rooms"].([]any)
	a, b := rooms[0].(map[string]any), rooms[1].(map[string]any)
	if a["due"] != nil || !strings.Contains(fmt.Sprint(a["dueError"]), "没有已发布版本") {
		t.Fatalf("算不了时要说明原因：%v", a)
	}
	if b["mergedInto"] != "A01" || b["sessionRef"] != ref || b["due"] != nil {
		t.Fatalf("并入的包房：%v", b)
	}
	bill := e.call(ps, "GET", "/local/staff/bill?ref="+ref, "")
	if bill.code != 0 || bill.data["due"] != nil || bill.data["dueError"] == nil {
		t.Fatalf("账单：%s", bill.raw)
	}
	if m, _ := bill.data["mergedRooms"].([]any); len(m) != 1 {
		t.Fatalf("账单要列出并入的包房：%s", bill.raw)
	}
	r := e.call(ps, "POST", "/local/staff/settle", fmt.Sprintf(`{"sessionRef":%q,"atMs":%d,"expectedDue":0,"idempotencyKey":"no-rule-settle"}`, ref, e.a.clock.NowMs()))
	if r.code == 0 || !strings.Contains(r.msg, "没有已发布版本") {
		t.Fatalf("结账应拒绝并说明原因：%s", r.raw)
	}
}

func TestStaffPageHeaders(t *testing.T) {
	e := newStaffEnv(t)
	for path, want := range map[string]string{"/staff/": "text/html", "/staff/app.js": "text/javascript", "/staff/crypto.js": "text/javascript", "/staff/style.css": "text/css"} {
		rec := httptest.NewRecorder()
		e.h.ServeHTTP(rec, httptest.NewRequest("GET", path, nil))
		csp := rec.Header().Get("Content-Security-Policy")
		if rec.Code != 200 || !strings.HasPrefix(rec.Header().Get("Content-Type"), want) || strings.Contains(csp, "unsafe") ||
			!strings.Contains(csp, "script-src 'self'") || rec.Header().Get("Cache-Control") != "no-store" {
			t.Errorf("%s：%d %v", path, rec.Code, rec.Header())
		}
	}
	page, _ := staffPage.ReadFile("staffpage/index.html")
	if s := string(page); strings.Contains(s, "<script>") || strings.Contains(s, " style=") || strings.Contains(s, " onclick=") {
		t.Error("页面不能有内联脚本 / 样式（严格 CSP）")
	}
	js, _ := staffPage.ReadFile("staffpage/app.js")
	if strings.Contains(string(js), "innerHTML") {
		t.Error("页面内容一律用 textContent，不用 innerHTML")
	}
}

// 页面自带的 SHA-256 / HMAC 用标准向量测（本机有 node 时跑）
func TestStaffPageCrypto(t *testing.T) {
	node, err := exec.LookPath("node")
	if err != nil {
		t.Skip("没有 node")
	}
	if out, err := exec.Command(node, "--test", "staffpage/crypto.test.cjs").CombinedOutput(); err != nil {
		t.Fatalf("%v\n%s", err, out)
	}
}
