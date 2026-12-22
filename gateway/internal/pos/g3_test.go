package pos

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
	"moozu/gateway/internal/cmdlog"
	"moozu/gateway/internal/guestpass"
	"moozu/gateway/internal/lease"
	"moozu/gateway/internal/printer"
	"moozu/gateway/internal/relay"
	"moozu/gateway/internal/store"
)

const g3Secret = "device-secret-of-gw"

// g3Fixture 断网网关：包房 100（在线开台，云端会话 9001）、200（9002），菜单啤酒（BAR）、果盘（KITCHEN）
func g3Fixture(t *testing.T, ops OpsOptions) (*POS, *fakeEdge, *cloud.Client, map[string]*memPrinter, string) {
	t.Helper()
	f := &fakeEdge{}
	srv := httptest.NewServer(http.HandlerFunc(f.handler))
	t.Cleanup(srv.Close)
	db, _ := store.Open(t.TempDir())
	t.Cleanup(func() { db.Close() })
	clk := clock.New()
	c := cloud.New(srv.URL, "1", "2", clk, time.Second)
	c.DeviceCode, c.EdgeSecret, c.Token = "gw", "e", "t"
	l := lease.New(c, time.Second, t.Logf)
	p := New(db, c, clk, l, relay.NewManager(db, nil),
		Options{AllowPlaceholder: true, Rooms: []Room{{ID: 100, RoomType: "KTV"}, {ID: 200, RoomType: "KTV"}}}, t.Logf)
	prs := map[string]*memPrinter{"bar": {}, "kitchen": {}, "desk": {}}
	ops.TicketPrinter = "bar"
	ops.StationPrinters = map[string]string{"KITCHEN": "kitchen"}
	ops.GuestPass = GuestPassIdentity{TenantID: "1", StoreID: "2", DeviceCode: "gw", DeviceSecret: g3Secret}
	p.SetOps(ops, map[string]printer.Driver{"bar": prs["bar"], "kitchen": prs["kitchen"], "desk": prs["desk"]})
	p.saveCatalog("service.menu", json.RawMessage(`[{"name":"酒水","items":[
		{"skuId":"801","productName":"啤酒","specName":"瓶","station":"BAR","price":1500,"soldOut":false},
		{"skuId":"802","productName":"果盘","specName":"大","station":"KITCHEN","price":3800,"soldOut":false}]}]`))
	c.SetNetUp(false)
	a, err := p.Open(100, 2)
	if err != nil {
		t.Fatal(err)
	}
	b, err := p.Open(200, 2)
	if err != nil {
		t.Fatal(err)
	}
	_, _ = db.Exec(`UPDATE sessions SET cloud_id=9001 WHERE ref=?`, a["sessionRef"])
	_, _ = db.Exec(`UPDATE sessions SET cloud_id=9002 WHERE ref=?`, b["sessionRef"])
	pass := guestpass.Sign(g3Secret, guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", SessionID: 9001,
		RoomID: 100, ExpiresAtMs: clk.NowMs() + 3600_000})
	return p, f, c, prs, pass
}

func cloudTicket(key, station string, lines ...string) json.RawMessage {
	b, _ := json.Marshal(CloudTicket{OrderKey: key, OrderID: "5001", Station: station, Title: "出品单 " + station, Lines: lines})
	return b
}

func countJobs(m *memPrinter, sub string) int {
	m.mu.Lock()
	defer m.mu.Unlock()
	n := 0
	for _, j := range m.jobs {
		if strings.Contains(j, sub) {
			n++
		}
	}
	return n
}

