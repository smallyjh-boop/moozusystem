package relay

import (
	"bytes"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"sync"
	"testing"
	"time"
)

// fakeModbus 本地假 Modbus TCP 从站：记录收到的请求 ADU，按线圈表应答
type fakeModbus struct {
	t        *testing.T
	ln       net.Listener
	mu       sync.Mutex
	coils    map[uint16]bool
	requests [][]byte
	// dropFirst 前 N 个请求读到后不回应直接断开（演练超时 / 断线重试）
	dropFirst int
	// ignoreWrite 写线圈回显成功但不改线圈（演练写后读回不一致）
	ignoreWrite bool
	// exception 非 0 时对所有请求回异常码
	exception byte
	conns     int
}

func newFakeModbus(t *testing.T) *fakeModbus {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	f := &fakeModbus{t: t, ln: ln, coils: map[uint16]bool{}}
	go f.serve()
	t.Cleanup(func() { ln.Close() })
	return f
}

func (f *fakeModbus) serve() {
	for {
		c, err := f.ln.Accept()
		if err != nil {
			return
		}
		f.mu.Lock()
		f.conns++
		f.mu.Unlock()
		go f.handle(c)
	}
}

func (f *fakeModbus) handle(c net.Conn) {
	defer c.Close()
	for {
		head := make([]byte, 7)
		if _, err := io.ReadFull(c, head); err != nil {
			return
		}
		n := int(binary.BigEndian.Uint16(head[4:6]))
		pdu := make([]byte, n-1)
		if _, err := io.ReadFull(c, pdu); err != nil {
			return
		}
		f.mu.Lock()
		f.requests = append(f.requests, append(append([]byte{}, head...), pdu...))
		drop := f.dropFirst > 0
		if drop {
			f.dropFirst--
		}
		var resp []byte
		addr := binary.BigEndian.Uint16(pdu[1:3])
		switch {
		case f.exception != 0:
			resp = []byte{pdu[0] | 0x80, f.exception}
		case pdu[0] == fnWriteSingleCoil:
			if !f.ignoreWrite {
				f.coils[addr] = binary.BigEndian.Uint16(pdu[3:5]) == 0xFF00
			}
			resp = append([]byte{}, pdu...)
		case pdu[0] == fnReadCoils:
			b := byte(0)
			if f.coils[addr] {
				b = 1
			}
			resp = []byte{fnReadCoils, 1, b}
		default:
			resp = []byte{pdu[0] | 0x80, 1}
		}
		f.mu.Unlock()
		if drop {
			return
		}
		out := make([]byte, 7+len(resp))
		copy(out, head[:4])
		binary.BigEndian.PutUint16(out[4:6], uint16(1+len(resp)))
		out[6] = head[6]
		copy(out[7:], resp)
		if _, err := c.Write(out); err != nil {
			return
		}
	}
}

func (f *fakeModbus) snapshot() ([][]byte, map[uint16]bool, int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	cp := map[uint16]bool{}
	for k, v := range f.coils {
		cp[k] = v
	}
	return append([][]byte{}, f.requests...), cp, f.conns
}

func TestModbusWriteCoilByteStream(t *testing.T) {
	f := newFakeModbus(t)
	d := &ModbusTCP{Addr: f.ln.Addr().String(), UnitID: 7, Coil: 3, Timeout: time.Second}
	defer d.Close()
	if err := d.Set(true); err != nil {
		t.Fatal(err)
	}
	if err := d.Set(false); err != nil {
		t.Fatal(err)
	}
	reqs, coils, conns := f.snapshot()
	// 事务号 1、协议 0、长度 6、站号 7、功能码 05、地址 0003、值 FF00
	want1 := []byte{0x00, 0x01, 0x00, 0x00, 0x00, 0x06, 0x07, 0x05, 0x00, 0x03, 0xFF, 0x00}
	want2 := []byte{0x00, 0x02, 0x00, 0x00, 0x00, 0x06, 0x07, 0x05, 0x00, 0x03, 0x00, 0x00}
	if len(reqs) != 2 || !bytes.Equal(reqs[0], want1) || !bytes.Equal(reqs[1], want2) {
		t.Fatalf("请求字节流不符：% x", reqs)
	}
	if coils[3] {
		t.Fatal("最后应为分闸")
	}
	if conns != 1 {
		t.Fatalf("应复用连接，实际 %d 个", conns)
	}
}

