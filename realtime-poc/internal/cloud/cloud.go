// Package cloud 是云端"房态 + 设备影子"服务：
//   - 每个门店维护房态与门店级递增序号，增量发布到 NATS rt.delta.<store>，供任意数量的 WS 网关镜像；
//   - 设备影子：期望状态（desired，带版本）经 MQTT QoS1 + 保留消息下发；设备上报 reported；
//     对账协程发现不一致且超时未收敛则重发；
//   - 点歌：只做中继（MQTT QoS1 持久会话投递到播放盒），队列以播放盒上报的镜像为准。
package cloud

import (
	"encoding/json"
	"fmt"
	"hash/fnv"
	"log"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
	"github.com/nats-io/nats.go"

	"realtime-poc/internal/proto"
)

type Config struct {
	NATSURL      string
	MQTTURL      string // tcp://host:1883
	PubConns     int    // 下发用 MQTT 连接数（按包房哈希，保证同一包房有序）
	ResendAfter  time.Duration
	ReconcileInt time.Duration
	Name         string
}

type shadow struct {
	desired    proto.ShadowDoc
	reported   proto.ShadowDoc
	hasRep     bool
	ref        string // 触发当前 desired 的指令 ID
	originTS   int64
	lastSent   time.Time
	resends    int
	online     bool
	onlineSeen bool
}

type store struct {
	mu    sync.Mutex
	seq   uint64
	rooms map[string]*proto.Room
}

type Service struct {
	cfg     Config
	nc      *nats.Conn
	pubs    []mqtt.Client
	mu      sync.Mutex
	stores  map[string]*store
	shMu    sync.Mutex
	shadows map[string]*shadow
	subs    []*nats.Subscription
	stop    chan struct{}

	Stats struct {
		Cmds, Deltas, DesiredSent, Resends, SongsRelayed, PubErrors, Reported atomic.Int64
	}
}

func New(cfg Config) (*Service, error) {
	if cfg.PubConns <= 0 {
		cfg.PubConns = 4
	}
	if cfg.ResendAfter == 0 {
		cfg.ResendAfter = 3 * time.Second
	}
	if cfg.ReconcileInt == 0 {
		cfg.ReconcileInt = time.Second
	}
	if cfg.Name == "" {
		cfg.Name = "cloud"
	}
	s := &Service{cfg: cfg, stores: map[string]*store{}, shadows: map[string]*shadow{}, stop: make(chan struct{})}
	nc, err := nats.Connect(cfg.NATSURL, nats.Name(cfg.Name), nats.MaxReconnects(-1))
	if err != nil {
		return nil, err
	}
	s.nc = nc
	for i := 0; i < cfg.PubConns; i++ {
		o := mqtt.NewClientOptions().AddBroker(cfg.MQTTURL).
			SetClientID(fmt.Sprintf("%s-pub-%d-%d", cfg.Name, i, time.Now().UnixNano())).
			SetCleanSession(true).SetAutoReconnect(true).SetConnectRetry(true).
			SetKeepAlive(30 * time.Second).SetOrderMatters(false)
		c := mqtt.NewClient(o)
		if t := c.Connect(); t.WaitTimeout(15*time.Second) && t.Error() != nil {
			return nil, t.Error()
		}
		s.pubs = append(s.pubs, c)
	}
	type h struct {
		subj string
		fn   nats.MsgHandler
	}
	for _, x := range []h{
		{proto.SubjCmdAll, s.onCmd},
		{proto.SubjReportedAll, s.onReported},
		{proto.SubjQueueAll, s.onQueue},
		{proto.SubjStatusAll, s.onStatus},
		{"rt.snap.*", s.onSnap},
	} {
		// 生产环境多实例时：命令用队列组分摊；但房态序号需要"单门店单写者"，
		// 应按门店哈希分片（或用 JetStream 每门店一个 subject 由流分配序号）。POC 只跑一个实例。
		sub, err := nc.QueueSubscribe(x.subj, "cloud", x.fn)
		if err != nil {
			return nil, err
		}
		sub.SetPendingLimits(-1, -1)
		s.subs = append(s.subs, sub)
	}
	if err := nc.Flush(); err != nil {
		return nil, err
	}
	go s.reconcileLoop()
	return s, nil
}

func (s *Service) Close() {
	close(s.stop)
	for _, sub := range s.subs {
		sub.Unsubscribe()
	}
	for _, c := range s.pubs {
		c.Disconnect(100)
	}
	s.nc.Close()
}

func key(st, room string) string { return st + "/" + room }

func parse3(subj string) (string, string, bool) {
	p := strings.Split(subj, ".")
	if len(p) != 4 {
		return "", "", false
	}
	return p[1], p[2], true
}