// G3 出品单不重复打印（顺序一）：顾客在线点单超时但云端已成功、网关还没镜像 → 顾客端同一幂等键转网关下单，网关本地先打印；
// 恢复后云端经设备通道下发的同键出品单到达，识别为已打印、不再打
func TestTicketDedupeLocalFirstThenCloud(t *testing.T) {
	p, _, _, prs, pass := g3Fixture(t, OpsOptions{})
	out, err := p.GuestPlace(pass, PlaceReq{Lines: []cmdlog.Line{{SkuID: 801, Quantity: 1}, {SkuID: 802, Quantity: 1}},
		IdempotencyKey: "k1"})
	if err != nil || out.(map[string]any)["mode"] != "OFFLINE" {
		t.Fatalf("离线下单：%v %v", out, err)
	}
	if countJobs(prs["bar"], "#svc-g:9001:k1-BAR") != 1 || countJobs(prs["kitchen"], "#svc-g:9001:k1-KITCHEN") != 1 {
		t.Fatalf("按档口本地打印：bar %v kitchen %v", prs["bar"].jobs, prs["kitchen"].jobs)
	}
	for _, st := range []string{"BAR", "KITCHEN"} {
		printed, err := p.PrintCloudTicket(cloudTicket("g:9001:k1", st, "啤酒（瓶） × 1"))
		if err != nil || printed != TicketDuplicate {
			t.Fatalf("云端同键出品单 %s 识别为已打印：%v %v", st, printed, err)
		}
	}
	if len(prs["bar"].jobs) != 1 || len(prs["kitchen"].jobs) != 1 {
		t.Fatalf("同一点单键每个档口只打一张：bar %d kitchen %d", len(prs["bar"].jobs), len(prs["kitchen"].jobs))
	}
	var src string
	var skipped int
	_ = p.db.QueryRow(`SELECT source, skipped FROM printed_tickets WHERE order_key='g:9001:k1' AND station='BAR'`).Scan(&src, &skipped)
	if src != "LOCAL" || skipped != 1 {
		t.Fatalf("打印记录：本地先打、云端那张跳过一次：%s %d", src, skipped)
	}
	// 别的点单键照常打印（大小写 / 空白规范化）
	if printed, _ := p.PrintCloudTicket(cloudTicket(" g:9001:other ", "bar", "啤酒（瓶） × 2")); printed != TicketPrinted ||
		countJobs(prs["bar"], "#svc-g:9001:other-BAR") != 1 {
		t.Fatalf("新点单的云端出品单照常打印：%v", prs["bar"].jobs)
	}
	// 重复下发同一张（QoS0 重发）也只打一次
	if printed, _ := p.PrintCloudTicket(cloudTicket("g:9001:other", "BAR")); printed != TicketDuplicate {
		t.Fatal("同一张云端出品单重发不重打")
	}
}

