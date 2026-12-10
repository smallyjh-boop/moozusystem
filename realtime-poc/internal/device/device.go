// Package device 模拟包房终端（播放盒 + 继电器）：MQTT 持久会话（clean_session=false）+ QoS1，
// 订阅期望状态（保留消息）与点歌指令；本地维护点歌队列（以本地为准），变化后上报镜像。
package device

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/url"
	"sync"
	"sync/atomic"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"

	"realtime-poc/internal/proto"
)

type Config struct {
	MQTTURL            string
	Store, Room        string
	ClientID           string
	DropFirstDesired   int // 模拟前 N 次期望状态执行失败（不上报），用于验证对账重发
	KeepAlive          time.Duration
	PingTimeout        time.Duration // 静默断网时发现死链的时间 ≈ KeepAlive + PingTimeout
	OnSong             func(req proto.SongReq, recv time.Time)
	OnDesired          func(doc proto.ShadowDoc, recv time.Time)
	NoReportOnConnect  bool
	Username, Password string
	SongQoS            byte // 点歌订阅 QoS（默认 1）
	ReportQoS          byte // 上报 QoS（默认 1）
	SongQoSSet         bool
	CleanSession       bool // true = 不用持久会话（Broker 不为设备建 JetStream 消费者），可靠性靠应用层对账
	DesiredQoS         byte
}

type Device struct {
	cfg        Config
	c          mqtt.Client
	mu         sync.Mutex
	state      proto.DeviceState
	appliedVer uint64
	queue      []proto.Song
	qver       uint64
	seen       map[string]struct{}
	drop       int

	blocked atomic.Bool
	rawMu   sync.Mutex
	raw     *killConn

	Connected            chan struct{}
	DesiredRecv, Applied atomic.Int64
	SongsRecv, Dups      atomic.Int64
	Connects             atomic.Int64
}

func New(cfg Config) *Device {
	if cfg.ClientID == "" {
		cfg.ClientID = fmt.Sprintf("box-%s-%s", cfg.Store, cfg.Room)
	}
	if cfg.PingTimeout == 0 {
		cfg.PingTimeout = 10 * time.Second
	}
	if cfg.KeepAlive == 0 {
		cfg.KeepAlive = 30 * time.Second
	}
	d := &Device{cfg: cfg, seen: map[string]struct{}{}, drop: cfg.DropFirstDesired, Connected: make(chan struct{}, 16)}
	o := mqtt.NewClientOptions().AddBroker(cfg.MQTTURL).SetClientID(cfg.ClientID).
		SetCleanSession(cfg.CleanSession). // 默认持久会话：离线期间 QoS1 消息由 Broker（JetStream）保存
		SetAutoReconnect(true).SetConnectRetry(true).
		SetConnectRetryInterval(time.Second).SetMaxReconnectInterval(2*time.Second).
		SetKeepAlive(cfg.KeepAlive).SetPingTimeout(cfg.PingTimeout).SetConnectTimeout(20*time.Second).
		SetWill(proto.TopicStatus(cfg.Store, cfg.Room), "offline", 1, true).
		SetOnConnectHandler(d.onConnect)
	// 自定义拨号：便于模拟"断电/断网"（直接掐断 TCP，Broker 会发遗嘱消息）
	o.SetCustomOpenConnectionFn(func(uri *url.URL, _ mqtt.ClientOptions) (net.Conn, error) {
		if d.blocked.Load() {
			return nil, errors.New("simulated offline")
		}
		c, err := net.DialTimeout("tcp", uri.Host, 20*time.Second)
		if err != nil {
			return nil, err
		}
		kc := &killConn{Conn: c}
		d.rawMu.Lock()
		d.raw = kc
		d.rawMu.Unlock()
		return kc, nil
	})
	if cfg.Username != "" {
		o.SetUsername(cfg.Username).SetPassword(cfg.Password)
	}
	if !cfg.SongQoSSet {
		d.cfg.SongQoS, d.cfg.ReportQoS, d.cfg.DesiredQoS = 1, 1, 1
	}
	d.c = mqtt.NewClient(o)
	return d
}

func (d *Device) Start() mqtt.Token { return d.c.Connect() }

func (d *Device) Stop() { d.c.Disconnect(100) }

// Kill 模拟设备突然掉线并保持离线，直到 Revive。
func (d *Device) Kill() {
	d.blocked.Store(true)
	d.rawMu.Lock()
	if d.raw != nil {
		d.raw.kill()
	}
	d.rawMu.Unlock()
}

