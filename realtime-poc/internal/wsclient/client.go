// Package wsclient 是员工/顾客端的模拟客户端：订阅门店频道，维护本地房态，
// 断线后随机退避重连并带上 last_seq 让网关补齐。
package wsclient

import (
	"context"
	"encoding/json"
	"errors"
	"math/rand"
	"net/url"
	"sync"
	"sync/atomic"
	"time"

	"github.com/gorilla/websocket"

	"realtime-poc/internal/proto"
)

type Client struct {
	URL    string // ws://host:port/ws
	Token  string
	Store  string
	Strict bool // 员工端：期望序号严格连续（顾客端按包房过滤，序号会跳）
	Dialer *websocket.Dialer

	OnDelta    func(d *proto.Delta, recv time.Time)
	OnSnapshot func(s *proto.Snapshot)
	OnErr      func(m proto.ServerMsg)
	OnConnect  func()

	mu      sync.Mutex
	wmu     sync.Mutex
	ws      *websocket.Conn
	lastSeq uint64
	hasSeq  bool
	rooms   map[string]*proto.Room

	Connects, Snapshots, Deltas, Gaps, Errs atomic.Int64
}

var defaultDialer = &websocket.Dialer{HandshakeTimeout: 30 * time.Second, ReadBufferSize: 1024, WriteBufferSize: 512}

// Run 阻塞运行直到 ctx 结束；连接断开自动重连（100–600ms 随机退避，避免重连风暴）。
func (c *Client) Run(ctx context.Context) {
	backoff := 100 * time.Millisecond
	for ctx.Err() == nil {
		err := c.runOnce(ctx)
		if ctx.Err() != nil {
			return
		}
		if err != nil {
			backoff = min(backoff*2, 5*time.Second)
		} else {
			backoff = 100 * time.Millisecond
		}
		time.Sleep(backoff/2 + time.Duration(rand.Int63n(int64(backoff))))
	}
}

func (c *Client) runOnce(ctx context.Context) error {
	d := c.Dialer
	if d == nil {
		d = defaultDialer
	}
	u := c.URL + "?token=" + url.QueryEscape(c.Token)
	ws, _, err := d.DialContext(ctx, u, nil)
	if err != nil {
		return err
	}
	c.mu.Lock()
	c.ws = ws
	sub := proto.ClientMsg{Op: "sub", Store: c.Store, LastSeq: c.lastSeq, HasSeq: c.hasSeq}
	c.mu.Unlock()
	stop := context.AfterFunc(ctx, func() { ws.Close() })
	defer stop()
	defer func() {
		c.mu.Lock()
		c.ws = nil
		c.mu.Unlock()
		ws.Close()
	}()
	if err := c.write(ws, sub); err != nil {
		return err
	}
	c.Connects.Add(1)
	if c.OnConnect != nil {
		c.OnConnect()
	}
	for {
		_, data, err := ws.ReadMessage()
		if err != nil {
			return nil
		}
		now := time.Now()
		var head struct {
			T string `json:"t"`
		}
		if json.Unmarshal(data, &head) != nil {
			continue
		}
		switch head.T {
		case "snapshot":
			var s proto.Snapshot
			if json.Unmarshal(data, &s) != nil {
				continue
			}
			c.Snapshots.Add(1)
			c.mu.Lock()
			c.rooms, c.lastSeq, c.hasSeq = s.Rooms, s.Seq, true
			c.mu.Unlock()
			if c.OnSnapshot != nil {
				c.OnSnapshot(&s)
			}
		case "delta":
			var dl proto.Delta
			if json.Unmarshal(data, &dl) != nil {
				continue
			}
			c.mu.Lock()
			if dl.Seq <= c.lastSeq && c.hasSeq {
				c.mu.Unlock()
				continue // 重复
			}
			if c.Strict && c.hasSeq && dl.Seq != c.lastSeq+1 {
				c.Gaps.Add(1)
			}
			c.lastSeq, c.hasSeq = dl.Seq, true
			if dl.Room != "" && dl.State != nil {
				if c.rooms == nil {
					c.rooms = map[string]*proto.Room{}
				}
				c.rooms[dl.Room] = dl.State
			}
			c.mu.Unlock()
			c.Deltas.Add(1)
			if c.OnDelta != nil {
				c.OnDelta(&dl, now)
			}
		case "err":
			var m proto.ServerMsg
			json.Unmarshal(data, &m)
			c.Errs.Add(1)
			if c.OnErr != nil {
				c.OnErr(m)
			}
		}
	}
}

func (c *Client) write(ws *websocket.Conn, v any) error {
	c.wmu.Lock()
	defer c.wmu.Unlock()
	ws.SetWriteDeadline(time.Now().Add(10 * time.Second))
	return ws.WriteJSON(v)
}

var ErrNotConnected = errors.New("not connected")

func (c *Client) Send(cmd proto.Cmd) error {
	c.mu.Lock()
	ws := c.ws
	c.mu.Unlock()
	if ws == nil {
		return ErrNotConnected
	}
	return c.write(ws, proto.ClientMsg{Op: "cmd", Cmd: &cmd})
}

// Drop 主动断开当前连接（模拟网络抖动），Run 会自动重连并补齐。
func (c *Client) Drop() {
	c.mu.Lock()
	if c.ws != nil {
		c.ws.Close()
	}
	c.mu.Unlock()
}

func (c *Client) LastSeq() uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.lastSeq
}

func (c *Client) Rooms() map[string]proto.Room {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := map[string]proto.Room{}
	for k, v := range c.rooms {
		out[k] = *v
	}
	return out
}
