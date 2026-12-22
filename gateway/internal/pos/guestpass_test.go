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

// 断网店内扫码点单必须凭断网点单凭证（安全审查 G1）：无凭证、伪造签名、过期、别的包房 / 会话、别的门店 / 网关都被拒，
// 自己包房当前会话的凭证通过
func TestGuestPlaceRequiresOfflinePass(t *testing.T) {
	f := &fakeEdge{}
	srv := httptest.NewServer(http.HandlerFunc(f.handler))
	defer srv.Close()
	db, _ := store.Open(t.TempDir())
	defer db.Close()
	clk := clock.New()
	c := cloud.New(srv.URL, "1", "2", clk, time.Second)
	c.DeviceCode, c.EdgeSecret, c.Token = "gw", "e", "t"
	l := lease.New(c, time.Second, t.Logf)
	p := New(db, c, clk, l, relay.NewManager(db, nil),
		Options{AllowPlaceholder: true, Rooms: []Room{{ID: 100, RoomType: "KTV"}, {ID: 200, RoomType: "KTV"}}}, t.Logf)
	const secret = "device-secret-of-gw"
	p.SetOps(OpsOptions{TicketPrinter: "bar", GuestPass: GuestPassIdentity{TenantID: "1", StoreID: "2", DeviceCode: "gw",
		DeviceSecret: secret}}, map[string]printer.Driver{"bar": &memPrinter{}})
	p.saveCatalog("service.menu", json.RawMessage(`[{"name":"酒水","items":[{"skuId":"801","productName":"啤酒","specName":"瓶","station":"BAR","price":1500,"soldOut":false}]}]`))

	c.SetNetUp(false)
	openA, err := p.Open(100, 2)
	if err != nil {
		t.Fatal(err)
	}
	openB, err := p.Open(200, 2)
	if err != nil {
		t.Fatal(err)
	}
	// 两间房都是在线经网关开的台（云端编号已知）
	_, _ = db.Exec(`UPDATE sessions SET cloud_id=9001 WHERE ref=?`, openA["sessionRef"])
	_, _ = db.Exec(`UPDATE sessions SET cloud_id=9002 WHERE ref=?`, openB["sessionRef"])

	exp := clk.NowMs() + 3600_000
	good := guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", SessionID: 9001, RoomID: 100, ExpiresAtMs: exp}
	with := func(mod func(*guestpass.Pass)) string {
		g := good
		mod(&g)
		return guestpass.Sign(secret, g)
	}
	lines := []cmdlog.Line{{SkuID: 801, Quantity: 1}}
	expectCode := func(name string, code int, pass string, room int64) {
		t.Helper()
		_, err := p.GuestPlace(pass, PlaceReq{RoomID: cmdlog.ID(room), Lines: lines})
		pe, ok := err.(*Error)
		if !ok || pe.Code != code {
			t.Fatalf("%s：期望 %d，实际 %v", name, code, err)
		}
	}
	expectCode("无凭证", 401, "", 100)
	expectCode("伪造签名（别的密钥）", 401, guestpass.Sign("forged-secret", good), 100)
	tampered := guestpass.Sign(secret, good)
	tampered = tampered[:len(tampered)-2] + "AA"
	expectCode("篡改签名", 401, tampered, 100)
	expectCode("乱码", 401, "not-a-pass", 100)
	expectCode("过期", 401, with(func(g *guestpass.Pass) { g.ExpiresAtMs = clk.NowMs() - 1 }), 100)
	expectCode("别的包房：凭证是 100 的，给 200 点单", 403, guestpass.Sign(secret, good), 200)
	expectCode("凭证会话不是该包房当前会话", 403, with(func(g *guestpass.Pass) { g.SessionID = 9002 }), 100)
	expectCode("凭证写的是别的包房（会话对不上）", 403, with(func(g *guestpass.Pass) { g.RoomID = 200 }), 0)
	expectCode("别的门店", 403, with(func(g *guestpass.Pass) { g.StoreID = "3" }), 100)
	expectCode("别的租户", 403, with(func(g *guestpass.Pass) { g.TenantID = "9" }), 100)
	expectCode("别的网关签发", 403, with(func(g *guestpass.Pass) { g.GatewayCode = "gw2" }), 100)

	out, err := p.GuestPlace(guestpass.Sign(secret, good), PlaceReq{RoomID: 100, Lines: lines, IdempotencyKey: "g-1"})
	if err != nil {
		t.Fatalf("自己包房当前会话的凭证通过：%v", err)
	}
	if b, _ := json.Marshal(out); !strings.Contains(string(b), `"GUEST"`) {
		t.Fatalf("渠道 GUEST：%s", b)
	}
	// 不带 roomId 时按凭证里的包房
	if _, err := p.GuestPlace(guestpass.Sign(secret, good), PlaceReq{Lines: lines}); err != nil {
		t.Fatalf("按凭证定位包房：%v", err)
	}
	var n int
	_ = db.QueryRow(`SELECT COUNT(*) FROM svc_orders WHERE session_ref=?`, openA["sessionRef"]).Scan(&n)
	if n != 2 {
		t.Fatalf("包房 100 记两张点单：%d", n)
	}
	_ = db.QueryRow(`SELECT COUNT(*) FROM svc_orders WHERE session_ref=?`, openB["sessionRef"]).Scan(&n)
	if n != 0 {
		t.Fatalf("包房 200 不受影响：%d", n)
	}

	// 结账后（会话结束）凭证失效
	if _, err := p.SettleCash(openA["sessionRef"].(string)); err != nil {
		t.Fatal(err)
	}
	expectCode("会话已结束", 409, guestpass.Sign(secret, good), 100)

	// 网关没配设备密钥：一律拒绝
	p.ops.GuestPass.DeviceSecret = ""
	expectCode("网关没配设备密钥", 401, guestpass.Sign(secret, good), 200)

}

