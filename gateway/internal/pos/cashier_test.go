package pos

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/lease"
	"moozu/gateway/internal/relay"
	"moozu/gateway/internal/rules"
	"moozu/gateway/internal/store"
)

// fakeCloud 在 fakeEdge（租约、上传）之上加会话快照与在线交易；drop 里的路径"处理完再断线"（在线其实已成功、回应丢了）
type fakeCloud struct {
	fakeEdge
	snapMu sync.Mutex
	snap   map[string]any
	calls  []string
	drop   map[string]bool
	reply  map[string]func(body map[string]any) (int, any)
	slow   time.Duration
}

func (f *fakeCloud) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := strings.TrimPrefix(r.URL.Path, "/admin-api")
	f.snapMu.Lock()
	slow := f.slow
	f.snapMu.Unlock()
	if slow > 0 {
		select {
		case <-time.After(slow):
		case <-r.Context().Done():
		}
		return
	}
	switch {
	case path == "/edge/lease/renew":
		_ = json.NewEncoder(w).Encode(map[string]any{"code": 0, "data": map[string]any{"token": f.epoch, "ttlMs": 30000,
			"serverTimeMs": time.Now().UnixMilli()}})
		return
	case strings.HasPrefix(path, "/edge/lease/"), path == "/edge/sync/upload":
		f.handler(w, r)
		return
	}
	var body map[string]any
	_ = json.NewDecoder(r.Body).Decode(&body)
	f.snapMu.Lock()
	f.calls = append(f.calls, path)
	code, data := 0, any(nil)
	if path == "/edge/sync/snapshot" {
		data = f.snap
	} else if fn := f.reply[path]; fn != nil {
		code, data = fn(body)
	} else {
		code = 404
	}
	drop := f.drop[path]
	f.snapMu.Unlock()
	if drop {
		c, _, _ := w.(http.Hijacker).Hijack()
		_ = c.Close()
		return
	}
	_ = json.NewEncoder(w).Encode(map[string]any{"code": code, "data": data, "msg": "m"})
}

func (f *fakeCloud) count(path string) int {
	f.snapMu.Lock()
	defer f.snapMu.Unlock()
	n := 0
	for _, c := range f.calls {
		if c == path {
			n++
		}
	}
	return n
}

func (f *fakeCloud) set(fn func()) { f.snapMu.Lock(); defer f.snapMu.Unlock(); fn() }

const testRule = `{"ruleId":"r1","version":1,"effectiveFrom":"2026-01-01T00:00+08:00","kind":"ROOM_PRICING","currency":"CNY",
 "businessDayCutover":"06:00","timeBands":[{"code":"DAY","start":"06:00:00"},{"code":"NIGHT","start":"18:00"}],
 "calendar":{"weekendDays":["SAT","SUN"],"holidays":[],"makeupWorkdays":[]},
 "priceTable":[{"roomType":"*","dayType":"*","band":"DAY","pricePerHour":6000,"minCharge":0},
               {"roomType":"BIG","dayType":"*","band":"NIGHT","pricePerHour":20000,"minCharge":50000},
               {"roomType":"*","dayType":"*","band":"NIGHT","pricePerHour":12000,"minCharge":30000}],
 "expressions":{"discountBps":"isMember && memberLevel == 'GOLD' ? 9000 : 10000"}}`

func rulePricing(id, tz, cur string, sets ...string) map[string]any {
	return map[string]any{"mode": "RULE", "ruleId": id, "timezone": tz, "currency": cur, "ruleSets": sets}
}

func snapOf(pricing map[string]any, sessions ...map[string]any) map[string]any {
	return map[string]any{"pricing": pricing, "clockPolicy": map[string]any{"earlyChargeMode": "HALF_CLOCK",
		"earlyToleranceMinutes": 5, "requireCustomerConfirm": true, "confirmTtlMinutes": 10},
		"rooms":    []any{map[string]any{"id": "100", "roomType": "KTV", "status": 0}, map[string]any{"id": "101", "roomType": "BIG", "status": 0}},
		"sessions": sessions, "calls": []any{}}
}

