package e2e

import (
	"context"
	"encoding/json"
	"sync"

	"fmt"
	mqtt "github.com/eclipse/paho.mqtt.golang"
	"github.com/nats-io/nats.go"
	"net"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"realtime-poc/internal/auth"
	"realtime-poc/internal/broker"
	"realtime-poc/internal/cloud"
	"realtime-poc/internal/device"
	"realtime-poc/internal/gateway"
	"realtime-poc/internal/proto"
	"realtime-poc/internal/wsclient"
)

func freePort(t *testing.T) int {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().(*net.TCPAddr).Port
}

type env struct {
	mqttURL string
	cloud   *cloud.Service
	gw      *gateway.Gateway
	wsURL   string
}

func setup(t *testing.T, ring int) *env {
	t.Helper()
	np, mp := freePort(t), freePort(t)
	s, err := broker.Start(broker.Config{Host: "127.0.0.1", NATSPort: np, MQTTPort: mp, StoreDir: t.TempDir(), AckWait: 5 * time.Second})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Shutdown)
	e := &env{mqttURL: fmt.Sprintf("tcp://127.0.0.1:%d", mp)}
	e.cloud, err = cloud.New(cloud.Config{NATSURL: s.ClientURL(), MQTTURL: e.mqttURL, PubConns: 2, ResendAfter: time.Second, ReconcileInt: 300 * time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(e.cloud.Close)
	e.gw, err = gateway.New(gateway.Config{NATSURL: s.ClientURL(), RingSize: ring})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(e.gw.Close)
	srv := httptest.NewServer(e.gw.Handler())
	t.Cleanup(srv.Close)
	e.wsURL = "ws" + strings.TrimPrefix(srv.URL, "http") + "/ws"
	return e
}

func (e *env) client(t *testing.T, ctx context.Context, role, store, room string) *wsclient.Client {
	c := &wsclient.Client{URL: e.wsURL, Token: auth.Issue(role, store, room, time.Hour), Store: store, Strict: role == auth.RoleStaff}
	go c.Run(ctx)
	waitFor(t, 5*time.Second, "client connect", func() bool { return c.Snapshots.Load() > 0 })
	return c
}

func (e *env) device(t *testing.T, store, room string, drop int) *device.Device {
	d := device.New(device.Config{MQTTURL: e.mqttURL, Store: store, Room: room, DropFirstDesired: drop, KeepAlive: 5 * time.Second, PingTimeout: time.Second})
	if tk := d.Start(); !tk.WaitTimeout(10*time.Second) || tk.Error() != nil {
		t.Fatalf("device connect: %v", tk.Error())
	}
	<-d.Connected
	t.Cleanup(d.Stop)
	return d
}

func waitFor(t *testing.T, d time.Duration, what string, f func() bool) {
	t.Helper()
	dl := time.Now().Add(d)
	for time.Now().Before(dl) {
		if f() {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("timeout waiting for %s", what)
}

var idn atomic.Int64

func cmd(kind, store, room string) proto.Cmd {
	return proto.Cmd{ID: fmt.Sprintf("c%d", idn.Add(1)), Kind: kind, Store: store, Room: room, TS: time.Now().UnixNano()}
}

// 开台 → 设备通电并上报 → 员工端看到 open；顾客点歌 → 播放盒入队 → 镜像回推到本包房顾客；
// 顾客只能看到/操作自己包房。
func TestOpenRoomSongAndIsolation(t *testing.T) {
	e := setup(t, 256)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	d1 := e.device(t, "s1", "r01", 0)
	e.device(t, "s1", "r02", 0)
	staff := e.client(t, ctx, auth.RoleStaff, "s1", "")
	c1 := e.client(t, ctx, auth.RoleCustomer, "s1", "r01")
	var c2SawR01 atomic.Int64
	c2 := &wsclient.Client{URL: e.wsURL, Token: auth.Issue(auth.RoleCustomer, "s1", "r02", time.Hour), Store: "s1",
		OnDelta: func(d *proto.Delta, _ time.Time) {
			if d.Room == "r01" {
				c2SawR01.Add(1)
			}
		}}
	go c2.Run(ctx)
	waitFor(t, 5*time.Second, "c2", func() bool { return c2.Snapshots.Load() > 0 })

	if err := staff.Send(cmd("open_room", "s1", "r01")); err != nil {
		t.Fatal(err)
	}
	waitFor(t, 5*time.Second, "room open", func() bool {
		r := staff.Rooms()["r01"]
		return r.Status == "open" && r.Power
	})
	if st, _ := d1.State(); !st.Power {
		t.Fatal("device not powered")
	}
	sc := cmd("song", "s1", "r01")
	sc.Song = &proto.Song{ID: "song-1", Title: "后来"}
	c1.Send(sc)
	waitFor(t, 5*time.Second, "queue mirrored to customer", func() bool {
		r := c1.Rooms()["r01"]
		return len(r.Queue) == 1 && r.Queue[0].ID == "song-1"
	})
	if q := d1.Queue(); len(q) != 1 {
		t.Fatalf("box queue = %v", q)
	}
	// 隔离：c2 看不到 r01 的任何增量，也不在快照中
	if _, ok := c2.Rooms()["r01"]; ok || c2SawR01.Load() > 0 {
		t.Fatal("customer r02 saw r01 data")
	}
	// 越权操作
	before := c2.Errs.Load()
	bad := cmd("song", "s1", "r01")
	bad.Song = &proto.Song{ID: "x"}
	c2.Send(bad)
	c2.Send(cmd("open_room", "s1", "r02"))
	waitFor(t, 3*time.Second, "denied errors", func() bool { return c2.Errs.Load() >= before+2 })
	// 顾客令牌订阅别的门店 → 拒绝
	c3 := &wsclient.Client{URL: e.wsURL, Token: auth.Issue(auth.RoleCustomer, "s1", "r01", time.Hour), Store: "s2"}
	go c3.Run(ctx)
	waitFor(t, 3*time.Second, "forbidden store", func() bool { return c3.Errs.Load() > 0 })
	if staff.Gaps.Load() != 0 {
		t.Fatalf("staff gaps=%d", staff.Gaps.Load())
	}
}

// 断线重连带 last_seq：环形缓冲内 → 只补增量（不发快照）；超出缓冲 → 发快照。
func TestResumeWithLastSeq(t *testing.T) {
	for _, tc := range []struct {
		name     string
		ring, n  int
		wantSnap bool
	}{{"within-ring", 64, 20, false}, {"ring-overflow", 8, 30, true}} {
		t.Run(tc.name, func(t *testing.T) {
			e := setup(t, tc.ring)
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			admin := e.client(t, ctx, auth.RoleStaff, "s1", "")
			// 被测客户端：自己管理重连，以便在离线期间制造增量
			var gotMu sync.Mutex
			var got []uint64
			c := &wsclient.Client{URL: e.wsURL, Token: auth.Issue(auth.RoleStaff, "s1", "", time.Hour), Store: "s1", Strict: true,
				OnDelta: func(d *proto.Delta, _ time.Time) { gotMu.Lock(); got = append(got, d.Seq); gotMu.Unlock() }}
			cctx, ccancel := context.WithCancel(ctx)
			go c.Run(cctx)
			waitFor(t, 5*time.Second, "c", func() bool { return c.Snapshots.Load() == 1 })
			admin.Send(cmd("notice", "s1", ""))
			waitFor(t, 3*time.Second, "first delta", func() bool { return c.Deltas.Load() == 1 })
			ccancel() // 断开
			time.Sleep(100 * time.Millisecond)
			for i := 0; i < tc.n; i++ {
				admin.Send(cmd("notice", "s1", ""))
			}
			target := uint64(tc.n + 1)
			waitFor(t, 3*time.Second, "admin caught", func() bool { return admin.LastSeq() == target })
			go c.Run(ctx) // 重连，带 last_seq
			waitFor(t, 5*time.Second, "resume", func() bool { return c.LastSeq() == target })
			snaps := c.Snapshots.Load()
			gotMu.Lock()
			defer gotMu.Unlock()
			if tc.wantSnap && snaps != 2 {
				t.Fatalf("want snapshot on overflow, snaps=%d", snaps)
			}
			if !tc.wantSnap {
				if snaps != 1 || c.Gaps.Load() != 0 || len(got) != tc.n+1 {
					t.Fatalf("resume: snaps=%d gaps=%d deltas=%d", snaps, c.Gaps.Load(), len(got))
				}
				for i, s := range got {
					if s != uint64(i+1) {
						t.Fatalf("seq order %v", got)
					}
				}
			}
		})
	}
}

// 设备离线期间：开台（期望状态）+ 3 首点歌；重连后影子补齐、点歌恰好各一次入队。
func TestDeviceOfflineCatchUp(t *testing.T) {
	e := setup(t, 256)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	d := e.device(t, "s1", "r05", 0)
	staff := e.client(t, ctx, auth.RoleStaff, "s1", "")
	waitFor(t, 5*time.Second, "online", func() bool { return staff.Rooms()["r05"].Online })
	d.Kill()
	waitFor(t, 10*time.Second, "offline via will", func() bool { return !staff.Rooms()["r05"].Online })

	staff.Send(cmd("open_room", "s1", "r05"))
	for i := 0; i < 3; i++ {
		c := cmd("song", "s1", "r05")
		c.Song = &proto.Song{ID: fmt.Sprintf("song-%d", i)}
		staff.Send(c)
	}
	time.Sleep(1500 * time.Millisecond)
	if r := staff.Rooms()["r05"]; r.Status != "opening" || r.Power {
		t.Fatalf("while offline room=%+v", r)
	}
	rv := time.Now()
	d.Revive()
	go func() { <-d.Connected; t.Logf("reconnected after %v", time.Since(rv)) }()
	waitFor(t, 30*time.Second, "room open after reconnect", func() bool {
		r := staff.Rooms()["r05"]
		return r.Online && r.Status == "open" && r.Power && len(r.Queue) == 3
	})
	q := d.Queue()
	if len(q) != 3 || q[0].ID != "song-0" || q[2].ID != "song-2" {
		t.Fatalf("box queue %v", q)
	}
	t.Logf("caught up %v after revive", time.Since(rv))
	t.Logf("device connects=%d desiredRecv=%d songs=%d dups=%d", d.Connects.Load(), d.DesiredRecv.Load(), d.SongsRecv.Load(), d.Dups.Load())
}

// 设备前两次执行失败（不上报）：对账协程发现 期望≠上报，重发直到收敛。
func TestReconcileResend(t *testing.T) {
	e := setup(t, 256)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	d := e.device(t, "s1", "r07", 2)
	staff := e.client(t, ctx, auth.RoleStaff, "s1", "")
	staff.Send(cmd("open_room", "s1", "r07"))
	waitFor(t, 15*time.Second, "converged", func() bool { return staff.Rooms()["r07"].Status == "open" })
	sh, _ := e.cloud.Shadow("s1", "r07")
	if sh.Resends < 2 {
		t.Fatalf("resends=%d", sh.Resends)
	}
	t.Logf("resends=%d desiredRecv=%d", sh.Resends, d.DesiredRecv.Load())
}

// 验证 NATS MQTT 的一个坑：用 NATS 核心协议发布到设备主题，MQTT 订阅者只会按 QoS0 收到——
// 设备在线时能收到，但离线期间不会进入持久会话，重连后收不到。要让离线补投生效，云端必须走 MQTT QoS1 发布。
func TestNATSCorePublishNotQueuedForOfflineMQTT(t *testing.T) {
	np, mp := freePort(t), freePort(t)
	s, err := broker.Start(broker.Config{Host: "127.0.0.1", NATSPort: np, MQTTPort: mp, StoreDir: t.TempDir()})
	if err != nil {
		t.Fatal(err)
	}
	defer s.Shutdown()
	mq := fmt.Sprintf("tcp://127.0.0.1:%d", mp)
	var got sync.Map
	d := device.New(device.Config{MQTTURL: mq, Store: "s1", Room: "r09", KeepAlive: 5 * time.Second, PingTimeout: time.Second,
		OnSong: func(req proto.SongReq, _ time.Time) { got.Store(req.ID, true) }})
	d.Start().WaitTimeout(5 * time.Second)
	<-d.Connected
	defer d.Stop()
	nc, err := nats.Connect(s.ClientURL())
	if err != nil {
		t.Fatal(err)
	}
	defer nc.Close()
	pubCore := func(id string) {
		b, _ := json.Marshal(proto.SongReq{ID: id, Song: proto.Song{ID: id}})
		nc.Publish("dev.s1.r09.song", b) // MQTT 主题 dev/s1/r09/song 对应的 NATS subject
		nc.Flush()
	}
	// onConnect 发出 SUBSCRIBE 后不等 SUBACK，所以重试几次直到订阅生效
	waitFor(t, 5*time.Second, "core publish while online", func() bool {
		pubCore("core-online")
		time.Sleep(100 * time.Millisecond)
		_, ok := got.Load("core-online")
		return ok
	})

	pub := mqtt.NewClient(mqtt.NewClientOptions().AddBroker(mq).SetClientID("cloud-x").SetCleanSession(true))
	pub.Connect().WaitTimeout(5 * time.Second)
	defer pub.Disconnect(10)
	d.Kill()
	time.Sleep(500 * time.Millisecond)
	pubCore("core-offline")
	b, _ := json.Marshal(proto.SongReq{ID: "mqtt-offline", Song: proto.Song{ID: "m"}})
	pub.Publish(proto.TopicSong("s1", "r09"), 1, false, b).WaitTimeout(5 * time.Second)
	d.Revive()
	waitFor(t, 10*time.Second, "mqtt qos1 delivered after reconnect", func() bool { _, ok := got.Load("mqtt-offline"); return ok })
	time.Sleep(500 * time.Millisecond)
	if _, ok := got.Load("core-offline"); ok {
		t.Fatal("NATS core publish unexpectedly queued for offline MQTT session")
	}
}

// 推荐的轻量模式：设备 clean_session=true（Broker 不建持久会话/JetStream 消费者），
// 期望状态靠"保留消息 + 对账重发"补齐：离线期间开台，重连后订阅即拿到最新期望并收敛。
func TestCleanSessionShadowViaRetained(t *testing.T) {
	e := setup(t, 256)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	d := device.New(device.Config{MQTTURL: e.mqttURL, Store: "s1", Room: "r11", KeepAlive: 5 * time.Second, PingTimeout: time.Second,
		CleanSession: true, SongQoSSet: true, SongQoS: 0, ReportQoS: 1, DesiredQoS: 0})
	d.Start().WaitTimeout(5 * time.Second)
	<-d.Connected
	defer d.Stop()
	staff := e.client(t, ctx, auth.RoleStaff, "s1", "")
	waitFor(t, 5*time.Second, "online", func() bool { return staff.Rooms()["r11"].Online })
	d.Kill()
	waitFor(t, 10*time.Second, "offline", func() bool { return !staff.Rooms()["r11"].Online })
	staff.Send(cmd("open_room", "s1", "r11"))
	time.Sleep(500 * time.Millisecond)
	d.Revive()
	waitFor(t, 15*time.Second, "converged via retained desired", func() bool {
		r := staff.Rooms()["r11"]
		return r.Online && r.Status == "open" && r.Power
	})
}