func (s *Service) getStore(id string) *store {
	s.mu.Lock()
	defer s.mu.Unlock()
	st := s.stores[id]
	if st == nil {
		st = &store{rooms: map[string]*proto.Room{}}
		s.stores[id] = st
	}
	return st
}

func (st *store) room(id string) *proto.Room {
	r := st.rooms[id]
	if r == nil {
		r = &proto.Room{Status: "idle"}
		st.rooms[id] = r
	}
	return r
}

// emit 必须在持有 st.mu 时调用：分配序号并发布，保证同门店增量有序。
func (s *Service) emit(storeID string, st *store, d *proto.Delta) {
	st.seq++
	d.T, d.Store, d.Seq = "delta", storeID, st.seq
	if d.Room != "" {
		cp := *st.rooms[d.Room]
		cp.Queue = append([]proto.Song(nil), cp.Queue...)
		d.State = &cp
	}
	b, _ := json.Marshal(d)
	s.nc.Publish(proto.SubjDelta(storeID), b)
	s.Stats.Deltas.Add(1)
}

func (s *Service) pubFor(storeID, room string) mqtt.Client {
	h := fnv.New32a()
	h.Write([]byte(storeID + room))
	return s.pubs[int(h.Sum32())%len(s.pubs)]
}

func (s *Service) mqttPub(storeID, room, topic string, retain bool, v any) {
	b, _ := json.Marshal(v)
	t := s.pubFor(storeID, room).Publish(topic, 1, retain, b)
	go func() {
		if !t.WaitTimeout(30*time.Second) || t.Error() != nil {
			s.Stats.PubErrors.Add(1)
		}
	}()
}

func (s *Service) onCmd(m *nats.Msg) {
	var c proto.Cmd
	if err := json.Unmarshal(m.Data, &c); err != nil {
		return
	}
	s.Stats.Cmds.Add(1)
	st := s.getStore(c.Store)
	switch c.Kind {
	case "open_room", "close_room":
		power := c.Kind == "open_room"
		st.mu.Lock()
		r := st.room(c.Room)
		if power {
			r.Status = "opening"
		} else {
			r.Status = "closing"
		}
		s.emit(c.Store, st, &proto.Delta{Room: c.Room, Ev: "status", Ref: c.ID, TS: c.TS})
		st.mu.Unlock()
		s.setDesired(c.Store, c.Room, proto.DeviceState{Power: power, Session: sessionOf(power, c.ID)}, c.ID, c.TS)
	case "song":
		if c.Song == nil {
			return
		}
		st.mu.Lock()
		st.room(c.Room)
		st.mu.Unlock()
		s.mqttPub(c.Store, c.Room, proto.TopicSong(c.Store, c.Room), false, proto.SongReq{ID: c.ID, Song: *c.Song, TS: c.TS})
		s.Stats.SongsRelayed.Add(1)
	case "notice":
		st.mu.Lock()
		s.emit(c.Store, st, &proto.Delta{Ev: "notice", Text: c.Text, Ref: c.ID, TS: c.TS})
		st.mu.Unlock()
	}
	if m.Reply != "" {
		m.Respond([]byte(`{"t":"ack"}`))
	}
}

func sessionOf(power bool, id string) string {
	if power {
		return id
	}
	return ""
}

// SetDesired 更新期望状态并下发（保留消息：设备重连/新上线订阅即拿到最新期望）。
func (s *Service) setDesired(storeID, room string, ds proto.DeviceState, ref string, ts int64) {
	s.shMu.Lock()
	sh := s.shadows[key(storeID, room)]
	if sh == nil {
		sh = &shadow{}
		s.shadows[key(storeID, room)] = sh
	}
	sh.desired.Ver++
	sh.desired.State = ds
	sh.desired.TS = ts
	sh.ref, sh.originTS = ref, ts
	sh.lastSent = time.Now()
	doc := sh.desired
	s.shMu.Unlock()
	s.mqttPub(storeID, room, proto.TopicDesired(storeID, room), true, doc)
	s.Stats.DesiredSent.Add(1)
}

func (s *Service) onReported(m *nats.Msg) {
	storeID, room, ok := parse3(m.Subject)
	if !ok {
		return
	}
	var doc proto.ShadowDoc
	if json.Unmarshal(m.Data, &doc) != nil {
		return
	}
	s.Stats.Reported.Add(1)
	s.shMu.Lock()
	sh := s.shadows[key(storeID, room)]
	if sh == nil {
		sh = &shadow{}
		s.shadows[key(storeID, room)] = sh
	}
	sh.reported, sh.hasRep = doc, true
	converged := sh.desired.Ver > 0 && doc.State == sh.desired.State
	ref, ots := sh.ref, sh.originTS
	s.shMu.Unlock()

	st := s.getStore(storeID)
	st.mu.Lock()
	defer st.mu.Unlock()
	r := st.room(room)
	changed := r.Power != doc.State.Power
	r.Power = doc.State.Power
	if converged {
		switch {
		case doc.State.Power && r.Status != "open":
			r.Status, changed = "open", true
		case !doc.State.Power && r.Status != "idle":
			r.Status, changed = "idle", true
		}
	}
	if changed {
		s.emit(storeID, st, &proto.Delta{Room: room, Ev: "status", Ref: ref, TS: ots})
	}
}

