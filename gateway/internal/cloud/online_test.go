package cloud

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"moozu/gateway/internal/clock"
)

// 真断网（不是演练开关）：一次失败后立即按断网处理，任何一次成功即恢复；代理的 502 页面、认证页也算断网
func TestOnlineTracksRealReachability(t *testing.T) {
	var m atomic.Value
	m.Store("ok")
	set := func(s string) { m.Store(s) }
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch m.Load() {
		case "ok":
			_, _ = w.Write([]byte(`{"code":0,"data":1}`))
		case "biz":
			_, _ = w.Write([]byte(`{"code":403,"msg":"no"}`))
		case "502":
			w.WriteHeader(502)
			_, _ = w.Write([]byte(`<html>Bad Gateway</html>`))
		case "slow":
			time.Sleep(200 * time.Millisecond)
		}
	}))
	defer srv.Close()
	c := New(srv.URL, "1", "2", clock.New(), 50*time.Millisecond)
	call := func() error { _, _, err := c.Call("GET", "/x", false, "", nil); return err }
	if !c.Online() || call() != nil || !c.Online() {
		t.Fatal("正常时在线")
	}
	for _, want := range []string{"502", "slow"} {
		set(want)
		if err := call(); !errors.Is(err, ErrOffline) || c.Online() || !c.NetUp() {
			t.Fatalf("%s 应判为断网：%v online=%v", want, err, c.Online())
		}
		set("ok")
		if call() != nil || !c.Online() {
			t.Fatal("成功一次即恢复")
		}
	}
	set("biz")
	if err := call(); Code(err) != 403 || !c.Online() {
		t.Fatalf("业务错误不是断网：%v", err)
	}
	// 断网前发出的长请求在恢复之后才超时：不把状态改回断网
	started := int64(0)
	_ = c.offline(started)
	if !c.Online() {
		t.Fatal("过时的失败不算")
	}
}
