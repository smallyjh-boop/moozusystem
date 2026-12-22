package lease

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/cloud"
)

// 真断网时心跳要等到超时：期间读租约状态（每次记账都读）不能被卡住
func TestStateReadableWhileHeartbeatHangs(t *testing.T) {
	hang := make(chan struct{})
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasSuffix(r.URL.Path, "/renew") {
			<-hang
			return
		}
		_, _ = w.Write([]byte(`{"code":0,"data":{"holder":"GATEWAY","token":5,"ttlMs":30000,"serverTimeMs":1700000000000}}`))
	}))
	defer srv.Close()
	defer close(hang)
	c := cloud.New(srv.URL, "1", "2", clock.New(), 1500*time.Millisecond)
	m := New(c, time.Second, func(string, ...any) {})
	m.Tick()
	if !m.Have() || m.Token() != "5" {
		t.Fatal("应取得租约")
	}
	done := make(chan struct{})
	go func() { m.Tick(); close(done) }()
	time.Sleep(100 * time.Millisecond)
	start := time.Now()
	have, token, valid := m.Snapshot()
	if time.Since(start) > 200*time.Millisecond || !have || token != 5 || !valid {
		t.Fatalf("心跳卡住时读状态被阻塞 %v", time.Since(start))
	}
	<-done
	if !m.Have() || c.Reachable() {
		t.Fatal("心跳超时：仍持有租约，网络判为中断")
	}
}
