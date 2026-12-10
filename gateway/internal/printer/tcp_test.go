package printer

import (
	"bytes"
	"io"
	"net"
	"testing"
	"time"
)

// fakePrinter 本地假网络打印机：每个连接读到 EOF，收到的字节发到通道；status 非 0 时回应 DLE EOT 查询
func fakePrinter(t *testing.T, status byte) (net.Listener, chan []byte) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	got := make(chan []byte, 10)
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func(c net.Conn) {
				defer c.Close()
				if status != 0 {
					q := make([]byte, 3)
					if _, err := io.ReadFull(c, q); err != nil {
						return
					}
					if bytes.Equal(q, dleEot1) {
						_, _ = c.Write([]byte{status})
					}
					got <- q
					return
				}
				b, _ := io.ReadAll(c)
				got <- b
			}(c)
		}
	}()
	return ln, got
}

func TestTCPPrintWritesRawEscPos(t *testing.T) {
	ln, got := fakePrinter(t, 0)
	p := &TCP{Addr: ln.Addr().String(), Timeout: time.Second}
	data := Encode(Job{MsgID: "m9", Title: "出品单", Lines: []string{"V301 啤酒 x2"}})
	if err := p.Print(data); err != nil {
		t.Fatal(err)
	}
	select {
	case b := <-got:
		if !bytes.Equal(b, data) {
			t.Fatalf("打印机收到的字节与 ESC/POS 编码不一致：% x", b)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("打印机没收到数据")
	}
	if !p.Healthy() {
		t.Fatal("可连接即健康")
	}
}

func TestTCPPrintRetriesThenFails(t *testing.T) {
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	addr := ln.Addr().String()
	ln.Close()
	p := &TCP{Addr: addr, Timeout: 200 * time.Millisecond, Retries: 2, RetryDelay: 5 * time.Millisecond}
	start := time.Now()
	if err := p.Print([]byte("x")); err == nil {
		t.Fatal("不可达应失败")
	}
	if time.Since(start) < 10*time.Millisecond {
		t.Fatal("应按间隔重试")
	}
	if p.Healthy() {
		t.Fatal("不可达不健康")
	}
}

func TestTCPStatusQuery(t *testing.T) {
	ln, got := fakePrinter(t, 0x12) // 0x12 = 正常在线
	p := &TCP{Addr: ln.Addr().String(), Timeout: time.Second, StatusQuery: true}
	ok, st := p.Status()
	if !ok || st != 0x12 {
		t.Fatalf("在线：%v %x", ok, st)
	}
	if q := <-got; !bytes.Equal(q, []byte{0x10, 0x04, 0x01}) {
		t.Fatalf("应发送 DLE EOT 1：% x", q)
	}
	ln2, _ := fakePrinter(t, 0x1a) // bit3 脱机（开盖 / 缺纸）
	p2 := &TCP{Addr: ln2.Addr().String(), Timeout: time.Second, StatusQuery: true}
	if p2.Healthy() {
		t.Fatal("脱机应不健康")
	}
}

func TestTCPDefaultPort(t *testing.T) {
	if (&TCP{Addr: "192.168.1.50"}).addr() != "192.168.1.50:9100" {
		t.Fatal("应补 9100 端口")
	}
}
