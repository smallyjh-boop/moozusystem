package pos

import (
	"encoding/json"
	"io"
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
	"moozu/gateway/internal/relay"
	"moozu/gateway/internal/store"
)

// fakeEdge 模拟云端租约与离线上传
type fakeEdge struct {
	mu       sync.Mutex
	epoch    int64
	uploads  [][]cmdlog.Command
	released bool
}

func (f *fakeEdge) handler(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	body, _ := io.ReadAll(r.Body)
	var data any
	switch {
	case strings.HasSuffix(r.URL.Path, "/edge/lease/acquire"):
		f.epoch++
		data = map[string]any{"holder": "GATEWAY", "token": f.epoch, "ttlMs": 30000, "serverTimeMs": time.Now().UnixMilli()}
	case strings.HasSuffix(r.URL.Path, "/edge/lease/release"):
		f.released = true
		f.epoch++
		data = map[string]any{"holder": "CLOUD", "token": f.epoch}
	case strings.HasSuffix(r.URL.Path, "/edge/sync/upload"):
		var req struct {
			Commands []cmdlog.Command `json:"commands"`
		}
		_ = json.Unmarshal(body, &req)
		f.uploads = append(f.uploads, req.Commands)
		var results []map[string]any
		for i, c := range req.Commands {
			results = append(results, map[string]any{"seq": c.Seq, "type": c.Type, "idempotencyKey": c.IdempotencyKey,
				"status": "OK", "cloudId": 1000 + i})
		}
		data = map[string]any{"results": results}
	}
	_ = json.NewEncoder(w).Encode(map[string]any{"code": 0, "data": data})
}

func TestOfflineSettleCutsPowerAndReplays(t *testing.T) {
	f := &fakeEdge{}
	srv := httptest.NewServer(http.HandlerFunc(f.handler))
	defer srv.Close()
	db, _ := store.Open(t.TempDir())
	defer db.Close()
	clk := clock.New()
	c := cloud.New(srv.URL, "1", "2", clk, time.Second)
	c.DeviceCode, c.EdgeSecret, c.Token = "gw", "e", "t"
	l := lease.New(c, time.Second, t.Logf)
	var changes []relay.Change
	rm := relay.NewManager(db, func(ch relay.Change) { changes = append(changes, ch) })
	sim := relay.NewSim(0)
	rm.Add("relay-b", 100, sim)
	p := New(db, c, clk, l, rm, Options{AllowPlaceholder: true, Rooms: []Room{{ID: 100, RoomType: "KTV"}}, DefaultPerHour: 6000}, t.Logf)

	c.SetNetUp(false) // 一开机就断网
	open, err := p.Open(100, 2)
	if err != nil || open["mode"] != "OFFLINE" {
		t.Fatalf("离线开台：%v %v", open, err)
	}
	if !sim.On() {
		t.Fatal("开台本地合闸")
	}
	if _, err := p.Open(100, 1); err == nil {
		t.Fatal("本地占用的包房不能再开")
	}
	if _, err := p.AddItem(open["sessionRef"].(string), "DISCOUNT", "折扣", 1, -100); err == nil {
		t.Fatal("白名单外的加单被拒")
	}
	_, _ = p.AddItem(open["sessionRef"].(string), "PRODUCT", "啤酒", 2, 1500)
	out, err := p.SettleCash(open["sessionRef"].(string))
	if err != nil || out["status"] != "CLOSED" || out["settleMode"] != "OFFLINE" || out["amountDue"].(int64) != 3000 {
		t.Fatalf("离线现金结账：%v %v", out, err)
	}
	if sim.On() || len(changes) != 2 || changes[1].Power {
		t.Fatalf("结清本地分闸：%v", changes)
	}
	if p.PendingCount() != 4 {
		t.Fatalf("4 条离线命令待重放：%d", p.PendingCount())
	}
	if p.Sync() {
		t.Fatal("断网时不重放")
	}
	c.SetNetUp(true)
	if !p.Sync() {
		t.Fatal("恢复后重放")
	}
	if p.PendingCount() != 0 || len(f.uploads) != 1 || len(f.uploads[0]) != 4 || !f.released {
		t.Fatalf("按序重放 4 条后交还租约：%d %v %v", p.PendingCount(), f.uploads, f.released)
	}
	for i, cmd := range f.uploads[0] {
		if cmd.Seq != int64(i+1) || !cmd.Offline {
			t.Fatalf("序号连续、标记离线：%v", cmd)
		}
	}
	st := p.Status()
	if !st["hashChainOk"].(bool) || st["hashChainLength"].(int) != 4 {
		t.Fatalf("哈希链：%v", st)
	}
}

func TestOfflineWithoutLeaseRefused(t *testing.T) {
	db, _ := store.Open(t.TempDir())
	defer db.Close()
	clk := clock.New()
	c := cloud.New("http://127.0.0.1:1", "1", "2", clk, time.Second)
	c.SetNetUp(false)
	p := New(db, c, clk, nil, relay.NewManager(db, nil), Options{AllowPlaceholder: true, Rooms: []Room{{ID: 1, RoomType: "KTV"}}}, t.Logf)
	if _, err := p.Open(1, 1); err == nil || !strings.Contains(err.Error(), "租约") {
		t.Fatalf("未启用租约不能离线营业：%v", err)
	}
}