func seg(room int, typ string, start, end time.Time) map[string]any {
	m := map[string]any{"roomId": room, "roomType": typ, "startUs": start.UnixMicro()}
	if !end.IsZero() {
		m["endUs"] = end.UnixMicro()
	}
	return m
}

type rig struct {
	p   *POS
	f   *fakeCloud
	c   *cloud.Client
	l   *lease.Manager
	sim map[int64]*relay.Sim
}

func newRig(t *testing.T, opts Options) *rig {
	t.Helper()
	f := &fakeCloud{drop: map[string]bool{}, reply: map[string]func(map[string]any) (int, any){}}
	srv := httptest.NewServer(f)
	t.Cleanup(srv.Close)
	db, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	clk := clock.New()
	c := cloud.New(srv.URL, "1", "2", clk, 400*time.Millisecond)
	c.DeviceCode, c.EdgeSecret, c.Token = "gw", "e", "t"
	l := lease.New(c, 0, t.Logf)
	rm := relay.NewManager(db, nil)
	r := &rig{f: f, c: c, l: l, sim: map[int64]*relay.Sim{100: relay.NewSim(0), 101: relay.NewSim(0)}}
	rm.Add("r100", 100, r.sim[100])
	rm.Add("r101", 101, r.sim[101])
	r.p = New(db, c, clk, l, rm, opts, t.Logf)
	return r
}

func (r *rig) refresh(t *testing.T) {
	t.Helper()
	if err := r.l.Acquire(); err != nil {
		t.Fatal(err)
	}
	r.p.RefreshFromCloud()
	if r.p.mirrorErr != "" {
		t.Fatalf("镜像失败：%s", r.p.mirrorErr)
	}
}

func item(id int, key, typ string, amount int, reverses int) map[string]any {
	return map[string]any{"id": id, "idempotencyKey": key, "itemType": typ, "name": key, "quantity": 1, "unitPrice": amount,
		"amount": amount, "reversesItemId": reverses, "createdAtMs": 1}
}

// 共享用例（Java / Go 规则引擎的唯一权威）经"云端快照 → 本地镜像 → EstimateDue 同一算法"再算一遍，结果必须与期望一致
func TestEstimateMatchesSharedRuleCases(t *testing.T) {
	root := filepath.Join("..", "..", "..", "backend", "moozu-framework-rules", "src", "test", "resources", "rules-poc")
	raw, err := os.ReadFile(filepath.Join(root, "cases", "cases.json"))
	if err != nil {
		t.Fatal(err)
	}
	var doc struct {
		Cases []struct {
			ID, Kind, RulesFile string
			Input               rules.RoomInput
			Expected            struct {
				Error                                          string
				RoomFee, DiscountAmount, MinChargeTopUp, Total int64
			}
		}
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatal(err)
	}
	r := newRig(t, Options{})
	n := 0
	for i, c := range doc.Cases {
		if c.Kind != "ROOM" || c.Input.RuleVersion != nil || c.Input.GoodsAmount < 0 || len(c.Input.Segments) == 0 {
			continue // 指定版本复算、非法输入不会从会话产生
		}
		file := c.RulesFile
		if file == "" {
			file = "rules.json"
		}
		rr, _ := os.ReadFile(filepath.Join(root, "rules", file))
		var book struct{ RuleSets []json.RawMessage }
		_ = json.Unmarshal(rr, &book)
		var sets []string
		for _, s := range book.RuleSets {
			var h struct{ RuleID string }
			_ = json.Unmarshal(s, &h)
			if h.RuleID == c.Input.RuleID { // 云端只下发门店绑定的那个规则的全部版本
				sets = append(sets, string(s))
			}
		}
		if len(sets) == 0 {
			continue
		}
		s := map[string]any{"id": 1000 + i, "idempotencyKey": c.ID, "status": "OPEN", "roomId": 100, "roomType": "KTV", "billId": 1}
		var segs []any
		bad := false
		var at int64
		for j, g := range c.Input.Segments {
			st, e1 := time.Parse(time.RFC3339, g.Start)
			en, e2 := time.Parse(time.RFC3339, g.End)
			if e1 != nil || e2 != nil || g.RoomType == "" {
				bad = true
				break
			}
			at = en.UnixMilli()
			if j == len(c.Input.Segments)-1 {
				en = time.Time{} // 还在用的包房：没有结束时间，按计价时刻
			}
			sg := seg(100, g.RoomType, st, en)
			if g.Group == c.Input.Segments[0].Group {
				sg["sessionId"] = 1000 + i // 主会话
			} else {
				sg["sessionId"] = 900000 + int(g.Group[0]) // 并入的会话
			}
			segs = append(segs, sg)
		}
		if bad {
			continue
		}
		s["segments"] = segs
		if c.Input.GoodsAmount > 0 {
			// 商品 + 已冲销的一行：冲销后净额 = 用例的商品金额
			s["items"] = []any{item(1, "a", "PRODUCT", int(c.Input.GoodsAmount), 0), item(2, "b", "SERVICE", 777, 0), item(3, "c", "VOID", -777, 2)}
		}
		if m := c.Input.Member; m != nil {
			s["member"] = map[string]any{"id": 9, "member": m.IsMember, "level": m.Level}
		}
		r.f.set(func() { r.f.snap = snapOf(rulePricing(c.Input.RuleID, c.Input.Timezone, c.Input.Currency, sets...), s) })
		r.refresh(t)
		got, err := r.p.priceSession(r.p.db, fmt.Sprintf("c%d", 1000+i), at)
		n++
		if c.Expected.Error != "" {
			if err == nil {
				t.Errorf("%s 应报错 %s，得到 %+v", c.ID, c.Expected.Error, got)
			}
			continue
		}
		if err != nil {
			t.Errorf("%s：%v", c.ID, err)
			continue
		}
		if got.RoomFee != c.Expected.RoomFee || got.Discount != c.Expected.DiscountAmount || got.TopUp != c.Expected.MinChargeTopUp ||
			got.due() != c.Expected.Total {
			t.Errorf("%s 期望 %+v，得到 %+v", c.ID, c.Expected, got)
		}
	}
	if n < 25 {
		t.Fatalf("只覆盖到 %d 条共享用例", n)
	}
	t.Logf("经会话镜像核对共享用例 %d 条", n)
}

