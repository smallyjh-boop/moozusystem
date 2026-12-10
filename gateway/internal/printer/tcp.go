package printer

import (
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
	"time"
)

// TCP 网络打印机驱动：ESC/POS 原始字节直接写到打印机的 9100 端口（RAW / JetDirect）。
//
// 每次打印新建连接、写完关闭（打印机一般只接受一个连接，长连接会挡住其他收银台）；
// 连接或写入失败按 Retries 重试（间隔 RetryDelay），全部失败返回错误（云端对账 / 业务侧重发）。
// 注意：重试发生在"写了一部分后断开"时可能重复打印半张小票，这是 RAW 协议本身的限制。
type TCP struct {
	// Addr 打印机地址，如 192.168.1.50:9100（不带端口时补 9100）
	Addr string
	// Timeout 连接与写入超时（默认 5 秒）
	Timeout time.Duration
	// Retries 失败后再试的次数（默认 0）
	Retries int
	// RetryDelay 重试间隔（默认 500 毫秒）
	RetryDelay time.Duration
	// StatusQuery Healthy 时发送 DLE EOT 1 查询实时状态（打印机不回应时视为不可达）；false 只检查能否连上
	StatusQuery bool

	mu sync.Mutex // 同一台打印机串行打印，避免两张小票交错
}

// DefaultPort 网络打印机 RAW 端口
const DefaultPort = "9100"

// dleEot1 实时状态查询（打印机状态）：回一个字节，bit3（0x08）= 脱机
var dleEot1 = []byte{0x10, 0x04, 0x01}

func (p *TCP) addr() string {
	if _, _, err := net.SplitHostPort(p.Addr); err != nil {
		return net.JoinHostPort(p.Addr, DefaultPort)
	}
	return p.Addr
}

func (p *TCP) timeout() time.Duration {
	if p.Timeout <= 0 {
		return 5 * time.Second
	}
	return p.Timeout
}

func (p *TCP) retryDelay() time.Duration {
	if p.RetryDelay <= 0 {
		return 500 * time.Millisecond
	}
	return p.RetryDelay
}

// Print 把 ESC/POS 字节写到打印机
func (p *TCP) Print(data []byte) error {
	if p.Addr == "" {
		return errors.New("网络打印机地址为空")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	var last error
	for attempt := 0; attempt <= p.Retries; attempt++ {
		if attempt > 0 {
			time.Sleep(p.retryDelay())
		}
		if last = p.printOnce(data); last == nil {
			return nil
		}
	}
	return fmt.Errorf("网络打印机 %s 打印失败（共 %d 次）：%w", p.addr(), p.Retries+1, last)
}

func (p *TCP) printOnce(data []byte) error {
	conn, err := net.DialTimeout("tcp", p.addr(), p.timeout())
	if err != nil {
		return err
	}
	defer conn.Close()
	if err := conn.SetWriteDeadline(time.Now().Add(p.timeout())); err != nil {
		return err
	}
	for off := 0; off < len(data); {
		n, err := conn.Write(data[off:])
		if err != nil {
			return err
		}
		off += n
	}
	// 半关闭写方向，让打印机知道数据结束（部分型号据此立即出纸）
	if tc, ok := conn.(*net.TCPConn); ok {
		_ = tc.CloseWrite()
	}
	return nil
}

// Healthy 打印机可达；StatusQuery 时还要求实时状态不是脱机
func (p *TCP) Healthy() bool {
	ok, _ := p.Status()
	return ok
}

// Status 查询打印机：可达且（StatusQuery 时）未脱机返回 true；第二个返回值是状态字节（未查询时为 0）
func (p *TCP) Status() (bool, byte) {
	if p.Addr == "" {
		return false, 0
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	t := p.timeout()
	if t > 2*time.Second {
		t = 2 * time.Second
	}
	conn, err := net.DialTimeout("tcp", p.addr(), t)
	if err != nil {
		return false, 0
	}
	defer conn.Close()
	if !p.StatusQuery {
		return true, 0
	}
	_ = conn.SetDeadline(time.Now().Add(t))
	if _, err := conn.Write(dleEot1); err != nil {
		return false, 0
	}
	b := make([]byte, 1)
	if _, err := io.ReadFull(conn, b); err != nil {
		return false, 0
	}
	return b[0]&0x08 == 0, b[0]
}
