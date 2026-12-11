package devicechan

import (
	"context"
	"encoding/json"
	"io"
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
	"moozu/gateway/internal/printer"
	"moozu/gateway/internal/relay"
	"moozu/gateway/internal/store"
)

// fakeCloud 模拟云端设备通道：按队列返回轮询结果，记录上报与上行
type fakeCloud struct {
	mu      sync.Mutex
	polls   []map[string]any
	reports []map[string]any
	uplinks []map[string]any
	pollReq []map[string]any
}

func (f *fakeCloud) handler(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	body, _ := io.ReadAll(r.Body)
	var req map[string]any
	_ = json.Unmarshal(body, &req)
	data := map[string]any{}
	switch {
	case strings.HasSuffix(r.URL.Path, "/poll"):
		f.pollReq = append(f.pollReq, req)
		data = map[string]any{"serverTimeMs": 1_800_000_000_000, "shadows": []any{}, "events": []any{}}
		if len(f.polls) > 0 {
			data = f.polls[0]
			f.polls = f.polls[1:]
		}
	case strings.HasSuffix(r.URL.Path, "/report"):
		for _, it := range req["reports"].([]any) {
			f.reports = append(f.reports, it.(map[string]any))
		}
	case strings.HasSuffix(r.URL.Path, "/uplink"):
		for _, it := range req["events"].([]any) {
			f.uplinks = append(f.uplinks, it.(map[string]any))
		}
	}
	_ = json.NewEncoder(w).Encode(map[string]any{"code": 0, "data": data})
}

func setup(t *testing.T) (*fakeCloud, *Client, *cloud.Client, *relay.Sim, string) {
	f := &fakeCloud{}
	srv := httptest.NewServer(http.HandlerFunc(f.handler))
	t.Cleanup(srv.Close)
	db, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { db.Close() })
	clk := clock.New()
	c := cloud.New(srv.URL, "1", "2", clk, time.Second)
	c.DeviceCode, c.DeviceSecret = "gw", "s"
	var ch *Client
	rm := relay.NewManager(db, func(x relay.Change) { ch.EnqueueRelayChange(x) })
	sim := relay.NewSim(0)
	rm.Add("relay-b", 100, sim)
	ppath := filepath.Join(t.TempDir(), "p.bin")
	ch = New(db, c, clk, rm, map[string]printer.Driver{"printer-1": &printer.SimFile{Path: ppath}},
		Options{PollWait: 10 * time.Millisecond, FirmwareVersion: "1.0.0"}, t.Logf)
	return f, ch, c, sim, ppath
}

func shadow(code string, v int64, desired map[string]any) map[string]any {
	return map[string]any{"deviceCode": code, "version": v, "desired": desired}
}

func TestApplyDesiredReportsAppliedVersion(t *testing.T) {
	f, ch, _, sim, _ := setup(t)
	f.polls = append(f.polls, map[string]any{"serverTimeMs": 1_800_000_000_000,
		"shadows": []any{shadow("relay-b", 3, map[string]any{"power": true})}})
	if err := ch.Once(context.Background()); err != nil {
		t.Fatal(err)
	}
	if !sim.On() {
		t.Fatal("应合闸")
	}
	if len(f.reports) != 1 || f.reports[0]["appliedVersion"].(float64) != 3 || f.reports[0]["deviceCode"] != "relay-b" {
		t.Fatalf("应上报已应用版本：%v", f.reports)
	}
	if ch.Status()["known"].(map[string]int64)["relay-b"] != 3 {
		t.Fatal("记住已收到的版本")
	}
	// 下一次轮询带上已知版本和在线的下级
	_ = ch.Once(context.Background())
	last := f.pollReq[len(f.pollReq)-1]
	if last["known"].(map[string]any)["relay-b"].(float64) != 3 || len(last["childrenOnline"].([]any)) != 2 {
		t.Fatalf("轮询请求：%v", last)
	}
}

func TestLocalAuthoritySkipsCloudPower(t *testing.T) {
	f, ch, _, sim, _ := setup(t)
	ch.LocalAuthority = func() bool { return true }
	f.polls = append(f.polls, map[string]any{"shadows": []any{shadow("relay-b", 5, map[string]any{"power": true})}})
	_ = ch.Once(context.Background())
	if sim.On() || len(f.reports) != 0 {
		t.Fatal("有未重放的离线命令时不执行云端通电期望")
	}
	if _, ok := ch.Status()["known"].(map[string]int64)["relay-b"]; ok {
		t.Fatal("跳过的版本不记为已知（之后还会再收到）")
	}
}

