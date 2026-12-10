// Package gateway 是轻量 WebSocket 网关：
//   - 按门店镜像房态（订阅 NATS rt.delta.<store>，首次用 rt.snap.<store> 拉快照），
//   - 给客户端推"快照 + 带门店级序号的增量"，断线重连带 last_seq 从环形缓冲补齐，超出缓冲则发快照；
//   - 顾客令牌只能订阅自己包房（快照/增量都按包房过滤）；
//   - 客户端指令（开台、点歌）校验权限后转发到云端 rt.cmd.<store>。
//
// 网关本身无状态（镜像可随时重建），可水平扩展；同一门店的客户端可以分散在不同网关节点上。
package gateway

import (
	"encoding/json"
	"log"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/gorilla/websocket"
	"github.com/nats-io/nats.go"

	"realtime-poc/internal/auth"
	"realtime-poc/internal/proto"
)

type Config struct {
	NATSURL     string
	RingSize    int // 每门店保留的增量条数（用于重连补齐）
	SendBuf     int // 每连接发送队列长度，满了视为慢消费者断开
	SnapTimeout time.Duration
	Name        string
}

type Gateway struct {
	cfg  Config
	nc   *nats.Conn
	sub  *nats.Subscription
	mu   sync.Mutex
	hubs map[string]*hub
	up   websocket.Upgrader

	Stats struct {
		Conns, Accepted, MsgsOut, Kicked, Resumes, Snapshots, Cmds, Denied, Gaps atomic.Int64
	}
}

type ringEntry struct {
	seq  uint64
	room string // "" 表示全店消息（公告）
	pm   *websocket.PreparedMessage
}

type pend struct {
	d   *proto.Delta
	raw []byte
}

type waiter struct {
	c       *conn
	lastSeq uint64
	hasSeq  bool
}

type hub struct {
	g       *Gateway
	id      string
	mu      sync.Mutex
	ready   bool
	syncing bool
	seq     uint64
	rooms   map[string]*proto.Room
	ring    []ringEntry
	rhead   int // 下一个写入位置
	rlen    int
	pending []pend
	waiters []waiter
	subs    map[*conn]struct{}
}

type conn struct {
	g      *Gateway
	ws     *websocket.Conn
	cl     *auth.Claims
	filter string // 顾客 = 自己包房；员工 = ""（全店）
	h      *hub
	send   chan *websocket.PreparedMessage
	once   sync.Once
	done   chan struct{}
}

var wbufPool = &sync.Pool{}

func New(cfg Config) (*Gateway, error) {
	if cfg.RingSize == 0 {
		cfg.RingSize = 1024
	}
	if cfg.SendBuf == 0 {
		cfg.SendBuf = 256
	}
	if cfg.SnapTimeout == 0 {
		cfg.SnapTimeout = 5 * time.Second
	}
	g := &Gateway{cfg: cfg, hubs: map[string]*hub{}}
	g.up = websocket.Upgrader{
		ReadBufferSize:  1024,
		WriteBufferSize: 1024,
		WriteBufferPool: wbufPool,
		CheckOrigin:     func(*http.Request) bool { return true },
	}
	nc, err := nats.Connect(cfg.NATSURL, nats.Name("gw-"+cfg.Name), nats.MaxReconnects(-1))
	if err != nil {
		return nil, err
	}
	g.nc = nc
	// 简化：订阅全部门店增量，仅对本节点有连接的门店建镜像。
	// 生产上应按门店按需订阅/退订（rt.delta.<store>），避免每个网关收全网流量。
	g.sub, err = nc.Subscribe(proto.SubjDeltaAll, g.onDelta)
	if err != nil {
		return nil, err
	}
	g.sub.SetPendingLimits(-1, -1)
	return g, nc.Flush()
}

func (g *Gateway) Close() { g.sub.Unsubscribe(); g.nc.Close() }

func (g *Gateway) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/ws", g.serveWS)
	mux.HandleFunc("/stats", func(w http.ResponseWriter, r *http.Request) {
		json.NewEncoder(w).Encode(map[string]int64{
			"conns": g.Stats.Conns.Load(), "accepted": g.Stats.Accepted.Load(), "msgs_out": g.Stats.MsgsOut.Load(),
			"kicked": g.Stats.Kicked.Load(), "resumes": g.Stats.Resumes.Load(), "snapshots": g.Stats.Snapshots.Load(),
			"cmds": g.Stats.Cmds.Load(), "denied": g.Stats.Denied.Load(), "gaps": g.Stats.Gaps.Load(),
		})
	})
	return mux
}

// ---------------- NATS 侧：镜像房态 ----------------