func TestNoRulesRefusesUnlessPlaceholderAllowed(t *testing.T) {
	r := newRig(t, Options{Rooms: []Room{{ID: 100, RoomType: "KTV"}}, DefaultPerHour: 6000})
	r.c.SetNetUp(false)
	o, err := r.p.Open(100, 1)
	if err != nil {
		t.Fatal(err)
	}
	ref := o["sessionRef"].(string)
	if _, err := r.p.EstimateDue(ref); err == nil || !strings.Contains(err.Error(), "计价规则") {
		t.Fatalf("没同步到规则必须报错：%v", err)
	}
	if _, err := r.p.SettleCash(ref); err == nil || !strings.Contains(err.Error(), "计价规则") {
		t.Fatalf("没同步到规则不能收钱：%v", err)
	}
	if s, _ := loadSession(r.p.db, ref); s.Status != "OPEN" || r.p.PendingCount() != 1 {
		t.Fatalf("拒绝后账单不变：%+v", s)
	}
	r.p.opts.AllowPlaceholder = true
	v, err := r.p.EstimateDue(ref)
	if all := strings.Join(v.Reasons, ";"); err != nil || !v.Estimated || !strings.Contains(all, "单价估算") || !strings.Contains(all, "系统时间") {
		t.Fatalf("显式允许占位价、没校过时：标记估算并说明原因 %+v %v", v, err)
	}
}

