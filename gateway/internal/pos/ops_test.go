package pos

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/lease"
	"moozu/gateway/internal/printer"
	"moozu/gateway/internal/relay"
	"moozu/gateway/internal/store"
)

type memPrinter struct {
	mu   sync.Mutex
	jobs []string
}

func (m *memPrinter) Print(b []byte) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.jobs = append(m.jobs, string(b))
	return nil
}
func (m *memPrinter) Healthy() bool { return true }

// 断网：开台 → 轮钟派钟（本地队列）→ 上钟 → 加钟（本地确认码）→ 顾客确认 → 下钟 → 点单（本地出品单）→ 呼叫 / 完成 → 结账；
// 恢复后与收银命令一起按序重放，回填云端编号，本地明细键改成云端账单的键
func TestOfflineClockAndServiceReplay(t *testing.T) {
	f := &fakeEdge{}
	srv := httptest.NewServer(http.HandlerFunc(f.handler))
	defer srv.Close()
	db, _ := store.Open(t.TempDir())
	defer db.Close()
	clk := clock.New()
	c := cloud.New(srv.URL, "1", "2", clk, time.Second)
	c.DeviceCode, c.EdgeSecret, c.Token = "gw", "e", "t"
	l := lease.New(c, time.Second, t.Logf)
	rm := relay.NewManager(db, nil)
	p := New(db, c, clk, l, rm, Options{AllowPlaceholder: true, Rooms: []Room{{ID: 100, RoomType: "KTV"}}, DefaultPerHour: 0}, t.Logf)
	bar, clockPr := &memPrinter{}, &memPrinter{}
	p.SetOps(OpsOptions{RequireCustomerConfirm: true, TicketPrinter: "bar", ClockPrinter: "clk",
		ConfirmURL: "http://gw/local/clock/confirm?token="}, map[string]printer.Driver{"bar": bar, "clk": clockPr})
	// 目录缓存（在线时由 RefreshFromCloud 拉取）
	p.saveCatalog("clock.items", json.RawMessage(`[{"id":"501","name":"足疗60分钟","price":12800,"durationMinutes":60,"status":0}]`))
	p.saveCatalog("service.menu", json.RawMessage(`[{"name":"酒水","items":[{"skuId":"801","productName":"啤酒","specName":"瓶","station":"BAR","price":1500,"soldOut":false},
		{"skuId":"802","productName":"果盘","specName":"大","station":"BAR","price":3800,"soldOut":true}]}]`))
	_, _ = db.Exec(`INSERT INTO tech_rotation(technician_id, tech_no, work_status, queue_at_ms, skills) VALUES
		(11,'11','IDLE',2000,'[501]'),(12,'12','IDLE',1000,'[999]'),(13,'13','IDLE',3000,'[501]')`)

	c.SetNetUp(false)
	open, err := p.Open(100, 2)
	if err != nil {
		t.Fatal(err)
	}
	ref := open["sessionRef"].(string)
	d, err := p.ClockDispatch("", DispatchReq{SessionRef: ref, SeatID: 7, ItemID: 501})
	if err != nil {
		t.Fatalf("离线轮钟：%v", err)
	}
	order := d.(map[string]any)
	if order["technicianId"].(int64) != 11 || order["dispatchType"] != "ROTATION" || order["mode"] != "OFFLINE" {
		t.Fatalf("按本地队列派给会做该项目、排最前的技师 11：%v", order)
	}
	if _, err := p.ClockDispatch("", DispatchReq{SessionRef: ref, SeatID: 7, ItemID: 501}); err == nil {
		t.Fatal("同一客位还有未下钟的钟")
	}
	oref := order["ref"].(string)
	if _, err := p.ClockStart("", oref, false); err != nil {
		t.Fatal(err)
	}
	ext, err := p.ClockExtend("", ExtensionReq{OrderID: oref, Units: 1}, false)
	if err != nil {
		t.Fatal(err)
	}
	e := ext.(map[string]any)
	token := e["token"].(string)
	if e["applied"].(bool) || !strings.HasPrefix(e["confirmUrl"].(string), "http://gw/local/clock/confirm?token=") {
		t.Fatalf("离线加钟待顾客确认，给出店内确认页：%v", e)
	}
	if _, err := p.ClockConfirm("wrong"); err == nil {
		t.Fatal("错误确认码被拒")
	}
	cf, err := p.ClockConfirm(token)
	if err != nil || cf.(map[string]any)["status"] != "CONFIRMED" {
		t.Fatalf("顾客凭确认码确认：%v %v", cf, err)
	}
	// 到点提醒：把到点时间拨到过去
	_, _ = db.Exec(`UPDATE clock_orders SET planned_end_ms=? WHERE ref=?`, clk.NowMs()-1, oref)
	p.ClockTick()
	p.ClockTick()
	if len(clockPr.jobs) != 1 || !strings.Contains(clockPr.jobs[0], "到点提醒") {
		t.Fatalf("到点提醒打印一次：%d", len(clockPr.jobs))
	}
	fin, err := p.ClockFinish("", oref, false)
	if err != nil || *fin.(map[string]any)["billAmount"].(*int64) != 25600 {
		t.Fatalf("下钟按 2 个钟计费：%v %v", fin, err)
	}
	var st string
	_ = db.QueryRow(`SELECT work_status FROM tech_rotation WHERE technician_id=11`).Scan(&st)
	if st != "IDLE" {
		t.Fatalf("下钟后技师回到队列：%s", st)
	}
	if _, err := p.SvcPlace("", PlaceReq{SessionRef: ref, Lines: []cmdlog.Line{{SkuID: 802, Quantity: 1}}}); err == nil {
		t.Fatal("售罄商品被拒")
	}
	if _, err := p.SvcPlace("", PlaceReq{SessionRef: ref, Lines: []cmdlog.Line{{SkuID: 801, Quantity: 2}}, Remark: "冰的"}); err != nil {
		t.Fatal(err)
	}
	if len(bar.jobs) != 1 || !strings.Contains(bar.jobs[0], "啤酒") || !strings.Contains(bar.jobs[0], "冰的") {
		t.Fatalf("离线出品单本地打印：%v", bar.jobs)
	}
	call, err := p.SvcCallCreate("", CallReq{SessionRef: ref, CallType: "WATER"})
	if err != nil {
		t.Fatal(err)
	}
	again, _ := p.SvcCallCreate("", CallReq{SessionRef: ref, CallType: "WATER"})
	if again.(map[string]any)["ref"] != call.(map[string]any)["ref"] {
		t.Fatal("连按返回同一条呼叫")
	}
	if _, err := p.SvcCallDone("", call.(map[string]any)["ref"].(string)); err != nil {
		t.Fatal(err)
	}
	out, err := p.SettleCash(ref)
	if err != nil || out["amountDue"].(int64) != 25600+3000 {
		t.Fatalf("离线结账应收含钟费与点单：%v %v", out, err)
	}
	// 待重放：开台、派钟、上钟、加钟、确认、下钟、点单、呼叫、呼叫完成、结账、收款
	if p.PendingCount() != 11 {
		t.Fatalf("11 条离线命令：%d", p.PendingCount())
	}
	c.SetNetUp(true)
	if !p.Sync() {
		t.Fatal("恢复后重放")
	}
	types := []string{}
	for _, cmd := range f.uploads[0] {
		types = append(types, cmd.Type)
		if !cmd.Offline {
			t.Fatalf("离线标记：%v", cmd)
		}
	}
	want := "OPEN,CLOCK_DISPATCH,CLOCK_START,CLOCK_EXTEND,CLOCK_CONFIRM,CLOCK_FINISH,SVC_ORDER,SVC_CALL,SVC_CALL_DONE,SETTLE,PAY"
	if strings.Join(types, ",") != want {
		t.Fatalf("按序重放：%v", types)
	}
	if up := f.uploads[0][1]; up.ClockRef != oref || up.TechnicianID != 11 || up.DispatchType != "ROTATION" || up.SessionRef != ref {
		t.Fatalf("派钟命令带网关选定的技师与派钟类型：%+v", up)
	}
	if up := f.uploads[0][5]; up.ExpectedAmount == nil || *up.ExpectedAmount != 25600 {
		t.Fatalf("下钟命令带网关计费金额：%+v", up)
	}
	var cloudOrderID int64
	_ = db.QueryRow(`SELECT cloud_id FROM clock_orders WHERE ref=?`, oref).Scan(&cloudOrderID)
	if cloudOrderID != 1001 {
		t.Fatalf("回填云端钟单编号：%d", cloudOrderID)
	}
	var n int
	_ = db.QueryRow(`SELECT COUNT(*) FROM items WHERE key='clock:1005' OR key LIKE 'svc:1006:%'`).Scan(&n)
	if n != 2 {
		t.Fatalf("本地明细键改成云端账单的键：%d", n)
	}
	if st := p.Status(); !st["hashChainOk"].(bool) || st["hashChainLength"].(int) != 11 {
		t.Fatalf("哈希链：%v", st)
	}
}

