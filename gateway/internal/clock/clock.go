// Package clock 网关时间：不信系统时间。
//
// 每次与云端成功通信（租约、设备通道）时，用云端返回的服务器时间做锚点（补偿半个往返）；
// 之后"云端时间估算" = 锚点 + 单调时钟流逝（Go 的 time.Since 用单调时钟，系统时间被改也不受影响）。
// 进程启动后从未锚定过（一开机就断网）时退回系统时间，状态里 anchored=false。
package clock

import (
	"crypto/rand"
	"encoding/binary"
	"fmt"
	"sync"
	"time"
)

type Clock struct {
	mu         sync.Mutex
	start      time.Time
	anchorMs   int64
	anchorMono time.Time
	anchored   bool
	fixedMs    int64
}

func New() *Clock { return &Clock{start: time.Now()} }

// At 固定在某一时刻的时钟（按报价时刻结账：应收与顾客看到的一致）；单调时钟读数照常走
func (c *Clock) At(ms int64) *Clock { return &Clock{start: c.start, fixedMs: ms, anchored: true} }

// Anchor 用云端时间锚定；rtt 为本次请求往返时间，按一半补偿。
func (c *Clock) Anchor(serverMs int64, rtt time.Duration) {
	if serverMs <= 0 {
		return
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.anchorMs = serverMs + rtt.Milliseconds()/2
	c.anchorMono = time.Now()
	c.anchored = true
}

// NowMs 估算的云端当前时间（毫秒）
func (c *Clock) NowMs() int64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.fixedMs > 0 {
		return c.fixedMs
	}
	if !c.anchored {
		return time.Now().UnixMilli()
	}
	return c.anchorMs + time.Since(c.anchorMono).Milliseconds()
}

// MonoMs 单调时钟读数（毫秒，自进程启动）
func (c *Clock) MonoMs() int64 { return time.Since(c.start).Milliseconds() }

func (c *Clock) Anchored() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.anchored
}

// NewUUIDv7 单据 / 消息编号：UUIDv7（48 位毫秒时间 + 随机），时间取估算的云端时间。
func NewUUIDv7(ms int64) string {
	var b [16]byte
	if _, err := rand.Read(b[6:]); err != nil {
		panic(err)
	}
	binary.BigEndian.PutUint16(b[0:2], uint16(uint64(ms)>>32))
	binary.BigEndian.PutUint32(b[2:6], uint32(uint64(ms)))
	b[6] = (b[6] & 0x0f) | 0x70
	b[8] = (b[8] & 0x3f) | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:16])
}

// RoomFee 房费（与云端占位实现一致）：分钟向下取整，金额 = 每小时单价 × 分钟 / 60，四舍五入。
// 正式实现：云端与网关执行同一份 CEL 规则（rules-poc/go），见 README「下一步」。
func RoomFee(perHour, startMs, endMs int64) int64 {
	minutes := RoomMinutes(startMs, endMs)
	q := perHour * minutes / 60
	if (perHour*minutes%60)*2 >= 60 {
		q++
	}
	return q
}

func RoomMinutes(startMs, endMs int64) int64 {
	m := (endMs - startMs) / 60000
	if m < 0 {
		return 0
	}
	return m
}