// 云端开台的会话（转过房、已并入一间、绑会员、有定金、有冲销）断网后与本地会话一样操作：点单、派钟下钟、结账收现金、重放
func TestMirroredSessionOfflineCheckout(t *testing.T) {
	r := newRig(t, Options{})
	now := time.Now()
	open := map[string]any{"id": 5001, "idempotencyKey": "web-abc", "status": "OPEN", "guestCount": 3, "openedAtMs": now.Add(-3 * time.Hour).UnixMilli(),
		"roomId": 101, "roomType": "BIG", "billId": 6001, "mergedSessionIds": []int{5002},
		"segments": []any{seg(100, "KTV", now.Add(-3*time.Hour), now.Add(-1*time.Hour)), seg(101, "BIG", now.Add(-1*time.Hour), time.Time{})},
		"items":    []any{item(1, "k1", "PRODUCT", 10000, 0), item(2, "k2", "PRODUCT", 3000, 0), item(3, "k3", "VOID", -3000, 2)},
		"deposits": []any{map[string]any{"reservationId": 71, "amount": 5000}},
		"member":   map[string]any{"id": 9, "member": true, "level": "GOLD"},
		"orders":   []any{map[string]any{"id": 81, "idempotencyKey": "g:5001:x", "channel": "GUEST", "totalAmount": 10000, "roomId": 101, "lines": []any{}}},
	}
	hourly := map[string]any{"mode": "HOURLY", "defaultPerHour": 6000, "perHour": map[string]any{"BIG": 12000}}
	r.f.set(func() { r.f.snap = snapOf(hourly, open) })
	r.refresh(t)
	r.p.saveCatalog("clock.items", json.RawMessage(`[{"id":"501","name":"足疗","price":12800,"durationMinutes":60,"status":0}]`))
	_, _ = r.p.db.Exec(`INSERT INTO tech_rotation(technician_id, tech_no, work_status, queue_at_ms, skills) VALUES(11,'11','IDLE',1,'[501]')`)
	ref := "c5001"
	r.p.relays.SetRoom(101, true, now.UnixMilli())

	r.c.SetNetUp(false)
	if s := r.p.findSession(r.p.db, "", 5002); s == nil || s.Ref != ref {
		t.Fatalf("并入的会话定位到主会话：%+v", s)
	}
	if _, err := r.p.Open(101, 1); err == nil {
		t.Fatal("镜像会话占用的包房不能再开台")
	}
	d, err := r.p.ClockDispatch("", DispatchReq{SessionID: 5001, SeatID: 7, ItemID: 501})
	if err != nil {
		t.Fatalf("镜像会话离线派钟：%v", err)
	}
	oref := d.(map[string]any)["ref"].(string)
	if v, _ := r.p.EstimateDue(ref); !v.Estimated || !strings.Contains(strings.Join(v.Reasons, ";"), "没下钟") {
		t.Fatalf("有未下钟的钟要提示：%+v", v)
	}
	if _, err := r.p.SettleCash(ref); err == nil || !strings.Contains(err.Error(), "下钟") {
		t.Fatalf("有未下钟的钟不能结账（云端也会拒绝）：%v", err)
	}
	if _, err := r.p.ClockStart("", oref, false); err != nil {
		t.Fatal(err)
	}
	// 提前下钟按门店配置 HALF_CLOCK：刚上钟就下 → 半个钟
	fin, err := r.p.ClockFinish("", oref, false)
	if err != nil || *fin.(map[string]any)["billAmount"].(*int64) != 6400 {
		t.Fatalf("提前下钟按半钟计费：%v %v", fin, err)
	}
	if _, err := r.p.AddItem(ref, "PRODUCT", "啤酒", 2, 1500); err != nil {
		t.Fatal(err)
	}
	// 房费 2h×60 + 1h×120 = 24000；明细 10000 + 6400 + 3000
	v, err := r.p.EstimateDue("5001")
	if err != nil || v.RoomFee != 24000 || v.Items != 19400 || v.Due != 43400 || v.Deposit != 5000 || v.Paid != 5000 || v.Remaining != 38400 {
		t.Fatalf("应收：%+v %v", v, err)
	}
	if !v.Estimated || !strings.Contains(v.Reasons[0], "会员") {
		t.Fatalf("会员权益要云端判定 → estimated：%+v", v)
	}
	out, err := r.p.SettleCash(ref)
	if err != nil || out["status"] != "CLOSED" || out["amountDue"].(int64) != 43400 || out["cash"].(int64) != 38400 || out["estimated"] != true {
		t.Fatalf("断网结账：%v %v", out, err)
	}
	if r.sim[101].On() {
		t.Fatal("结清后当前包房断电")
	}
	pending := r.p.PendingCount()

	// 重复结账 / 并发重复：不再收款、不多写命令
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if o, err := r.p.SettleCash(ref); err != nil || o["duplicate"] != true || o["cash"] != nil {
				t.Errorf("重复结账：%v %v", o, err)
			}
		}()
	}
	wg.Wait()
	if r.p.PendingCount() != pending {
		t.Fatalf("重复结账不产生新命令：%d → %d", pending, r.p.PendingCount())
	}
	// 包房已给下一桌：旧单重复结账不能断新一桌的电
	if _, err := r.p.Open(101, 1); err != nil {
		t.Fatal(err)
	}
	_, _ = r.p.SettleCash(ref)
	if !r.sim[101].On() {
		t.Fatal("旧单重复结账不影响新一桌通电")
	}

	r.c.SetNetUp(true)
	if !r.p.Sync() {
		t.Fatal("恢复后重放")
	}
	var types []string
	for _, c := range r.f.uploads[0] {
		if c.Type == "OPEN" {
			break
		}
		types = append(types, c.Type)
		if c.SessionRef != ref || c.SessionID != 5001 {
			t.Fatalf("镜像会话的命令按云端编号定位：%+v", c)
		}
		if c.Type == "PAY" && c.Method == "RSV_DEPOSIT" && (c.ReservationID != 71 || *c.Amount != 5000) {
			t.Fatalf("定金抵扣命令：%+v", c)
		}
	}
	if got := strings.Join(types, ","); got != "CLOCK_DISPATCH,CLOCK_START,CLOCK_FINISH,ADD_ITEM,SETTLE,PAY,PAY" {
		t.Fatalf("重放顺序：%s", got)
	}
}

