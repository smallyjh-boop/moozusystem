// Package store 网关本地库（SQLite，纯 Go 驱动 modernc.org/sqlite，可 CGO_ENABLED=0 交叉编译）。
//
// WAL + synchronous=FULL：断电不丢已确认的单据。所有表结构在这里维护（只加不改，版本号见 user_version）。
package store

import (
	"database/sql"
	"fmt"
	"os"
	"path/filepath"

	_ "modernc.org/sqlite"
)

const schemaVersion = 1

const schema = `
-- 收银：会话、明细、收款（本地记账，离线营业的依据）
CREATE TABLE IF NOT EXISTS sessions(ref TEXT PRIMARY KEY, room_id INTEGER NOT NULL, room_type TEXT NOT NULL,
  guest_count INTEGER NOT NULL, status TEXT NOT NULL, cloud_id INTEGER, cloud_bill_id INTEGER,
  opened_at_ms INTEGER NOT NULL, settle_at_ms INTEGER, amount_due INTEGER NOT NULL DEFAULT 0,
  paid INTEGER NOT NULL DEFAULT 0, offline INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS items(key TEXT PRIMARY KEY, session_ref TEXT NOT NULL, item_type TEXT NOT NULL,
  name TEXT NOT NULL, quantity INTEGER NOT NULL, unit_price INTEGER NOT NULL, amount INTEGER NOT NULL,
  at_ms INTEGER NOT NULL, offline INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS payments(key TEXT PRIMARY KEY, session_ref TEXT NOT NULL, method TEXT NOT NULL,
  amount INTEGER NOT NULL, at_ms INTEGER NOT NULL, offline INTEGER NOT NULL);
-- 命令日志：seq 单调（AUTOINCREMENT 不复用）；hash = sha256(prev_hash | seq | payload)，防篡改、防删单
CREATE TABLE IF NOT EXISTS command_log(seq INTEGER PRIMARY KEY AUTOINCREMENT, type TEXT NOT NULL,
  idem_key TEXT NOT NULL UNIQUE, session_ref TEXT NOT NULL, payload TEXT NOT NULL, offline INTEGER NOT NULL,
  lease_token INTEGER, lease_valid INTEGER NOT NULL, state TEXT NOT NULL, result TEXT,
  prev_hash TEXT NOT NULL, hash TEXT NOT NULL);
-- 设备：继电器当前状态（重启后恢复）、待补报的上报（断网缓冲）、已处理的下发事件（按消息 ID 幂等）、已知期望版本
CREATE TABLE IF NOT EXISTS relay_state(device_code TEXT PRIMARY KEY, power INTEGER NOT NULL, changed_at_ms INTEGER NOT NULL,
  source TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS report_outbox(id INTEGER PRIMARY KEY AUTOINCREMENT, device_code TEXT NOT NULL,
  reported TEXT NOT NULL, applied_version INTEGER, changed_at_ms INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS seen_events(msg_id TEXT PRIMARY KEY, device_code TEXT NOT NULL, at_ms INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS known_versions(device_code TEXT PRIMARY KEY, version INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS uplink_outbox(msg_id TEXT PRIMARY KEY, device_code TEXT NOT NULL, type TEXT NOT NULL,
  payload TEXT NOT NULL);
`

// Open 打开（必要时创建）dataDir/gateway.db
func Open(dataDir string) (*sql.DB, error) {
	if err := os.MkdirAll(dataDir, 0o750); err != nil {
		return nil, err
	}
	path := filepath.Join(dataDir, "gateway.db")
	db, err := sql.Open("sqlite", "file:"+path+"?_pragma=journal_mode(WAL)&_pragma=synchronous(FULL)&_pragma=busy_timeout(5000)")
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(1) // SQLite 单写者；网关并发很低
	if _, err := db.Exec(schema); err != nil {
		db.Close()
		return nil, fmt.Errorf("建表：%w", err)
	}
	if _, err := db.Exec(fmt.Sprintf("PRAGMA user_version = %d", schemaVersion)); err != nil {
		db.Close()
		return nil, err
	}
	return db, nil
}

// B2I bool → 0/1
func B2I(b bool) int {
	if b {
		return 1
	}
	return 0
}