func (s *Service) onQueue(m *nats.Msg) {
	storeID, room, ok := parse3(m.Subject)
	if !ok {
		return
	}
	var q proto.QueueMirror
	if json.Unmarshal(m.Data, &q) != nil {
		return
	}
	st := s.getStore(storeID)
	st.mu.Lock()
	defer st.mu.Unlock()
	r := st.room(room)
	if q.Ver <= r.QueueVer { // 乱序/重复的镜像直接丢弃
		return
	}
	r.Queue, r.QueueVer = q.Queue, q.Ver
	s.emit(storeID, st, &proto.Delta{Room: room, Ev: "queue", Ref: q.Ref, TS: q.TS})
}

func (s *Service) onStatus(m *nats.Msg) {
	storeID, room, ok := parse3(m.Subject)
	if !ok {
		return
	}
	online := string(m.Data) == "online"
	s.shMu.Lock()
	sh := s.shadows[key(storeID, room)]
	if sh == nil {
		sh = &shadow{}
		s.shadows[key(storeID, room)] = sh
	}
	sh.online, sh.onlineSeen = online, true
	s.shMu.Unlock()
	st := s.getStore(storeID)
	st.mu.Lock()
	defer st.mu.Unlock()
	r := st.room(room)
	if r.Online != online {
		r.Online = online
		s.emit(storeID, st, &proto.Delta{Room: room, Ev: "online", TS: time.Now().UnixNano()})
	}
}

func (s *Service) onSnap(m *nats.Msg) {
	storeID := strings.TrimPrefix(m.Subject, "rt.snap.")
	st := s.getStore(storeID)
	st.mu.Lock()
	snap := proto.Snapshot{T: "snapshot", Store: storeID, Seq: st.seq, Rooms: make(map[string]*proto.Room, len(st.rooms))}
	for k, v := range st.rooms {
		cp := *v
		cp.Queue = append([]proto.Song(nil), v.Queue...)
		snap.Rooms[k] = &cp
	}
	st.mu.Unlock()
	b, _ := json.Marshal(snap)
	m.Respond(b)
}

// reconcileLoop：期望 != 上报 且超过 ResendAfter 未收敛 → 重发期望。
// 设备离线时不重发（保留消息会在重连时送达），上线后由对账补齐。
func (s *Service) reconcileLoop() {
	t := time.NewTicker(s.cfg.ReconcileInt)
	defer t.Stop()
	for {
		select {
		case <-s.stop:
			return
		case <-t.C:
		}
		type job struct {
			st, room string
			doc      proto.ShadowDoc
		}
		var jobs []job
		now := time.Now()
		s.shMu.Lock()
		for k, sh := range s.shadows {
			if sh.desired.Ver == 0 || (sh.hasRep && sh.reported.State == sh.desired.State) {
				continue
			}
			if sh.onlineSeen && !sh.online {
				continue
			}
			if now.Sub(sh.lastSent) < s.cfg.ResendAfter {
				continue
			}
			sh.lastSent = now
			sh.resends++
			i := strings.IndexByte(k, '/')
			jobs = append(jobs, job{k[:i], k[i+1:], sh.desired})
		}
		s.shMu.Unlock()
		for _, j := range jobs {
			s.mqttPub(j.st, j.room, proto.TopicDesired(j.st, j.room), true, j.doc)
			s.Stats.Resends.Add(1)
		}
	}
}

// ShadowInfo 供测试/调试查看影子。
type ShadowInfo struct {
	Desired, Reported proto.ShadowDoc
	Resends           int
	Online            bool
}

func (s *Service) Shadow(storeID, room string) (ShadowInfo, bool) {
	s.shMu.Lock()
	defer s.shMu.Unlock()
	sh := s.shadows[key(storeID, room)]
	if sh == nil {
		return ShadowInfo{}, false
	}
	return ShadowInfo{sh.desired, sh.reported, sh.resends, sh.online}, true
}

func (s *Service) LogStats() {
	log.Printf("[cloud] cmds=%d deltas=%d desired=%d resends=%d songs=%d reported=%d pubErr=%d",
		s.Stats.Cmds.Load(), s.Stats.Deltas.Load(), s.Stats.DesiredSent.Load(), s.Stats.Resends.Load(),
		s.Stats.SongsRelayed.Load(), s.Stats.Reported.Load(), s.Stats.PubErrors.Load())
}