// 在线时云端转房、并房、结清、取消都同步到本地；下一次结账用规则（时段价、低消、会员折扣）
func TestMirrorFollowsCloudChanges(t *testing.T) {
	r := newRig(t, Options{})
	cst := time.FixedZone("CST", 8*3600)
	st := time.Date(2026, 12, 22, 17, 0, 0, 0, cst)
	pr := rulePricing("r1", "Asia/Shanghai", "CNY", testRule)
	a := map[string]any{"id": 1, "idempotencyKey": "a", "status": "OPEN", "roomId": 100, "roomType": "KTV", "billId": 11, "segments": []any{seg(100, "KTV", st, time.Time{})}}
	b := map[string]any{"id": 2, "idempotencyKey": "b", "status": "OPEN", "roomId": 101, "roomType": "BIG", "billId": 12,
		"segments": []any{seg(101, "BIG", st, time.Time{})}, "items": []any{item(9, "bk", "PRODUCT", 100, 0)}}
	r.f.set(func() { r.f.snap = snapOf(pr, a, b) })
	r.refresh(t)
	// 17:00–18:00 日场 6000 + 18:00–19:00 夜场 12000 = 18000 → 低消 30000 补 12000
	got, err := r.p.priceSession(r.p.db, "c1", st.Add(2*time.Hour).UnixMilli())
	if err != nil || got.RoomFee != 18000 || got.TopUp != 12000 || got.due() != 30000 || len(got.Reasons) != 0 {
		t.Fatalf("时段价 + 低消：%+v %v", got, err)
	}
	a["member"] = map[string]any{"id": 3, "member": true, "level": "GOLD"}
	r.refresh(t)
	got, _ = r.p.priceSession(r.p.db, "c1", st.Add(4*time.Hour).UnixMilli())
	if got.RoomFee != 42000 || got.Discount != 4200 || got.TopUp != 0 {
		t.Fatalf("会员折扣：%+v", got)
	}
	// 云端：B 结清，A 转到 101
	a["roomId"], a["roomType"] = 101, "BIG"
	a["segments"] = []any{seg(100, "KTV", st, st.Add(time.Hour)), seg(101, "BIG", st.Add(time.Hour), time.Time{})}
	r.f.set(func() { r.f.snap = snapOf(pr, a) })
	r.refresh(t)
	if s, _ := loadSession(r.p.db, "c2"); s.Status != "CLOSED" {
		t.Fatalf("云端已结的会话本地关闭：%+v", s)
	}
	if r.p.roomSession(100, `'OPEN'`) != "" || r.p.roomSession(101, `'OPEN'`) != "c1" {
		t.Fatal("转房后原包房释放、新包房占用")
	}
	// B 重新开台（新会话 4）并入 A
	a["mergedSessionIds"] = []int{4}
	c := map[string]any{"id": 4, "idempotencyKey": "d", "status": "OPEN", "roomId": 100, "roomType": "KTV", "billId": 14,
		"segments": []any{seg(100, "KTV", st.Add(time.Hour), time.Time{})}, "items": []any{item(20, "dk", "PRODUCT", 500, 0)}}
	delete(a, "mergedSessionIds")
	r.f.set(func() { r.f.snap = snapOf(pr, a, c) })
	r.refresh(t)
	a["mergedSessionIds"] = []int{4}
	alone, err := r.p.priceSession(r.p.db, "c1", st.Add(4*time.Hour).UnixMilli())
	if err != nil {
		t.Fatal(err)
	}
	other, err := r.p.priceSession(r.p.db, "c4", st.Add(4*time.Hour).UnixMilli())
	if err != nil {
		t.Fatal(err)
	}
	merged := seg(100, "KTV", st.Add(time.Hour), time.Time{})
	merged["sessionId"] = 4
	a["segments"] = append(a["segments"].([]any), merged)
	a["items"] = []any{item(20, "dk", "PRODUCT", 500, 0)}
	r.f.set(func() { r.f.snap = snapOf(pr, a) })
	r.refresh(t)
	if s, _ := loadSession(r.p.db, "c4"); s.Status != "MERGED" {
		t.Fatalf("并入的会话：%+v", s)
	}
	var ref string
	_ = r.p.db.QueryRow(`SELECT session_ref FROM items WHERE key='dk'`).Scan(&ref)
	if ref != "c1" || r.p.roomSession(100, `'OPEN'`) != "c1" {
		t.Fatalf("并房后明细与包房归主会话：%s", ref)
	}
	// 并房后两间房同时使用（时段重叠）：各房各算再相加
	both, err := r.p.priceSession(r.p.db, "c1", st.Add(4*time.Hour).UnixMilli())
	if err != nil || both.RoomFee != alone.RoomFee+other.RoomFee || len(both.Lines) != len(alone.Lines)+len(other.Lines) {
		t.Fatalf("并房计价：%+v，单独 %+v / %+v：%v", both, alone, other, err)
	}
	// 快照不完整时不能把本地会话误关
	r.f.set(func() { r.f.snap = map[string]any{} })
	r.p.RefreshFromCloud()
	if s, _ := loadSession(r.p.db, "c1"); s.Status != "OPEN" || r.p.mirrorErr == "" {
		t.Fatalf("不完整快照：%+v", s)
	}
}

