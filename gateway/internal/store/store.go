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

const schemaVersion = 7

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
-- v2 钟房与包房服务（离线营业的依据；在线时为云端镜像）。ref = 网关本地编号（= 云端幂等键），cloud_id 重放 / 转发后回填
CREATE TABLE IF NOT EXISTS clock_orders(ref TEXT PRIMARY KEY, cloud_id INTEGER, session_ref TEXT NOT NULL,
  cloud_session_id INTEGER, room_id INTEGER, seat_id INTEGER NOT NULL, technician_id INTEGER NOT NULL,
  item_id INTEGER NOT NULL, item_name TEXT NOT NULL, item_price INTEGER NOT NULL, duration_minutes INTEGER NOT NULL,
  dispatch_type TEXT NOT NULL, status TEXT NOT NULL, extension_units INTEGER NOT NULL DEFAULT 0,
  dispatched_at_ms INTEGER NOT NULL, started_at_ms INTEGER, planned_end_ms INTEGER, finished_at_ms INTEGER,
  bill_amount INTEGER, reminded INTEGER NOT NULL DEFAULT 0, offline INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS clock_extensions(ref TEXT PRIMARY KEY, cloud_id INTEGER, order_ref TEXT NOT NULL,
  units INTEGER NOT NULL, amount INTEGER NOT NULL, status TEXT NOT NULL, token_hash TEXT,
  requested_at_ms INTEGER NOT NULL, expires_at_ms INTEGER NOT NULL, resolved_at_ms INTEGER, channel TEXT,
  offline INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS clock_extensions_token ON clock_extensions(token_hash);
CREATE TABLE IF NOT EXISTS tech_rotation(technician_id INTEGER PRIMARY KEY, tech_no TEXT NOT NULL, name TEXT,
  work_status TEXT NOT NULL, queue_at_ms INTEGER NOT NULL, current_order_ref TEXT, skills TEXT NOT NULL DEFAULT '[]');
CREATE TABLE IF NOT EXISTS tech_tokens(token_hash TEXT PRIMARY KEY, technician_id INTEGER NOT NULL, seen_at_ms INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS svc_orders(key TEXT PRIMARY KEY, cloud_id INTEGER, session_ref TEXT NOT NULL,
  cloud_session_id INTEGER, room_id INTEGER, channel TEXT NOT NULL, total INTEGER NOT NULL, lines TEXT NOT NULL,
  remark TEXT, at_ms INTEGER NOT NULL, offline INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS svc_calls(ref TEXT PRIMARY KEY, cloud_id INTEGER, session_ref TEXT NOT NULL,
  cloud_session_id INTEGER, room_id INTEGER, call_type TEXT NOT NULL, note TEXT, status TEXT NOT NULL,
  at_ms INTEGER NOT NULL, done_at_ms INTEGER, offline INTEGER NOT NULL);
-- v3 出品单打印记录（G3）：同一点单幂等键 + 档口只打一张。网关离线本地打印（LOCAL）与云端经设备通道下发的出品单（CLOUD）
-- 先到的打印并登记，后到的识别为已打印、只累加 skipped（在线超时其实已成功、又经网关下单时不出两张）
CREATE TABLE IF NOT EXISTS printed_tickets(order_key TEXT NOT NULL, station TEXT NOT NULL, source TEXT NOT NULL,
  msg_id TEXT, at_ms INTEGER NOT NULL, skipped INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(order_key, station));
-- v3 顾客断网呼叫（G3）的会话索引：同房同类型合并窗口查询
CREATE INDEX IF NOT EXISTS svc_calls_session ON svc_calls(session_ref, call_type, at_ms);
-- v4 员工令牌（只存摘要）：云端校验通过的员工登录令牌，断网时只认近期验过的
CREATE TABLE IF NOT EXISTS staff_tokens(token_hash TEXT PRIMARY KEY, verified_at_ms INTEGER NOT NULL);
-- v5 断网收银（H1）：占用段（房费按段计价，转房 / 并房各成一段；微秒 UTC，未结束为空）、并入会话 → 主会话、可抵扣的定金
CREATE TABLE IF NOT EXISTS session_segments(session_ref TEXT NOT NULL, room_id INTEGER NOT NULL, room_type TEXT NOT NULL,
  start_us INTEGER NOT NULL, end_us INTEGER);
CREATE INDEX IF NOT EXISTS session_segments_ref ON session_segments(session_ref, start_us);
CREATE TABLE IF NOT EXISTS session_merged(cloud_id INTEGER PRIMARY KEY, session_ref TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS session_deposits(reservation_id INTEGER PRIMARY KEY, session_ref TEXT NOT NULL,
  amount INTEGER NOT NULL, applied INTEGER NOT NULL DEFAULT 0);
-- v7 员工断网页（H2）写操作的结果：同一幂等键重复提交返回第一次的结果
CREATE TABLE IF NOT EXISTS staff_requests(idem_key TEXT PRIMARY KEY, user_id INTEGER NOT NULL, path TEXT NOT NULL,
  response TEXT NOT NULL, at_ms INTEGER NOT NULL);
-- 目录缓存（服务项目、技师、菜单）：在线时定期从云端拉取，断网时只读
CREATE TABLE IF NOT EXISTS catalog(kind TEXT PRIMARY KEY, payload TEXT NOT NULL, fetched_at_ms INTEGER NOT NULL);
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
	// 只加列，旧库补上：v3 呼叫渠道（STAFF / GUEST，G3）；v5 会员计价身份、明细的计价类型（冲销行 = 被冲销明细的类型）
	for _, c := range [][3]string{{"svc_calls", "channel", "TEXT"}, {"sessions", "member_id", "INTEGER"},
		{"sessions", "member_ok", "INTEGER NOT NULL DEFAULT 0"}, {"sessions", "member_level", "TEXT NOT NULL DEFAULT ''"},
		{"items", "base_type", "TEXT"}} {
		if err := addColumn(db, c[0], c[1], c[2]); err != nil {
			db.Close()
			return nil, fmt.Errorf("加列：%w", err)
		}
	}
	// v6：占用段所属的并入会话（0 = 主会话），并房时各房分开计价
	if err := addColumn(db, "session_segments", "group_id", "INTEGER NOT NULL DEFAULT 0"); err != nil {
		db.Close()
		return nil, fmt.Errorf("加列：%w", err)
	}
	if _, err := db.Exec(fmt.Sprintf("PRAGMA user_version = %d", schemaVersion)); err != nil {
		db.Close()
		return nil, err
	}
	return db, nil
}

// addColumn 表里没有该列时 ALTER TABLE ADD COLUMN（SQLite 不支持 IF NOT EXISTS）
func addColumn(db *sql.DB, table, column, typ string) error {
	rows, err := db.Query("PRAGMA table_info(" + table + ")")
	if err != nil {
		return err
	}
	found := false
	for rows.Next() {
		var cid, notNull, pk int
		var name, ctype string
		var dflt sql.NullString
		if err := rows.Scan(&cid, &name, &ctype, &notNull, &dflt, &pk); err != nil {
			rows.Close()
			return err
		}
		if name == column {
			found = true
		}
	}
	rows.Close()
	if found {
		return nil
	}
	_, err = db.Exec("ALTER TABLE " + table + " ADD COLUMN " + column + " " + typ)
	return err
}

// B2I bool → 0/1
func B2I(b bool) int {
	if b {
		return 1
	}
	return 0
}
