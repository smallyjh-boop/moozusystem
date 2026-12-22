package app

import (
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"moozu/gateway/internal/config"
	"moozu/gateway/internal/guestpass"
)

func TestGuestBaseURLDetection(t *testing.T) {
	addrs := func(ips ...string) func() ([]net.Addr, error) {
		return func() ([]net.Addr, error) {
			var out []net.Addr
			for _, s := range ips {
				_, n, _ := net.ParseCIDR(s)
				ip, _, _ := net.ParseCIDR(s)
				out = append(out, &net.IPNet{IP: ip, Mask: n.Mask})
			}
			return out, nil
		}
	}
	cases := []struct {
		name, configured, listen string
		addrs                    func() ([]net.Addr, error)
		want                     string
	}{
		{"配置优先（去掉末尾 /）", "http://192.168.8.8:9000/", "127.0.0.1:8090", nil, "http://192.168.8.8:9000"},
		{"配置不是 http(s) 地址：不用", "ftp://x", "0.0.0.0:8090", addrs("192.168.1.2/24"), ""},
		{"监听全部地址：取私网网卡，跳过回环 / 公网 / IPv6", "", "0.0.0.0:8090",
			addrs("127.0.0.1/8", "203.0.113.5/24", "fe80::1/64", "10.1.2.3/8", "192.168.1.2/24"), "http://10.1.2.3:8090"},
		{"监听 :端口 同上", "", ":8091", addrs("172.20.0.9/16"), "http://172.20.0.9:8091"},
		{"172.32 不是私网", "", ":8090", addrs("172.32.0.1/16"), ""},
		{"192.0.2.x（文档网段）不是私网", "", ":8090", addrs("192.0.2.2/24"), ""},
		{"监听具体私网地址", "", "192.168.0.10:8090", addrs("10.0.0.1/8"), "http://192.168.0.10:8090"},
		{"监听回环：顾客手机访问不到", "", "127.0.0.1:8090", addrs("192.168.1.2/24"), ""},
		{"监听公网地址", "", "203.0.113.5:8090", nil, ""},
		{"没有私网网卡", "", "0.0.0.0:8090", addrs("127.0.0.1/8"), ""},
	}
	for _, c := range cases {
		if got := GuestBaseURL(c.configured, c.listen, c.addrs); got != c.want {
			t.Fatalf("%s：得到 %q，期望 %q", c.name, got, c.want)
		}
	}
}