func TestModbusReadCoilAndHealthy(t *testing.T) {
	f := newFakeModbus(t)
	f.coils[0] = true
	d := &ModbusTCP{Addr: f.ln.Addr().String(), UnitID: 1, Coil: 0, Timeout: time.Second}
	defer d.Close()
	on, err := d.Read()
	if err != nil || !on {
		t.Fatalf("读线圈：%v %v", on, err)
	}
	reqs, _, _ := f.snapshot()
	want := []byte{0x00, 0x01, 0x00, 0x00, 0x00, 0x06, 0x01, 0x01, 0x00, 0x00, 0x00, 0x01}
	if !bytes.Equal(reqs[0], want) {
		t.Fatalf("读线圈请求：% x", reqs[0])
	}
	if !d.Healthy() {
		t.Fatal("应可达")
	}
	f.ln.Close()
	d.Close()
	if d.Healthy() {
		t.Fatal("从站关闭后不可达")
	}
}

func TestModbusRetryAfterTimeoutAndVerify(t *testing.T) {
	f := newFakeModbus(t)
	f.dropFirst = 1
	d := &ModbusTCP{Addr: f.ln.Addr().String(), UnitID: 1, Coil: 5, Timeout: 300 * time.Millisecond,
		Retries: 2, RetryDelay: 10 * time.Millisecond, Verify: true}
	defer d.Close()
	if err := d.Set(true); err != nil {
		t.Fatal(err)
	}
	reqs, coils, conns := f.snapshot()
	// 第 1 个写请求被丢弃 → 重连后写 + 读回
	if !coils[5] || len(reqs) != 3 || reqs[2][7] != fnReadCoils || conns != 2 {
		t.Fatalf("重试与读回：coils=%v reqs=%d conns=%d", coils, len(reqs), conns)
	}

	// 写后读回不一致 → 重试用尽后失败
	f.mu.Lock()
	f.ignoreWrite = true
	f.mu.Unlock()
	if err := d.Set(false); err == nil {
		t.Fatal("读回不一致应失败")
	}
}

func TestModbusExceptionNotRetried(t *testing.T) {
	f := newFakeModbus(t)
	f.exception = 2 // 非法数据地址
	d := &ModbusTCP{Addr: f.ln.Addr().String(), UnitID: 1, Coil: 99, Timeout: time.Second, Retries: 3,
		RetryDelay: time.Millisecond}
	defer d.Close()
	err := d.Set(true)
	var ex *ModbusException
	if !errors.As(err, &ex) || ex.Code != 2 || ex.Function != fnWriteSingleCoil {
		t.Fatalf("应返回异常码 2：%v", err)
	}
	reqs, _, _ := f.snapshot()
	if len(reqs) != 1 {
		t.Fatalf("明确拒绝不应重试，实际 %d 次", len(reqs))
	}
}

func TestModbusUnreachable(t *testing.T) {
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	addr := ln.Addr().String()
	ln.Close()
	d := &ModbusTCP{Addr: addr, Timeout: 200 * time.Millisecond, Retries: 1, RetryDelay: time.Millisecond}
	if err := d.Set(true); err == nil {
		t.Fatal("不可达应失败")
	}
	if d.Healthy() {
		t.Fatal("不可达不健康")
	}
}

func TestModbusDefaultPort(t *testing.T) {
	if (&ModbusTCP{Addr: "10.0.0.8"}).addr() != "10.0.0.8:502" {
		t.Fatal("应补 502 端口")
	}
}