// G3 出品单不重复打印（顺序二）：云端出品单先经设备通道到达并打印（BAR），网关还没镜像这张单时断网，
// 顾客端同一幂等键转网关下单 → 记账（恢复后云端按键去重），已打印的档口不再打印、云端没下发的档口照常打印
func TestTicketDedupeCloudFirstThenLocal(t *testing.T) {
	p, f, c, prs, pass := g3Fixture(t, OpsOptions{})
	if printed, err := p.PrintCloudTicket(cloudTicket("g:9001:k2", "BAR", "包房 100｜扫码｜单号 5001", "啤酒（瓶） × 1")); err != nil || printed != TicketPrinted {
		t.Fatalf("云端出品单打印：%v %v", printed, err)
	}
	if countJobs(prs["bar"], "#svc-g:9001:k2-BAR") != 1 || !strings.Contains(prs["bar"].jobs[0], "单号 5001") {
		t.Fatalf("云端出品单按档口打印机打印：%v", prs["bar"].jobs)
	}
	out, err := p.GuestPlace(pass, PlaceReq{Lines: []cmdlog.Line{{SkuID: 801, Quantity: 1}, {SkuID: 802, Quantity: 1}},
		IdempotencyKey: "k2"})
	if err != nil || out.(map[string]any)["mode"] != "OFFLINE" {
		t.Fatalf("网关没镜像到这张单：照常离线记账：%v %v", out, err)
	}
	if len(prs["bar"].jobs) != 1 {
		t.Fatalf("BAR 已由云端打印过，网关不再打印：%d", len(prs["bar"].jobs))
	}
	if countJobs(prs["kitchen"], "#svc-g:9001:k2-KITCHEN") != 1 {
		t.Fatalf("KITCHEN 云端没下发过，网关照常打印：%v", prs["kitchen"].jobs)
	}
	// 员工点单（非 g: 键）同样按键去重
	if _, err := p.PrintCloudTicket(cloudTicket("staff-key-1", "BAR")); err != nil {
		t.Fatal(err)
	}
	ref := p.sessionByRoom(200).Ref
	if _, err := p.SvcPlace("", PlaceReq{SessionRef: ref, Lines: []cmdlog.Line{{SkuID: 801, Quantity: 1}}, IdempotencyKey: "staff-key-1"}); err != nil {
		t.Fatal(err)
	}
	if countJobs(prs["bar"], "#svc-staff-key-1-BAR") != 1 {
		t.Fatalf("员工点单同键只打一张：%v", prs["bar"].jobs)
	}
	// 重放：命令照常上传（云端按幂等键去重），重放本身不触发打印
	c.SetNetUp(true)
	if !p.Sync() {
		t.Fatal("恢复后重放")
	}
	keys := []string{}
	for _, cmd := range f.uploads[0] {
		if cmd.Type == CmdSvcOrder {
			keys = append(keys, cmd.IdempotencyKey)
		}
	}
	if strings.Join(keys, ",") != "g:9001:k2,staff-key-1" {
		t.Fatalf("重放的点单键：%v", keys)
	}
	if len(prs["bar"].jobs) != 2 || len(prs["kitchen"].jobs) != 1 {
		t.Fatalf("重放不打印：bar %d kitchen %d", len(prs["bar"].jobs), len(prs["kitchen"].jobs))
	}
	// 坏的事件；档口没有打印机 / 不出单
	if _, err := p.PrintCloudTicket(json.RawMessage(`{"station":"BAR"}`)); err == nil {
		t.Fatal("缺 orderKey 的事件报错")
	}
	p.ops.TicketPrinter = "missing"
	if st, _ := p.PrintCloudTicket(cloudTicket("g:9001:k9", "BAR")); st != TicketNoPrinter {
		t.Fatalf("没有打印机：%s", st)
	}
	if st, _ := p.PrintCloudTicket(cloudTicket("g:9001:k9", "NONE")); st != TicketNoPrinter {
		t.Fatalf("NONE 档口不出单：%s", st)
	}
}

