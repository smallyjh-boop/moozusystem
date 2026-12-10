// Package lease 门店租约（fencing token）：网关在线时也一直持有（断网那一刻已来不及获取），
// 每 heartbeat 续约；断网超过 TTL 本地判断过期（之后的离线单据标记 lease_valid=0）；
// 恢复后续约被拒 → 重新获取新令牌 → 重放 → 交还 → 延迟后重新获取回到常态。
package lease

import (
	"encoding/json"
	"errors"
	"strconv"
	"sync"
	"time"

	"moozu/gateway/internal/cloud"
)

type view struct {
	Holder       string `json:"holder"`
	GatewayID    string `json:"gatewayId"`
	Token        int64  `json:"token"`
	TTLMs        int64  `json:"ttlMs"`
	ServerTimeMs int64  `json:"serverTimeMs"`
}

// Manager 租约状态机（并发安全）
type Manager struct {
	mu             sync.Mutex
	cloud          *cloud.Client
	log            func(format string, a ...any)
	reacquireDelay time.Duration

	have         bool
	token        int64
	ttl          time.Duration
	lastRenewOK  time.Time
	reacquireAt  time.Time
	localExpired bool
	last         *view
}

func New(c *cloud.Client, reacquireDelay time.Duration, log func(string, ...any)) *Manager {
	return &Manager{cloud: c, reacquireDelay: reacquireDelay, log: log, ttl: 30 * time.Second}
}

// Tick 一次心跳：本地过期判断 → 续约 / 获取
func (m *Manager) Tick() {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.have && !m.localExpired && time.Since(m.lastRenewOK) > m.ttl {
		m.localExpired = true
		m.log("本地判断租约已过期（单调时钟超过 %v 未续约成功）：之后的离线单据标记 lease_valid=0", m.ttl)
	}
	if !m.cloud.NetUp() {
		return
	}
	if m.have {
		data, rtt, err := m.cloud.Call("POST", "/edge/lease/renew", true, m.tokenStr(), nil)
		switch {
		case err == nil:
			m.onLease(data, rtt)
		case errors.Is(err, cloud.ErrOffline):
			return
		case cloud.Code(err) == cloud.CodeLeaseTokenStale:
			m.log("续约被拒（令牌 %d 已失效：租约已被云端收回）", m.token)
			m.have = false
		default:
			m.log("续约失败：%v", err)
			return
		}
	}
	if !m.have && time.Now().After(m.reacquireAt) {
		_ = m.acquireLocked()
	}
}

// Acquire 立即获取（重放前确保持有）
func (m *Manager) Acquire() error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.have {
		return nil
	}
	return m.acquireLocked()
}

func (m *Manager) acquireLocked() error {
	data, rtt, err := m.cloud.Call("POST", "/edge/lease/acquire", true, "", nil)
	if err != nil {
		if !errors.Is(err, cloud.ErrOffline) {
			m.log("获取租约失败：%v", err)
		}
		return err
	}
	old := m.token
	m.onLease(data, rtt)
	m.have = true
	m.log("获取租约成功：token %d（之前 %d）", m.token, old)
	return nil
}

func (m *Manager) onLease(data json.RawMessage, rtt time.Duration) {
	var v view
	_ = json.Unmarshal(data, &v)
	m.last = &v
	m.token = v.Token
	if v.TTLMs > 0 {
		m.ttl = time.Duration(v.TTLMs) * time.Millisecond
	}
	m.lastRenewOK = time.Now()
	m.localExpired = false
	m.cloud.Clock.Anchor(v.ServerTimeMs, rtt)
}

// Release 交还云端（离线单据全部同步后）；delay 后重新获取
func (m *Manager) Release() {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.have {
		return
	}
	if _, _, err := m.cloud.Call("POST", "/edge/lease/release", true, m.tokenStr(), nil); err != nil {
		m.log("交还租约失败：%v", err)
		return
	}
	m.log("离线单据已全部同步，交还租约（token %d 作废）；%v 后重新获取", m.token, m.reacquireDelay)
	m.have = false
	m.reacquireAt = time.Now().Add(m.reacquireDelay)
}

// Invalidate 云端返回令牌失效（转发 / 上传时）
func (m *Manager) Invalidate(reason string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.have {
		m.log("租约令牌失效：%s", reason)
	}
	m.have = false
}

// Token 当前令牌（不持有时为空串）
func (m *Manager) Token() string {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.tokenStr()
}

func (m *Manager) tokenStr() string {
	if !m.have {
		return ""
	}
	return strconv.FormatInt(m.token, 10)
}

// Have 是否持有；Valid 持有且本地未判断过期
func (m *Manager) Have() bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.have
}

func (m *Manager) Snapshot() (have bool, token int64, valid bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.have, m.token, m.have && !m.localExpired
}

func (m *Manager) Status() map[string]any {
	m.mu.Lock()
	defer m.mu.Unlock()
	return map[string]any{"haveLease": m.have, "token": m.token, "locallyExpired": m.localExpired,
		"ttlMs": m.ttl.Milliseconds(), "last": m.last}
}