// 技师端离线：只认在线时登录过的令牌，且只能报自己的钟
func TestOfflineTechIdentity(t *testing.T) {
	db, _ := store.Open(t.TempDir())
	defer db.Close()
	clk := clock.New()
	c := cloud.New("http://127.0.0.1:1", "1", "2", clk, time.Second)
	c.DeviceCode, c.EdgeSecret, c.Token = "gw", "e", "t"
	p := New(db, c, clk, lease.New(c, time.Second, t.Logf), relay.NewManager(db, nil), Options{AllowPlaceholder: true, Rooms: []Room{{ID: 1, RoomType: "KTV"}}}, t.Logf)
	c.SetNetUp(false)
	p.saveCatalog("clock.items", json.RawMessage(`[{"id":501,"name":"足疗","price":100,"durationMinutes":60,"status":0}]`))
	_, _ = db.Exec(`INSERT INTO tech_rotation(technician_id, tech_no, work_status, queue_at_ms, skills) VALUES (21,'21','IDLE',1,'[501]'),(22,'22','IDLE',2,'[501]')`)
	open, _ := p.Open(1, 1)
	d, err := p.ClockDispatch("", DispatchReq{SessionRef: open["sessionRef"].(string), SeatID: 1, ItemID: 501, TechnicianID: 22})
	if err != nil || d.(map[string]any)["dispatchType"] != "REQUESTED" {
		t.Fatalf("离线点钟：%v %v", d, err)
	}
	oref := d.(map[string]any)["ref"].(string)
	if _, err := p.ClockStart("tok-a", oref, true); err == nil || !strings.Contains(err.Error(), "登录过") {
		t.Fatalf("没见过的令牌被拒：%v", err)
	}
	p.learnTech("tok-a", 21)
	p.learnTech("tok-b", 22)
	if _, err := p.ClockStart("tok-a", oref, true); err == nil {
		t.Fatal("不是本人的钟被拒")
	}
	if _, err := p.ClockStart("tok-b", oref, true); err != nil {
		t.Fatal(err)
	}
	my, err := p.MyStatus("tok-b")
	if err != nil || my.(map[string]any)["currentClock"] == nil {
		t.Fatalf("离线我的钟：%v %v", my, err)
	}
	if _, err := p.ClockWork("tok-b", 0, "OFF", true); err == nil {
		t.Fatal("上钟中不能下班")
	}
	if _, err := p.ClockWork("tok-a", 0, "RESTING", true); err != nil {
		t.Fatal(err)
	}
}