func (g *Gateway) onDelta(m *nats.Msg) {
	storeID := strings.TrimPrefix(m.Subject, "rt.delta.")
	g.mu.Lock()
	h := g.hubs[storeID]
	g.mu.Unlock()
	if h == nil {
		return
	}
	var d proto.Delta
	if json.Unmarshal(m.Data, &d) != nil {
		return
	}
	h.apply(&d, m.Data)
}

func (g *Gateway) getHub(storeID string) *hub {
	g.mu.Lock()
	defer g.mu.Unlock()
	h := g.hubs[storeID]
	if h == nil {
		h = &hub{g: g, id: storeID, rooms: map[string]*proto.Room{}, ring: make([]ringEntry, g.cfg.RingSize), subs: map[*conn]struct{}{}}
		g.hubs[storeID] = h
		h.syncing = true
		go h.resync()
	}
	return h
}

// resync 拉快照；期间到达的增量先暂存，快照后按序号回放。
func (h *hub) resync() {
	for {
		msg, err := h.g.nc.Request(proto.SubjSnap(h.id), nil, h.g.cfg.SnapTimeout)
		if err != nil {
			log.Printf("[gw] snapshot %s: %v (retry)", h.id, err)
			time.Sleep(500 * time.Millisecond)
			continue
		}
		var s proto.Snapshot
		if json.Unmarshal(msg.Data, &s) != nil {
			continue
		}
		h.mu.Lock()
		h.rooms, h.seq = s.Rooms, s.Seq
		if h.rooms == nil {
			h.rooms = map[string]*proto.Room{}
		}
		h.rlen, h.rhead = 0, 0 // 快照之后旧增量不可再用于补齐
		pending := h.pending
		h.pending = nil
		h.ready, h.syncing = true, false
		// 已连接的客户端（发生过缺口）和等待中的客户端都发新快照
		for c := range h.subs {
			h.sendSnapshot(c)
		}
		for _, w := range h.waiters {
			h.attach(w.c, w.lastSeq, w.hasSeq)
		}
		h.waiters = nil
		for _, p := range pending {
			h.applyLocked(p.d, p.raw)
		}
		h.mu.Unlock()
		return
	}
}

func (h *hub) apply(d *proto.Delta, raw []byte) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.applyLocked(d, raw)
}

func (h *hub) applyLocked(d *proto.Delta, raw []byte) {
	if !h.ready {
		h.pending = append(h.pending, pend{d, raw})
		return
	}
	if d.Seq <= h.seq {
		return // 重复
	}
	if d.Seq != h.seq+1 {
		// NATS core 是至多一次；出现缺口就重新拉快照（生产上可改用 JetStream 按序号回补）
		h.g.Stats.Gaps.Add(1)
		h.ready = false
		h.pending = append(h.pending, pend{d, raw})
		if !h.syncing {
			h.syncing = true
			go h.resync()
		}
		return
	}
	h.seq = d.Seq
	if d.Room != "" && d.State != nil {
		h.rooms[d.Room] = d.State
	}
	pm, err := websocket.NewPreparedMessage(websocket.TextMessage, raw)
	if err != nil {
		return
	}
	h.ring[h.rhead] = ringEntry{seq: d.Seq, room: d.Room, pm: pm}
	h.rhead = (h.rhead + 1) % len(h.ring)
	if h.rlen < len(h.ring) {
		h.rlen++
	}
	for c := range h.subs {
		if c.filter == "" || d.Room == "" || c.filter == d.Room {
			h.push(c, pm)
		}
	}
}

func (h *hub) push(c *conn, pm *websocket.PreparedMessage) {
	select {
	case c.send <- pm:
	default:
		// 慢消费者：断开，客户端会带 last_seq 重连补齐
		h.g.Stats.Kicked.Add(1)
		delete(h.subs, c)
		c.close()
	}
}

func (h *hub) oldestSeq() uint64 {
	if h.rlen == 0 {
		return h.seq + 1
	}
	i := (h.rhead - h.rlen + len(h.ring)) % len(h.ring)
	return h.ring[i].seq
}

func (h *hub) subscribe(c *conn, lastSeq uint64, hasSeq bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if !h.ready {
		h.waiters = append(h.waiters, waiter{c, lastSeq, hasSeq})
		return
	}
	h.attach(c, lastSeq, hasSeq)
}

// attach 在持锁状态下完成"补齐/快照 + 加入广播集合"，保证与实时增量之间无缝。
func (h *hub) attach(c *conn, lastSeq uint64, hasSeq bool) {
	if hasSeq && lastSeq <= h.seq && lastSeq+1 >= h.oldestSeq() {
		h.g.Stats.Resumes.Add(1)
		start := (h.rhead - h.rlen + len(h.ring)) % len(h.ring)
		for i := 0; i < h.rlen; i++ {
			e := h.ring[(start+i)%len(h.ring)]
			if e.seq > lastSeq && (c.filter == "" || e.room == "" || e.room == c.filter) {
				h.push(c, e.pm)
			}
		}
	} else {
		h.sendSnapshot(c)
	}
	h.subs[c] = struct{}{}
}