func TestOfflineBufferAndPrinterEventsIdempotent(t *testing.T) {
	f, ch, c, _, ppath := setup(t)
	c.SetNetUp(false)
	ch.EnqueueRelayChange(relay.Change{DeviceCode: "relay-b", Power: false, ChangedAtMs: 1234})
	if err := ch.Once(context.Background()); err != cloud.ErrOffline {
		t.Fatalf("断网：%v", err)
	}
	if ch.Status()["bufferedReports"].(int) != 1 {
		t.Fatal("断网时上报留在本地")
	}
	c.SetNetUp(true)
	ev := map[string]any{"deviceCode": "printer-1", "msgId": "m1", "type": "printer.print",
		"payload": map[string]any{"title": "结账单", "lines": []string{"房费 60.00"}}}
	f.polls = append(f.polls, map[string]any{"events": []any{ev}}, map[string]any{"events": []any{ev}})
	_ = ch.Once(context.Background())
	_ = ch.Once(context.Background())
	if len(f.reports) != 1 || f.reports[0]["changedAtMs"].(float64) != 1234 {
		t.Fatalf("恢复后补报，保留离线时的变化时间：%v", f.reports)
	}
	b, _ := os.ReadFile(ppath)
	if strings.Count(string(b), "#m1") != 1 {
		t.Fatal("同一消息 ID 只打印一次")
	}
	if len(f.uplinks) != 1 || f.uplinks[0]["type"] != "printer.done" {
		t.Fatalf("打印完成上行：%v", f.uplinks)
	}
}

func TestFirmwareSimulatedUpgrade(t *testing.T) {
	f, ch, _, _, _ := setup(t)
	f.polls = append(f.polls, map[string]any{"shadows": []any{shadow("gw", 2,
		map[string]any{"firmware": map[string]any{"version": "1.1.0", "url": "u", "sha256": "x"}})}})
	_ = ch.Once(context.Background())
	if len(f.reports) != 1 || f.reports[0]["reported"].(map[string]any)["firmwareVersion"] != "1.1.0" {
		t.Fatalf("升级后上报新版本：%v", f.reports)
	}
}

// G2：轮询带上网关店内访问地址（云端存最新值，顾客扫包房码时下发）；没有地址时带空串（云端清空旧值）
func TestPollReportsGuestBaseURL(t *testing.T) {
	f, ch, _, _, _ := setup(t)
	if err := ch.Once(context.Background()); err != nil {
		t.Fatal(err)
	}
	ch.opts.GuestBaseURL = "http://192.168.1.2:8090"
	if err := ch.Once(context.Background()); err != nil {
		t.Fatal(err)
	}
	f.mu.Lock()
	defer f.mu.Unlock()
	if v, ok := f.pollReq[0]["guestBaseUrl"]; !ok || v != "" {
		t.Fatalf("没有地址时带空串：%v", f.pollReq[0])
	}
	if got := f.pollReq[1]["guestBaseUrl"]; got != "http://192.168.1.2:8090" {
		t.Fatalf("轮询应带店内访问地址：%v", f.pollReq[1])
	}
}

// G3：云端出品单事件 svc.ticket（发给网关自身）交给点单模块按点单键 + 档口去重打印；同一消息 ID 只处理一次
func TestSvcTicketEventDispatched(t *testing.T) {
	f, ch, _, _, _ := setup(t)
	var got []string
	ch.SvcTicket = func(payload json.RawMessage) (string, error) {
		var v struct {
			OrderKey string `json:"orderKey"`
			Station  string `json:"station"`
		}
		_ = json.Unmarshal(payload, &v)
		got = append(got, v.OrderKey+"|"+v.Station)
		return "DUPLICATE", nil
	}
	ev := map[string]any{"deviceCode": "gw", "msgId": "svct-1", "type": "svc.ticket",
		"payload": map[string]any{"orderKey": "g:9001:k1", "station": "BAR", "lines": []string{"啤酒 × 1"}}}
	f.polls = append(f.polls, map[string]any{"events": []any{ev}}, map[string]any{"events": []any{ev}})
	_ = ch.Once(context.Background())
	_ = ch.Once(context.Background())
	if strings.Join(got, ",") != "g:9001:k1|BAR" {
		t.Fatalf("出品单事件交给点单模块一次：%v", got)
	}
	if len(f.uplinks) != 1 || f.uplinks[0]["type"] != "svc.ticket.done" || f.uplinks[0]["msgId"] != "done-svct-1" ||
		f.uplinks[0]["payload"].(map[string]any)["status"] != "DUPLICATE" {
		t.Fatalf("处理结果回报云端（svc.ticket.done）：%v", f.uplinks)
	}
}