func (d *Device) Revive() { d.blocked.Store(false) }

func (d *Device) IsConnected() bool { return d.c.IsConnectionOpen() }

func (d *Device) onConnect(c mqtt.Client) {
	d.Connects.Add(1)
	s, r := d.cfg.Store, d.cfg.Room
	// 持久会话下 Broker 已保留订阅；重复订阅同一主题是幂等的（已用 e2e 测试验证不丢离线消息）
	c.SubscribeMultiple(map[string]byte{
		proto.TopicDesired(s, r): d.cfg.DesiredQoS,
		proto.TopicSong(s, r):    d.cfg.SongQoS,
	}, d.onMsg)
	c.Publish(proto.TopicStatus(s, r), 1, true, "online")
	if !d.cfg.NoReportOnConnect {
		d.mu.Lock()
		doc := proto.ShadowDoc{Ver: d.appliedVer, State: d.state, TS: time.Now().UnixNano()}
		d.mu.Unlock()
		d.publishJSON(proto.TopicReported(s, r), doc)
	}
	select {
	case d.Connected <- struct{}{}:
	default:
	}
}

func (d *Device) publishJSON(topic string, v any) {
	b, _ := json.Marshal(v)
	d.c.Publish(topic, d.cfg.ReportQoS, false, b) // 不在回调里等待 token，避免阻塞 paho 路由协程
}

func (d *Device) onMsg(_ mqtt.Client, m mqtt.Message) {
	now := time.Now()
	s, r := d.cfg.Store, d.cfg.Room
	switch m.Topic() {
	case proto.TopicDesired(s, r):
		var doc proto.ShadowDoc
		if json.Unmarshal(m.Payload(), &doc) != nil {
			return
		}
		d.DesiredRecv.Add(1)
		if d.cfg.OnDesired != nil {
			d.cfg.OnDesired(doc, now)
		}
		d.mu.Lock()
		if doc.Ver < d.appliedVer { // 离线期间排队的旧版本，忽略
			d.mu.Unlock()
			return
		}
		if d.drop > 0 {
			d.drop-- // 模拟继电器动作失败/上报丢失
			d.mu.Unlock()
			return
		}
		d.state, d.appliedVer = doc.State, doc.Ver
		rep := proto.ShadowDoc{Ver: doc.Ver, State: d.state, TS: doc.TS}
		d.mu.Unlock()
		d.Applied.Add(1)
		d.publishJSON(proto.TopicReported(s, r), rep)
	case proto.TopicSong(s, r):
		var req proto.SongReq
		if json.Unmarshal(m.Payload(), &req) != nil {
			return
		}
		d.mu.Lock()
		if _, ok := d.seen[req.ID]; ok { // QoS1 至少一次，按指令 ID 去重
			d.mu.Unlock()
			d.Dups.Add(1)
			return
		}
		d.seen[req.ID] = struct{}{}
		d.queue = append(d.queue, req.Song)
		if len(d.queue) > 30 {
			d.queue = d.queue[len(d.queue)-30:]
		}
		d.qver++
		mir := proto.QueueMirror{Ver: d.qver, Queue: append([]proto.Song(nil), d.queue...), Ref: req.ID, TS: req.TS}
		d.mu.Unlock()
		d.SongsRecv.Add(1)
		if d.cfg.OnSong != nil {
			d.cfg.OnSong(req, now)
		}
		d.publishJSON(proto.TopicQueue(s, r), mir)
	}
}

func (d *Device) State() (proto.DeviceState, uint64) {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.state, d.appliedVer
}

func (d *Device) Queue() []proto.Song {
	d.mu.Lock()
	defer d.mu.Unlock()
	return append([]proto.Song(nil), d.queue...)
}

// killConn：paho 会吞掉 "use of closed network connection" 错误、直到 ping 超时才重连，
// 所以模拟掉线时让 Read 返回一个普通错误，paho 立即进入重连流程（与真实断网时 RST/EOF 的表现一致）。
type killConn struct {
	net.Conn
	dead atomic.Bool
}

var errLinkDown = errors.New("simulated link down")

func (k *killConn) kill() { k.dead.Store(true); k.Conn.Close() }

func (k *killConn) Read(b []byte) (int, error) {
	n, err := k.Conn.Read(b)
	if err != nil && k.dead.Load() {
		return n, errLinkDown
	}
	return n, err
}

func (k *killConn) Write(b []byte) (int, error) {
	if k.dead.Load() {
		return 0, errLinkDown
	}
	return k.Conn.Write(b)
}
