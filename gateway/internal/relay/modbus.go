package relay

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
	"time"
)

// ModbusTCP 继电器驱动：Modbus TCP 写单个线圈（功能码 0x05）合闸 / 分闸，读线圈（0x01）回读状态。
//
// 常见的网口继电器模块、RS485 转以太网网关（透传 Modbus TCP）都支持。一个包房一路继电器 = 一个线圈地址；
// 多路模块的每一路在配置里各占一个设备编号（同一地址、不同 Coil）。
//
// 连接复用（多数模块只允许少量并发连接）；任一请求失败就关掉连接，下次重连。失败按 Retries 重试，
// Verify 时写完再读回线圈确认（有的模块写成功但继电器未动作，读回不一致视为失败）。
type ModbusTCP struct {
	// Addr 模块地址，如 192.168.1.60:502（不带端口时补 502）
	Addr string
	// UnitID 从站地址（经 RS485 网关时是 485 总线上的站号；纯网口模块一般 1 或 255）
	UnitID byte
	// Coil 线圈地址（协议地址，从 0 开始；说明书写 00001 的就是 0）
	Coil uint16
	// Timeout 连接与单次请求超时（默认 2 秒）
	Timeout time.Duration
	// Retries 失败后再试的次数（默认 2）
	Retries int
	// RetryDelay 重试间隔（默认 200 毫秒）
	RetryDelay time.Duration
	// Verify 写后读回确认
	Verify bool

	mu   sync.Mutex
	conn net.Conn
	tid  uint16
}

// Modbus 异常（从站返回功能码 | 0x80）
type ModbusException struct {
	Function byte
	Code     byte
}

func (e *ModbusException) Error() string {
	return fmt.Sprintf("Modbus 异常响应：功能码 0x%02x，异常码 %d", e.Function, e.Code)
}

const (
	fnReadCoils       = 0x01
	fnWriteSingleCoil = 0x05
	// DefaultModbusPort Modbus TCP 端口
	DefaultModbusPort = "502"
)

func (m *ModbusTCP) addr() string {
	if _, _, err := net.SplitHostPort(m.Addr); err != nil {
		return net.JoinHostPort(m.Addr, DefaultModbusPort)
	}
	return m.Addr
}

func (m *ModbusTCP) timeout() time.Duration {
	if m.Timeout <= 0 {
		return 2 * time.Second
	}
	return m.Timeout
}

func (m *ModbusTCP) retryDelay() time.Duration {
	if m.RetryDelay <= 0 {
		return 200 * time.Millisecond
	}
	return m.RetryDelay
}

// Set 合闸（写线圈 0xFF00）/ 分闸（0x0000）
func (m *ModbusTCP) Set(on bool) error {
	return m.withRetry(func() error {
		if err := m.writeCoil(on); err != nil {
			return err
		}
		if !m.Verify {
			return nil
		}
		got, err := m.readCoil()
		if err != nil {
			return err
		}
		if got != on {
			return fmt.Errorf("写后读回不一致：期望 %v，实际 %v", on, got)
		}
		return nil
	})
}

// Read 读线圈当前状态
func (m *ModbusTCP) Read() (bool, error) {
	var v bool
	err := m.withRetry(func() error {
		var err error
		v, err = m.readCoil()
		return err
	})
	return v, err
}

// Healthy 能读到线圈状态（只试一次，不重试）
func (m *ModbusTCP) Healthy() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	_, err := m.readCoil()
	if err != nil {
		m.closeLocked()
	}
	return err == nil
}

// Close 关闭连接
func (m *ModbusTCP) Close() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.closeLocked()
}

func (m *ModbusTCP) withRetry(op func() error) error {
	if m.Addr == "" {
		return errors.New("Modbus 继电器地址为空")
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	var last error
	for attempt := 0; attempt <= m.Retries; attempt++ {
		if attempt > 0 {
			time.Sleep(m.retryDelay())
		}
		if last = op(); last == nil {
			return nil
		}
		var ex *ModbusException
		if errors.As(last, &ex) && ex.Code != 6 {
			// 从站明确拒绝（非法地址等）：重试也没用；6 = 从站忙，可重试
			break
		}
		m.closeLocked()
	}
	return fmt.Errorf("Modbus 继电器 %s 线圈 %d：%w", m.addr(), m.Coil, last)
}

func (m *ModbusTCP) closeLocked() {
	if m.conn != nil {
		_ = m.conn.Close()
		m.conn = nil
	}
}

func (m *ModbusTCP) writeCoil(on bool) error {
	pdu := make([]byte, 5)
	pdu[0] = fnWriteSingleCoil
	binary.BigEndian.PutUint16(pdu[1:3], m.Coil)
	if on {
		binary.BigEndian.PutUint16(pdu[3:5], 0xFF00)
	}
	resp, err := m.request(pdu)
	if err != nil {
		return err
	}
	// 正常响应原样回显请求
	if len(resp) != 5 || string(resp) != string(pdu) {
		return fmt.Errorf("写线圈响应不符：% x", resp)
	}
	return nil
}

func (m *ModbusTCP) readCoil() (bool, error) {
	pdu := make([]byte, 5)
	pdu[0] = fnReadCoils
	binary.BigEndian.PutUint16(pdu[1:3], m.Coil)
	binary.BigEndian.PutUint16(pdu[3:5], 1)
	resp, err := m.request(pdu)
	if err != nil {
		return false, err
	}
	if len(resp) < 3 || resp[0] != fnReadCoils || resp[1] < 1 || len(resp) != 2+int(resp[1]) {
		return false, fmt.Errorf("读线圈响应不符：% x", resp)
	}
	return resp[2]&0x01 == 1, nil
}

// request 发一个 PDU，返回响应 PDU（调用方持有 m.mu）
func (m *ModbusTCP) request(pdu []byte) ([]byte, error) {
	if m.conn == nil {
		c, err := net.DialTimeout("tcp", m.addr(), m.timeout())
		if err != nil {
			return nil, err
		}
		m.conn = c
	}
	m.tid++
	adu := make([]byte, 7+len(pdu))
	binary.BigEndian.PutUint16(adu[0:2], m.tid)
	binary.BigEndian.PutUint16(adu[2:4], 0) // 协议标识 0 = Modbus
	binary.BigEndian.PutUint16(adu[4:6], uint16(1+len(pdu)))
	adu[6] = m.UnitID
	copy(adu[7:], pdu)
	if err := m.conn.SetDeadline(time.Now().Add(m.timeout())); err != nil {
		return nil, err
	}
	if _, err := m.conn.Write(adu); err != nil {
		return nil, err
	}
	for {
		head := make([]byte, 7)
		if _, err := io.ReadFull(m.conn, head); err != nil {
			return nil, err
		}
		n := int(binary.BigEndian.Uint16(head[4:6]))
		if n < 2 || n > 254 {
			return nil, fmt.Errorf("Modbus 响应长度非法：%d", n)
		}
		body := make([]byte, n-1)
		if _, err := io.ReadFull(m.conn, body); err != nil {
			return nil, err
		}
		if binary.BigEndian.Uint16(head[0:2]) != m.tid {
			// 上一次超时请求的迟到响应：丢弃，继续读本次的
			continue
		}
		if binary.BigEndian.Uint16(head[2:4]) != 0 || head[6] != m.UnitID {
			return nil, fmt.Errorf("Modbus 响应头不符：% x", head)
		}
		if body[0] == pdu[0]|0x80 {
			code := byte(0)
			if len(body) > 1 {
				code = body[1]
			}
			return nil, &ModbusException{Function: pdu[0], Code: code}
		}
		return body, nil
	}
}