// 断网瞬间：在线请求其实已成功、回应丢了 → 转离线再做一次。幂等键不变，云端不会收两次
func TestOnlineSucceededThenOffline(t *testing.T) {
	r := newRig(t, Options{})
	st := time.Now().Add(-time.Hour)
	s := map[string]any{"id": 1, "idempotencyKey": "a", "status": "OPEN", "roomId": 100, "roomType": "KTV", "billId": 11, "segments": []any{seg(100, "KTV", st, time.Time{})}}
	hourly := map[string]any{"mode": "HOURLY", "defaultPerHour": 6000}
	r.f.set(func() {
		r.f.snap = snapOf(hourly, s)
		r.f.reply["/trade/bill/start-settle"] = func(map[string]any) (int, any) { return 0, map[string]any{"id": 11, "amountDue": 6000} }
	})
	r.refresh(t)
	var payKey string
	r.f.set(func() {
		r.f.reply["/trade/bill/pay"] = func(b map[string]any) (int, any) { payKey = b["idempotencyKey"].(string); return 0, map[string]any{} }
		r.f.drop["/trade/bill/pay"] = true
	})
	out, err := r.p.SettleCash("c1")
	if err != nil || out["settleMode"] != "ONLINE" || out["payMode"] != "OFFLINE" || out["status"] != "CLOSED" {
		t.Fatalf("收款回应丢失转离线：%v %v", out, err)
	}
	cmds, _ := cmdlog.Load(r.p.db, `state='PENDING'`, 10)
	var onlineKey string
	r.f.set(func() { onlineKey = payKey })
	if len(cmds) != 1 || cmds[0].Type != "PAY" || cmds[0].IdempotencyKey != onlineKey {
		t.Fatalf("离线收款沿用在线的幂等键：%v %s", cmds, onlineKey)
	}
	if out, err = r.p.SettleCash("c1"); err != nil || out["duplicate"] != true || r.p.PendingCount() != 1 {
		t.Fatalf("再点一次结账不重复收款：%v %v", out, err)
	}
}