// G2 包房级凭证（断网后开台、云端没有会话时云端签发，会话字段 LOCAL）：只认断网期间本地开台、云端还不知道的会话，
// 签发时间不早于开台时间 - RoomPassSkew；云端已有会话的房只认会话凭证。幂等键按 g:<云端会话|L>:<客户端键> 记
func TestGuestPlaceRoomPass(t *testing.T) {
	f := &fakeEdge{}
	srv := httptest.NewServer(http.HandlerFunc(f.handler))
	defer srv.Close()
	db, _ := store.Open(t.TempDir())
	defer db.Close()
	clk := clock.New()
	c := cloud.New(srv.URL, "1", "2", clk, time.Second)
	c.DeviceCode, c.EdgeSecret, c.Token = "gw", "e", "t"
	l := lease.New(c, time.Second, t.Logf)
	p := New(db, c, clk, l, relay.NewManager(db, nil),
		Options{AllowPlaceholder: true, Rooms: []Room{{ID: 100, RoomType: "KTV"}, {ID: 200, RoomType: "KTV"}}}, t.Logf)
	const secret = "device-secret-of-gw"
	p.SetOps(OpsOptions{TicketPrinter: "bar", GuestPass: GuestPassIdentity{TenantID: "1", StoreID: "2", DeviceCode: "gw",
		DeviceSecret: secret}}, map[string]printer.Driver{"bar": &memPrinter{}})
	p.SeedCatalog("service.menu", `[{"name":"酒水","items":[{"skuId":"801","productName":"啤酒","specName":"瓶","station":"BAR","price":1500,"soldOut":false}]}]`)
	c.SetNetUp(false)
	local, _ := p.Open(100, 2)  // 断网后本地开台
	mirror, _ := p.Open(200, 2) // 模拟云端已知的会话
	_, _ = db.Exec(`UPDATE sessions SET cloud_id=9002, offline=0 WHERE ref=?`, mirror["sessionRef"])
	var openedAt int64
	_ = db.QueryRow(`SELECT opened_at_ms FROM sessions WHERE ref=?`, local["sessionRef"]).Scan(&openedAt)

	roomPass := func(room, iat int64) string {
		return guestpass.Sign(secret, guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", RoomID: room,
			ExpiresAtMs: clk.NowMs() + 3600_000, Kind: guestpass.KindRoom, IssuedAtMs: iat})
	}
	lines := []cmdlog.Line{{SkuID: 801, Quantity: 1}}
	expect := func(name string, code int, pass string) {
		t.Helper()
		_, err := p.GuestPlace(pass, PlaceReq{Lines: lines})
		pe, ok := err.(*Error)
		if !ok || pe.Code != code {
			t.Fatalf("%s：期望 %d，实际 %v", name, code, err)
		}
	}
	expect("云端已有会话的房：包房级凭证被拒", 403, roomPass(200, openedAt))
	expect("签发早于开台 - 容差（旧凭证）被拒", 403, roomPass(100, openedAt-RoomPassSkew.Milliseconds()-1))
	if _, err := p.GuestPlace(roomPass(100, openedAt-RoomPassSkew.Milliseconds()+1000), PlaceReq{Lines: lines,
		IdempotencyKey: "c1"}); err != nil {
		t.Fatalf("容差内（顾客先扫码、随后开台）通过：%v", err)
	}
	if _, err := p.GuestPlace(roomPass(100, openedAt+5000), PlaceReq{Lines: lines, IdempotencyKey: "bad key!"}); err == nil {
		t.Fatal("幂等键字符不合法应拒绝")
	}
	var k string
	_ = db.QueryRow(`SELECT key FROM svc_orders WHERE session_ref=?`, local["sessionRef"]).Scan(&k)
	if k != "g:L:c1" {
		t.Fatalf("本地开台会话的顾客点单键 g:L:<客户端键>：%s", k)
	}
	// 会话凭证给云端已知会话下单：键与云端顾客点单一致 g:<会话>:<客户端键>（恢复重放时云端按它去重）
	sp := guestpass.Sign(secret, guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", SessionID: 9002, RoomID: 200,
		ExpiresAtMs: clk.NowMs() + 3600_000})
	if _, err := p.GuestPlace(sp, PlaceReq{Lines: lines, IdempotencyKey: "c2"}); err != nil {
		t.Fatal(err)
	}
	_ = db.QueryRow(`SELECT key FROM svc_orders WHERE session_ref=?`, mirror["sessionRef"]).Scan(&k)
	if k != "g:9002:c2" {
		t.Fatalf("云端会话的顾客点单键：%s", k)
	}
	// 结账后同一包房再次本地开台：之前签的包房级凭证（签发早于新开台 - 容差）失效
	if _, err := p.SettleCash(local["sessionRef"].(string)); err != nil {
		t.Fatal(err)
	}
	_, _ = p.Open(100, 2)
	_, _ = db.Exec(`UPDATE sessions SET opened_at_ms=opened_at_ms+? WHERE room_id=100 AND status='OPEN'`, RoomPassSkew.Milliseconds()+60_000)
	expect("旧包房级凭证不能用于后来的会话", 403, roomPass(100, openedAt))
	// 一个请求头带两张凭证（逗号分隔）：过时的会话凭证不通过时用包房级凭证
	var newOpened int64
	_ = db.QueryRow(`SELECT opened_at_ms FROM sessions WHERE room_id=100 AND status='OPEN'`).Scan(&newOpened)
	stale := guestpass.Sign(secret, guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", SessionID: 7777, RoomID: 100,
		ExpiresAtMs: clk.NowMs() + 3600_000})
	expect("只有过时的会话凭证", 403, stale)
	if _, err := p.GuestPlace(stale+","+roomPass(100, newOpened), PlaceReq{Lines: lines, IdempotencyKey: "c3"}); err != nil {
		t.Fatalf("会话凭证 + 包房级凭证：%v", err)
	}
}
