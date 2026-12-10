// Package relay 包房继电器（通电控制，防飞单）：驱动接口 + 模拟继电器 + 按包房管理。
package relay

import (
	"database/sql"
	"errors"
	"fmt"
	"sync"

	"moozu/gateway/internal/store"
)

// Driver 继电器驱动。真实实现（RS485 Modbus / GPIO / 智能插座局域网接口）实现这个接口即可。
type Driver interface {
	// Set 合闸 / 分闸；返回错误表示执行失败（云端对账会重发）
	Set(on bool) error
	// Healthy 驱动是否可达（用于向云端报"下级在线"）
	Healthy() bool
}

// Sim 模拟继电器：内存状态；FailFirst > 0 时前 N 次执行失败（演练对账重发）
type Sim struct {
	mu        sync.Mutex
	on        bool
	failFirst int
	Calls     int
}

func NewSim(failFirst int) *Sim { return &Sim{failFirst: failFirst} }

func (s *Sim) Set(on bool) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Calls++
	if s.failFirst > 0 {
		s.failFirst--
		return errors.New("模拟继电器执行失败")
	}
	s.on = on
	return nil
}

func (s *Sim) Healthy() bool { return true }

func (s *Sim) On() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.on
}

// State 继电器当前状态
type State struct {
	DeviceCode  string `json:"deviceCode"`
	RoomID      int64  `json:"roomId"`
	Power       bool   `json:"power"`
	ChangedAtMs int64  `json:"changedAtMs"`
	// Source 最近一次改变的来源：CLOUD（云端期望）/ LOCAL（网关本地收银，离线时的本地权威）
	Source string `json:"source"`
}

// Change 状态变化通知（用于向云端上报 / 断网缓冲）
type Change struct {
	DeviceCode     string
	Power          bool
	ChangedAtMs    int64
	AppliedVersion *int64
}

// Manager 按设备编号 / 包房管理继电器；状态持久化在 relay_state（重启后恢复，不误合闸）
type Manager struct {
	mu       sync.Mutex
	db       *sql.DB
	drivers  map[string]Driver
	rooms    map[int64][]string
	states   map[string]*State
	onChange func(Change)
}

func NewManager(db *sql.DB, onChange func(Change)) *Manager {
	return &Manager{db: db, drivers: map[string]Driver{}, rooms: map[int64][]string{}, states: map[string]*State{},
		onChange: onChange}
}

// Add 注册继电器；从本地库恢复上次状态并重新下发到驱动（断电重启后与记录一致）
func (m *Manager) Add(code string, roomID int64, d Driver) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.drivers[code] = d
	m.rooms[roomID] = append(m.rooms[roomID], code)
	st := &State{DeviceCode: code, RoomID: roomID, Source: "INIT"}
	var power int
	if err := m.db.QueryRow(`SELECT power, changed_at_ms, source FROM relay_state WHERE device_code=?`, code).
		Scan(&power, &st.ChangedAtMs, &st.Source); err == nil {
		st.Power = power == 1
		_ = d.Set(st.Power)
	}
	m.states[code] = st
}

// Codes 所有继电器编号
func (m *Manager) Codes() []string {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]string, 0, len(m.drivers))
	for c := range m.drivers {
		out = append(out, c)
	}
	return out
}

func (m *Manager) Has(code string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	_, ok := m.drivers[code]
	return ok
}

// Healthy 驱动可达的继电器
func (m *Manager) Healthy() []string {
	m.mu.Lock()
	defer m.mu.Unlock()
	var out []string
	for c, d := range m.drivers {
		if d.Healthy() {
			out = append(out, c)
		}
	}
	return out
}

// Apply 执行一个继电器；状态没变也会对驱动再下发一次（对账重发时纠正被手动拨动的继电器），但只有变化才通知上报，
// 除非 forceReport（云端期望版本推进时需要回报已应用的版本）。
func (m *Manager) Apply(code string, on bool, atMs int64, source string, appliedVersion *int64, forceReport bool) error {
	m.mu.Lock()
	d, ok := m.drivers[code]
	st := m.states[code]
	m.mu.Unlock()
	if !ok {
		return fmt.Errorf("未知继电器：%s", code)
	}
	if err := d.Set(on); err != nil {
		return err
	}
	m.mu.Lock()
	changed := st.Power != on || st.Source == "INIT"
	if changed {
		st.Power, st.ChangedAtMs = on, atMs
	}
	st.Source = source
	snapshot := *st
	m.mu.Unlock()
	if _, err := m.db.Exec(`INSERT INTO relay_state(device_code, power, changed_at_ms, source) VALUES(?,?,?,?)
		ON CONFLICT(device_code) DO UPDATE SET power=excluded.power, changed_at_ms=excluded.changed_at_ms, source=excluded.source`,
		code, store.B2I(snapshot.Power), snapshot.ChangedAtMs, snapshot.Source); err != nil {
		return err
	}
	if (changed || forceReport) && m.onChange != nil {
		m.onChange(Change{DeviceCode: code, Power: on, ChangedAtMs: snapshot.ChangedAtMs, AppliedVersion: appliedVersion})
	}
	return nil
}

// SetRoom 本地收银驱动的通电 / 断电（开台、离线结账）：该包房所有继电器
func (m *Manager) SetRoom(roomID int64, on bool, atMs int64) []error {
	m.mu.Lock()
	codes := append([]string(nil), m.rooms[roomID]...)
	m.mu.Unlock()
	var errs []error
	for _, c := range codes {
		if err := m.Apply(c, on, atMs, "LOCAL", nil, false); err != nil {
			errs = append(errs, err)
		}
	}
	return errs
}

// States 快照
func (m *Manager) States() map[string]State {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := map[string]State{}
	for c, s := range m.states {
		out[c] = *s
	}
	return out
}
