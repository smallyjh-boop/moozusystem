package app

import (
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"

	"moozu/gateway/internal/config"
)

// 店内 Wi-Fi 上的人不带令牌 / 带伪造令牌，不能借网关的店长令牌操作，也不能在断网时操作
func TestStaffPathsRejectAnonymousOnLan(t *testing.T) {
	var asManager int
	cloudSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Header.Get("Authorization") {
		case "Bearer manager-token":
			if strings.HasPrefix(r.URL.Path, "/admin-api/clock/") || strings.HasPrefix(r.URL.Path, "/admin-api/service/") {
				asManager++
			}
			_, _ = w.Write([]byte(`{"code":0,"data":{}}`))
		case "Bearer staff-ok":
			_, _ = w.Write([]byte(`{"code":0,"data":{}}`))
		default:
			_, _ = w.Write([]byte(`{"code":401,"msg":"账号未登录"}`))
		}
	}))
	defer cloudSrv.Close()
	cfg := &config.Config{
		Cloud: config.Cloud{BaseURL: cloudSrv.URL, TenantID: "1", StoreID: "2", Token: "manager-token", DeviceCode: "gw",
			DeviceSecret: "dev-secret", EdgeSharedSecret: "e"},
		Lease: config.Lease{Enabled: true}, Rooms: []config.Room{{ID: 100, RoomType: "KTV"}},
		DataDir: filepath.Join(t.TempDir(), "d"), Listen: "0.0.0.0:8090", LocalAPIToken: "0123456789abcdef-local",
	}
	cfg.ApplyDefaults()
	a, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer a.db.Close()
	h := a.LocalHandler()
	do := func(method, path, auth string) (int, string) {
		req := httptest.NewRequest(method, path, strings.NewReader(`{}`))
		if auth != "" {
			req.Header.Set("Authorization", "Bearer "+auth)
		}
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		return rec.Code, rec.Body.String()
	}
	denied := func(when, method, path, auth string) {
		t.Helper()
		if code, body := do(method, path, auth); code != 401 {
			t.Errorf("%s %s 令牌=%q 应 401，得到 %d %s", when, path, auth, code, body)
		}
	}
	staff := [][2]string{{"GET", "/admin-api/clock/board"}, {"GET", "/admin-api/service/call/active"},
		{"POST", "/admin-api/clock/order/start?orderId=9"}, {"POST", "/admin-api/service/call/done?id=9"},
		{"POST", "/admin-api/service/order/place"}, {"POST", "/admin-api/clock/order/dispatch"}}
	for _, p := range staff {
		denied("在线", p[0], p[1], "")
		denied("在线", p[0], p[1], "forged")
	}
	denied("在线技师接口", "GET", "/admin-api/clock/tech/my", "")
	if asManager != 0 {
		t.Errorf("匿名请求被网关用店长令牌转发了 %d 次", asManager)
	}
	// 真员工：在线校验通过；断网后仍认，伪造的仍拒
	if code, body := do("GET", "/admin-api/clock/board", "staff-ok"); code != 200 {
		t.Fatalf("在线真员工应放行：%d %s", code, body)
	}
	a.cloud.SetNetUp(false)
	if code, body := do("GET", "/admin-api/service/call/active", "staff-ok"); code != 200 {
		t.Fatalf("断网后在线验过的员工应放行：%d %s", code, body)
	}
	for _, p := range staff {
		denied("断网", p[0], p[1], "")
		denied("断网", p[0], p[1], "forged")
	}
	// 收银台持本地口令：放行
	if code, body := do("GET", "/admin-api/service/call/active", "0123456789abcdef-local"); code != 200 {
		t.Fatalf("本地口令应放行：%d %s", code, body)
	}
}