// 店内点单页免口令、菜单接口需凭证、带包房级凭证下单成功、桌贴码换凭证、桌贴码清单需口令
func TestGuestPageAndOrderOverHTTP(t *testing.T) {
	cloudSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(`{"code":0,"data":{}}`))
	}))
	defer cloudSrv.Close()
	const token = "0123456789abcdef-local"
	cfg := &config.Config{
		Cloud: config.Cloud{BaseURL: cloudSrv.URL, TenantID: "1", StoreID: "2", Token: "t", DeviceCode: "gw",
			DeviceSecret: "dev-secret", EdgeSharedSecret: "e"},
		Lease:   config.Lease{Enabled: true},
		Pricing: config.Pricing{AllowPlaceholder: true}, Rooms: []config.Room{{ID: 100, RoomType: "KTV"}, {ID: 200, RoomType: "KTV"}},
		DataDir:       filepath.Join(t.TempDir(), "d"),
		Listen:        "0.0.0.0:8090",
		LocalAPIToken: token,
		Ops:           config.Ops{GuestBaseURL: "http://192.168.1.2:8090"},
	}
	cfg.ApplyDefaults()
	a, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer a.db.Close()
	a.cloud.SetNetUp(false)
	a.pos.SeedCatalog("service.menu", `[{"name":"酒水","items":[{"skuId":"801","productName":"啤酒","specName":"瓶","station":"BAR","price":1500,"soldOut":false}]}]`)
	open, err := a.pos.Open(100, 2)
	if err != nil {
		t.Fatal(err)
	}
	h := a.LocalHandler()
	do := func(method, path, pass, auth, body string) (int, map[string]any, string) {
		req := httptest.NewRequest(method, path, strings.NewReader(body))
		if pass != "" {
			req.Header.Set(GuestPassHeader, pass)
		}
		if auth != "" {
			req.Header.Set("Authorization", "Bearer "+auth)
		}
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		var m map[string]any
		_ = json.Unmarshal(rec.Body.Bytes(), &m)
		return rec.Code, m, rec.Body.String()
	}

	code, _, page := do("GET", "/guest/", "", "", "")
	if code != 200 || !strings.Contains(page, "店内点单") || !strings.Contains(page, "X-Guest-Pass") {
		t.Fatalf("店内点单页免口令可访问：%d", code)
	}
	if code, _, _ := do("GET", "/guest", "", "", ""); code != 302 {
		t.Fatalf("/guest 跳转到 /guest/：%d", code)
	}
	if _, m, _ := do("GET", "/local/guest/menu", "", "", ""); m["code"].(float64) != 401 {
		t.Fatalf("菜单接口无凭证 401：%v", m)
	}
	if _, m, _ := do("GET", "/local/guest/menu", "forged.pass", "", ""); m["code"].(float64) != 401 {
		t.Fatalf("菜单接口伪造凭证 401：%v", m)
	}
	now := a.clock.NowMs()
	room := guestpass.Sign("dev-secret", guestpass.Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", RoomID: 100,
		ExpiresAtMs: now + 3600_000, Kind: guestpass.KindRoom, IssuedAtMs: now})
	_, m, raw := do("GET", "/local/guest/menu", room, "", "")
	if m["code"].(float64) != 0 || !strings.Contains(raw, "啤酒") {
		t.Fatalf("凭证读菜单：%s", raw)
	}
	_, m, raw = do("POST", "/local/guest/order", room, "",
		`{"roomId":"100","lines":[{"skuId":"801","quantity":2}],"idempotencyKey":"k-1"}`)
	if m["code"].(float64) != 0 || !strings.Contains(raw, `"g:L:k-1"`) {
		t.Fatalf("包房级凭证下单（断网后开台）：%s", raw)
	}
	_, m, raw = do("POST", "/local/guest/order", room, "",
		`{"roomId":"100","lines":[{"skuId":"801","quantity":2}],"idempotencyKey":"k-1"}`)
	if !strings.Contains(raw, "DUPLICATE") {
		t.Fatalf("同一幂等键不重复下单：%s", raw)
	}
	_, _, raw = do("GET", "/local/guest/orders", room, "", "")
	if strings.Count(raw, `"key":"g:L:k-1"`) != 1 {
		t.Fatalf("本房已点一张：%s", raw)
	}
	// 桌贴码：错误密钥 401；正确密钥换店内码凭证 → 下单
	if _, m, _ := do("POST", "/local/guest/pass", "", "", `{"roomId":"100","k":"bad"}`); m["code"].(float64) != 401 {
		t.Fatalf("桌贴码密钥错：%v", m)
	}
	_, m, raw = do("POST", "/local/guest/pass", "", "", `{"roomId":"100","k":"`+guestpass.StickerKey("dev-secret", 100)+`"}`)
	if m["code"].(float64) != 0 {
		t.Fatalf("桌贴码换凭证：%s", raw)
	}
	sticker := m["data"].(map[string]any)["pass"].(string)
	_, m, raw = do("POST", "/local/guest/order", sticker, "", `{"lines":[{"skuId":"801","quantity":1}],"idempotencyKey":"k-2"}`)
	if m["code"].(float64) != 0 {
		t.Fatalf("店内码凭证下单：%s", raw)
	}
	// 桌贴码换凭证：没开台的房 409
	_, m, _ = do("POST", "/local/guest/pass", "", "", `{"roomId":"200","k":"`+guestpass.StickerKey("dev-secret", 200)+`"}`)
	if m["code"].(float64) != 409 {
		t.Fatalf("没开台的房不签：%v", m)
	}
	// 桌贴码清单需要本地口令
	if code, _, _ := do("GET", "/local/guest/stickers", "", "", ""); code != 401 {
		t.Fatalf("桌贴码清单需口令：%d", code)
	}
	_, m, raw = do("GET", "/local/guest/stickers", "", token, "")
	if m["code"].(float64) != 0 || !strings.Contains(raw, `http://192.168.1.2:8090/guest/#room=100\u0026k=`) {
		t.Fatalf("桌贴码清单：%s", raw)
	}
	// G3 顾客断网呼叫：免本地口令、凭证、同房同类型合并；员工经网关（与云端同路径）看到未完成的呼叫并完成
	if _, m, _ := do("POST", "/local/guest/call", "", "", `{"callType":"WATER"}`); m["code"].(float64) != 401 {
		t.Fatalf("呼叫无凭证 401：%v", m)
	}
	_, m, raw = do("POST", "/local/guest/call", room, "", `{"roomId":"200","callType":"WATER"}`)
	if m["code"].(float64) != 403 {
		t.Fatalf("呼叫别的包房 403：%s", raw)
	}
	_, m, raw = do("POST", "/local/guest/call", sticker, "", `{"callType":"WATER","note":"热水"}`)
	if m["code"].(float64) != 0 || !strings.Contains(raw, `"OFFLINE"`) {
		t.Fatalf("店内码凭证呼叫：%s", raw)
	}
	callRef := m["data"].(map[string]any)["ref"].(string)
	_, m, raw = do("POST", "/local/guest/call", room, "", `{"callType":"WATER"}`)
	if !strings.Contains(raw, `"DUPLICATE"`) || m["data"].(map[string]any)["ref"] != callRef {
		t.Fatalf("同房同类型合并：%s", raw)
	}
	if code, _, _ := do("GET", "/admin-api/service/call/active", "", token, ""); code != 200 {
		t.Fatalf("收银台凭本地口令看呼叫列表：%d", code)
	}
	_, m, raw = do("GET", "/admin-api/service/call/active", "", token, "")
	if list, _ := m["data"].([]any); len(list) != 1 || !strings.Contains(raw, `"GUEST"`) || !strings.Contains(raw, `"热水"`) {
		t.Fatalf("断网时员工经网关看到顾客呼叫：%s", raw)
	}
	_, m, raw = do("POST", "/admin-api/service/call/done?id="+callRef, "", token, "")
	if m["code"].(float64) != 0 || !strings.Contains(raw, `"DONE"`) {
		t.Fatalf("员工完成：%s", raw)
	}
	// 结账后凭证失效
	if _, err := a.pos.SettleCash(open["sessionRef"].(string)); err != nil {
		t.Fatal(err)
	}
	if _, m, _ := do("POST", "/local/guest/order", sticker, "", `{"lines":[{"skuId":"801","quantity":1}]}`); m["code"].(float64) != 409 {
		t.Fatalf("结账后店内码凭证失效：%v", m)
	}
}