// 本地状态落后：云端已进入结账 / 已收齐时，按云端状态继续，不重复收款
func TestStaleLocalStateResyncs(t *testing.T) {
	r := newRig(t, Options{})
	st := time.Now().Add(-time.Hour)
	mk := func(status string, due, paid int) map[string]any {
		return map[string]any{"id": 1, "idempotencyKey": "a", "status": status, "roomId": 100, "roomType": "KTV", "billId": 11,
			"amountDue": due, "paidAmount": paid, "segments": []any{seg(100, "KTV", st, time.Time{})}}
	}
	hourly := map[string]any{"mode": "HOURLY", "defaultPerHour": 6000}
	r.f.set(func() { r.f.snap = snapOf(hourly, mk("OPEN", 0, 0)) })
	r.refresh(t)
	var paid []float64
	r.f.set(func() {
		r.f.snap = snapOf(hourly, mk("SETTLING", 6000, 2000)) // 别处已结账并收了 2000
		r.f.reply["/trade/bill/start-settle"] = func(map[string]any) (int, any) { return codeBillNotOpen, nil }
		r.f.reply["/trade/bill/pay"] = func(b map[string]any) (int, any) { paid = append(paid, b["amount"].(float64)); return 0, nil }
	})
	out, err := r.p.SettleCash("c1")
	if err != nil || out["status"] != "CLOSED" || len(paid) != 1 || paid[0] != 4000 {
		t.Fatalf("按云端应收只收剩余：%v %v %v", out, err, paid)
	}
	// 云端已收齐（超付被拒）→ 镜像后识别为已结清
	r.f.set(func() { r.f.snap = snapOf(hourly, mk("SETTLING", 6000, 2000)) })
	r.refresh(t)
	r.f.set(func() {
		r.f.snap = snapOf(hourly)
		r.f.reply["/trade/bill/pay"] = func(map[string]any) (int, any) { return codeBillOverpay, nil }
	})
	out, err = r.p.SettleCash("c1")
	if err != nil || out["duplicate"] != true || out["cash"] != nil || out["status"] != "CLOSED" {
		t.Fatalf("云端已收齐不再收：%v %v", out, err)
	}
}

// 真实断网（请求发出去没有回应）：第一次操作等一次超时后，后续操作立即按断网处理，不被心跳 / 续约卡住
func TestBlackholeDoesNotBlockCashier(t *testing.T) {
	r := newRig(t, Options{})
	st := time.Now().Add(-time.Hour)
	r.f.set(func() {
		r.f.snap = snapOf(map[string]any{"mode": "HOURLY", "defaultPerHour": 6000}, map[string]any{"id": 1, "idempotencyKey": "a",
			"status": "OPEN", "roomId": 100, "roomType": "KTV", "billId": 11, "segments": []any{seg(100, "KTV", st, time.Time{})}})
	})
	r.refresh(t)
	r.f.set(func() { r.f.slow = 5 * time.Second })
	r.l.Tick() // 心跳先发现断网
	go r.l.Tick()
	time.Sleep(20 * time.Millisecond) // 续约请求正在等超时
	begin := time.Now()
	if _, err := r.p.AddItem("c1", "PRODUCT", "水", 1, 500); err != nil {
		t.Fatal(err)
	}
	out, err := r.p.SettleCash("c1")
	if err != nil || out["amountDue"].(int64) != 6500 {
		t.Fatalf("%v %v", out, err)
	}
	if d := time.Since(begin); d > 200*time.Millisecond {
		t.Fatalf("断网时操作不能等云端超时：%v", d)
	}
}