// G3 顾客断网呼叫：凭断网凭证、只能呼叫自己的包房、同房同类型 60 秒内合并、打印呼叫单提醒员工、员工经网关列表看到并完成、
// 恢复后重放 SVC_CALL（渠道 GUEST，幂等键 = callRef）+ SVC_CALL_DONE
func TestGuestCallOffline(t *testing.T) {
	p, f, c, prs, pass := g3Fixture(t, OpsOptions{CallPrinter: "desk"})
	expect := func(name string, code int, pass string, r GuestCallReq) {
		t.Helper()
		_, err := p.GuestCall(pass, r)
		pe, ok := err.(*Error)
		if !ok || pe.Code != code {
			t.Fatalf("%s：期望 %d，实际 %v", name, code, err)
		}
	}
	expect("无凭证", 401, "", GuestCallReq{CallType: "WATER"})
	expect("伪造凭证", 401, guestpass.Sign("forged", guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw",
		SessionID: 9001, RoomID: 100, ExpiresAtMs: time.Now().UnixMilli() + 60_000}), GuestCallReq{CallType: "WATER"})
	expect("呼叫别的包房", 403, pass, GuestCallReq{RoomID: 200, CallType: "WATER"})
	expect("类型不对", 400, pass, GuestCallReq{CallType: "DANCE"})

	first, err := p.GuestCall(pass, GuestCallReq{RoomID: 100, CallType: "water", Note: "两瓶热水"})
	if err != nil {
		t.Fatal(err)
	}
	fc := first.(map[string]any)
	if fc["mode"] != "OFFLINE" || fc["status"] != "PENDING" || fc["callType"] != "WATER" {
		t.Fatalf("离线登记：%v", fc)
	}
	if countJobs(prs["desk"], "呼叫 加水") != 1 || countJobs(prs["desk"], "两瓶热水") != 1 {
		t.Fatalf("打印呼叫单提醒员工：%v", prs["desk"].jobs)
	}
	again, _ := p.GuestCall(pass, GuestCallReq{CallType: "WATER"})
	if again.(map[string]any)["ref"] != fc["ref"] || again.(map[string]any)["mode"] != "DUPLICATE" {
		t.Fatalf("连按合并为同一条：%v", again)
	}
	other, _ := p.GuestCall(pass, GuestCallReq{CallType: "BILL"})
	if other.(map[string]any)["ref"] == fc["ref"] {
		t.Fatal("不同类型不合并")
	}
	if len(prs["desk"].jobs) != 2 {
		t.Fatalf("合并的呼叫不再打印：%d", len(prs["desk"].jobs))
	}
	// 员工经网关看到（断网时网关本地列表），处理后照常 done
	active := p.ActiveCallsLocal()
	if len(active) != 2 || active[0]["channel"] != "GUEST" || active[0]["roomId"] != "100" || active[0]["sessionId"] != "9001" ||
		active[0]["note"] != "两瓶热水" {
		t.Fatalf("员工呼叫列表：%v", active)
	}
	if _, err := p.SvcCallDone("", fc["ref"].(string)); err != nil {
		t.Fatal(err)
	}
	if len(p.ActiveCallsLocal()) != 1 {
		t.Fatal("完成后不在未完成列表")
	}
	// 完成后 60 秒内再按：仍合并（防连按刷单）；超过合并窗口再按：新呼叫
	if r, _ := p.GuestCall(pass, GuestCallReq{CallType: "WATER"}); r.(map[string]any)["ref"] != fc["ref"] {
		t.Fatalf("合并窗口内合并：%v", r)
	}
	_, _ = p.db.Exec(`UPDATE svc_calls SET at_ms = at_ms - 61000 WHERE ref=?`, fc["ref"])
	later, _ := p.GuestCall(pass, GuestCallReq{CallType: "WATER"})
	if later.(map[string]any)["ref"] == fc["ref"] || later.(map[string]any)["mode"] != "OFFLINE" {
		t.Fatalf("超过合并窗口为新呼叫：%v", later)
	}
	// 在线时不受理（顾客直接在线呼叫）
	c.SetNetUp(true)
	if !p.Sync() {
		t.Fatal("恢复后重放")
	}
	var calls []cmdlog.Command
	for _, cmd := range f.uploads[0] {
		if cmd.Type == CmdSvcCall || cmd.Type == CmdSvcCallDone {
			calls = append(calls, cmd)
		}
	}
	if len(calls) != 4 || calls[0].Type != CmdSvcCall || calls[0].Channel != "GUEST" || calls[0].CallRef != calls[0].IdempotencyKey ||
		calls[0].CallType != "WATER" || calls[0].Note != "两瓶热水" || calls[0].SessionID != 9001 ||
		calls[2].Type != CmdSvcCallDone || calls[2].CallRef != fc["ref"] {
		t.Fatalf("重放：呼叫（GUEST）、呼叫、完成、呼叫：%+v", calls)
	}
	expect("网络正常时不受理", 409, pass, GuestCallReq{CallType: "WAITER"})
}

// G3 呼叫单打印机："none" 不打印，空用出品默认打印机
func TestGuestCallPrinterConfig(t *testing.T) {
	p, _, _, prs, pass := g3Fixture(t, OpsOptions{})
	if _, err := p.GuestCall(pass, GuestCallReq{CallType: "WAITER"}); err != nil {
		t.Fatal(err)
	}
	if countJobs(prs["bar"], "呼叫 服务员") != 1 {
		t.Fatalf("没配呼叫单打印机用出品默认打印机：%v", prs["bar"].jobs)
	}
	p.ops.CallPrinter = "none"
	if _, err := p.GuestCall(pass, GuestCallReq{CallType: "TECHNICIAN"}); err != nil {
		t.Fatal(err)
	}
	if len(prs["bar"].jobs)+len(prs["desk"].jobs)+len(prs["kitchen"].jobs) != 1 {
		t.Fatal("none 不打印")
	}
}
