package pos

import (
	"errors"
	"time"

	"moozu/gateway/internal/cloud"
)

const (
	staffRecheck   = 10 * time.Minute // 在线时多久重新向云端核对一次（离职 / 踢下线后最多再用这么久）
	staffOfflineOK = 24 * time.Hour   // 断网时认多久以内验过的令牌
)

// StaffTokenOK 是不是云端认可的员工令牌：在线向云端核对（员工才有权限的只读接口）并记下摘要；断网只认近期验过的
func (p *POS) StaffTokenOK(bearer string) bool {
	if bearer == "" {
		return false
	}
	hash := sha256Hex(bearer)
	var at int64
	_ = p.db.QueryRow(`SELECT verified_at_ms FROM staff_tokens WHERE token_hash=?`, hash).Scan(&at)
	age := time.Duration(p.clock.NowMs()-at) * time.Millisecond
	recent := at > 0 && age < staffOfflineOK
	if at > 0 && age < staffRecheck {
		return true
	}
	if !p.cloud.Reachable() {
		return recent
	}
	for _, path := range []string{"/clock/board", "/service/call/active"} {
		_, _, err := p.cloud.CallAs(bearer, "GET", path, false, "", nil)
		if err == nil {
			_, _ = p.db.Exec(`INSERT INTO staff_tokens(token_hash, verified_at_ms) VALUES(?,?)
				ON CONFLICT(token_hash) DO UPDATE SET verified_at_ms=excluded.verified_at_ms`, hash, p.clock.NowMs())
			return true
		}
		if errors.Is(err, cloud.ErrOffline) {
			return recent
		}
	}
	_, _ = p.db.Exec(`DELETE FROM staff_tokens WHERE token_hash=?`, hash)
	return false
}