func (h *hub) sendSnapshot(c *conn) {
	h.g.Stats.Snapshots.Add(1)
	s := proto.Snapshot{T: "snapshot", Store: h.id, Seq: h.seq, Rooms: map[string]*proto.Room{}}
	for k, v := range h.rooms {
		if c.filter == "" || c.filter == k {
			s.Rooms[k] = v
		}
	}
	b, _ := json.Marshal(s)
	pm, _ := websocket.NewPreparedMessage(websocket.TextMessage, b)
	h.push(c, pm)
}

func (h *hub) unsubscribe(c *conn) {
	h.mu.Lock()
	delete(h.subs, c)
	for i, w := range h.waiters {
		if w.c == c {
			h.waiters = append(h.waiters[:i], h.waiters[i+1:]...)
			break
		}
	}
	h.mu.Unlock()
}

// ---------------- WebSocket 侧 ----------------

func (g *Gateway) serveWS(w http.ResponseWriter, r *http.Request) {
	tok := r.URL.Query().Get("token")
	if tok == "" {
		tok = strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	}
	cl, err := auth.Verify(tok)
	if err != nil {
		g.Stats.Denied.Add(1)
		http.Error(w, "unauthorized", http.StatusUnauthorized)
		return
	}
	ws, err := g.up.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	c := &conn{g: g, ws: ws, cl: cl, send: make(chan *websocket.PreparedMessage, g.cfg.SendBuf), done: make(chan struct{})}
	if cl.Role == auth.RoleCustomer {
		c.filter = cl.Room
	}
	g.Stats.Conns.Add(1)
	g.Stats.Accepted.Add(1)
	go c.writeLoop()
	c.readLoop()
}

func (c *conn) close() {
	c.once.Do(func() {
		close(c.done)
		c.ws.Close()
	})
}

func (c *conn) writeLoop() {
	ping := time.NewTicker(30 * time.Second)
	defer ping.Stop()
	defer c.close()
	for {
		select {
		case pm := <-c.send:
			c.ws.SetWriteDeadline(time.Now().Add(10 * time.Second))
			if err := c.ws.WritePreparedMessage(pm); err != nil {
				return
			}
			c.g.Stats.MsgsOut.Add(1)
		case <-ping.C:
			if err := c.ws.WriteControl(websocket.PingMessage, nil, time.Now().Add(5*time.Second)); err != nil {
				return
			}
		case <-c.done:
			return
		}
	}
}

func (c *conn) reply(m proto.ServerMsg) {
	b, _ := json.Marshal(m)
	pm, _ := websocket.NewPreparedMessage(websocket.TextMessage, b)
	select {
	case c.send <- pm:
	default:
	}
}

func (c *conn) readLoop() {
	defer func() {
		if c.h != nil {
			c.h.unsubscribe(c)
		}
		c.close()
		c.g.Stats.Conns.Add(-1)
	}()
	c.ws.SetReadLimit(16 << 10)
	for {
		_, data, err := c.ws.ReadMessage()
		if err != nil {
			return
		}
		var m proto.ClientMsg
		if json.Unmarshal(data, &m) != nil {
			continue
		}
		switch m.Op {
		case "sub":
			if m.Store != c.cl.Store || c.h != nil {
				c.g.Stats.Denied.Add(1)
				c.reply(proto.ServerMsg{T: "err", Err: "forbidden store"})
				continue
			}
			c.h = c.g.getHub(m.Store)
			c.h.subscribe(c, m.LastSeq, m.HasSeq)
		case "cmd":
			if m.Cmd == nil {
				continue
			}
			cmd := *m.Cmd
			if err := c.authorize(&cmd); err != "" {
				c.g.Stats.Denied.Add(1)
				c.reply(proto.ServerMsg{T: "err", Ref: cmd.ID, Err: err})
				continue
			}
			cmd.Role = c.cl.Role
			b, _ := json.Marshal(cmd)
			c.g.nc.Publish(proto.SubjCmd(cmd.Store), b)
			c.g.Stats.Cmds.Add(1)
		}
	}
}

func (c *conn) authorize(cmd *proto.Cmd) string {
	if cmd.Store == "" {
		cmd.Store = c.cl.Store
	}
	if cmd.Store != c.cl.Store {
		return "forbidden store"
	}
	switch cmd.Kind {
	case "open_room", "close_room", "notice":
		if c.cl.Role != auth.RoleStaff {
			return "staff only"
		}
	case "song":
		if c.cl.Role == auth.RoleCustomer && cmd.Room != c.cl.Room {
			return "forbidden room"
		}
	default:
		return "unknown cmd"
	}
	return ""
}
