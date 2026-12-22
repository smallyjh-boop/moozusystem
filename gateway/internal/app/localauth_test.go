package app

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"moozu/gateway/internal/config"
)

func okHandler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(200) })
}

func call(h http.Handler, method, path, auth string) int {
	req := httptest.NewRequest(method, path, strings.NewReader("{}"))
	if auth != "" {
		req.Header.Set("Authorization", auth)
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec.Code
}

func TestLocalAPIRequiresTokenWhenConfigured(t *testing.T) {
	h := guardLocalAPI(&config.Config{Listen: "0.0.0.0:8090", LocalAPIToken: "0123456789abcdef-token"}, func(tok string) bool { return tok == "staff-login-token" }, okHandler())
	if c := call(h, "POST", "/pos/settle-cash", ""); c != 401 {
		t.Fatalf("无口令应 401，得到 %d", c)
	}
	if c := call(h, "POST", "/pos/settle-cash", "Bearer wrong"); c != 401 {
		t.Fatalf("错口令应 401，得到 %d", c)
	}
	if c := call(h, "POST", "/pos/settle-cash", "Bearer 0123456789abcdef-token"); c != 200 {
		t.Fatalf("正确口令应放行，得到 %d", c)
	}
	if c := call(h, "POST", "/debug/network", "Bearer 0123456789abcdef-token"); c != 404 {
		t.Fatalf("非本机监听且未开 debugApi：演练接口应 404，得到 %d", c)
	}
}

func TestLocalAPILoopbackWithoutTokenKeepsDrillWorking(t *testing.T) {
	h := guardLocalAPI(&config.Config{Listen: "127.0.0.1:18090"}, func(tok string) bool { return tok == "staff-login-token" }, okHandler())
	if c := call(h, "POST", "/pos/open", ""); c != 200 {
		t.Fatalf("本机监听无口令应放行，得到 %d", c)
	}
	if c := call(h, "POST", "/debug/network", ""); c != 200 {
		t.Fatalf("本机监听演练接口应开放，得到 %d", c)
	}
}

func TestConfigRejectsLanListenWithoutToken(t *testing.T) {
	for listen, want := range map[string]bool{"127.0.0.1:8090": true, "localhost:1": true, "[::1]:8090": true,
		"0.0.0.0:8090": false, ":8090": false, "192.168.1.10:8090": false} {
		if got := config.ListenIsLoopback(listen); got != want {
			t.Fatalf("ListenIsLoopback(%q)=%v", listen, got)
		}
	}
}

func TestStaffAndGuestPathsCarryOwnIdentity(t *testing.T) {
	h := withCORS(guardLocalAPI(&config.Config{Listen: "0.0.0.0:8090", LocalAPIToken: "0123456789abcdef-token"}, func(tok string) bool { return tok == "staff-login-token" }, okHandler()))
	for _, p := range []string{"/admin-api/clock/tech/my", "/local/clock/confirm", "/local/guest/order"} {
		if c := call(h, "POST", p, "Bearer staff-login-token"); c != 200 {
			t.Fatalf("%s 自带身份，不应要求本地口令，得到 %d", p, c)
		}
	}
	if c := call(h, "POST", "/admin-api/clock/order/dispatch", "Bearer staff-login-token"); c != 200 {
		t.Fatalf("云端认可的员工令牌应放行，得到 %d", c)
	}
	for _, p := range []string{"/local/clock/orders", "/local/ops/sync", "/status"} {
		if c := call(h, "GET", p, ""); c != 401 {
			t.Fatalf("%s 应要求本地口令，得到 %d", p, c)
		}
	}
	if c := call(h, "OPTIONS", "/pos/open", ""); c != 204 {
		t.Fatalf("跨源预检应在口令检查前放行，得到 %d", c)
	}
}
