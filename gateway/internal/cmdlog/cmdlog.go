// Package cmdlog 网关命令日志：单调序号 + 哈希链（防篡改、防删单），离线命令按序重放的依据。
//
// hash(n) = sha256(hash(n-1) | seq | payload)。与业务记账在同一事务写入，保证"记了账就有日志"。
package cmdlog

import (
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"strconv"
	"strings"

	"moozu/gateway/internal/store"
)

// 命令状态
const (
	Pending  = "PENDING"  // 离线产生、待重放
	Synced   = "SYNCED"   // 在线转发成功 / 重放成功
	Rejected = "REJECTED" // 云端拒绝，需人工处理
)

// Command 网关命令（与后端 EdgeSyncService.Command 字段一致）
type Command struct {
	Seq               int64  `json:"seq"`
	Type              string `json:"type"`
	IdempotencyKey    string `json:"idempotencyKey"`
	SessionRef        string `json:"sessionRef"`
	Offline           bool   `json:"offline"`
	MonoMs            int64  `json:"monoMs"`
	OccurredAtMs      int64  `json:"occurredAtMs"`
	RoomID            int64  `json:"roomId,omitempty"`
	GuestCount        int    `json:"guestCount,omitempty"`
	ItemType          string `json:"itemType,omitempty"`
	Name              string `json:"name,omitempty"`
	Quantity          int    `json:"quantity,omitempty"`
	UnitPrice         *int64 `json:"unitPrice,omitempty"`
	ExpectedAmountDue *int64 `json:"expectedAmountDue,omitempty"`
	Method            string `json:"method,omitempty"`
	Amount            *int64 `json:"amount,omitempty"`
	// 定金抵扣（method = RSV_DEPOSIT）
	ReservationID int64 `json:"reservationId,omitempty"`
	// 钟房 / 包房服务（后端 EdgeStoreOpsReplayer）
	SessionID      int64  `json:"sessionId,omitempty"`
	ClockRef       string `json:"clockRef,omitempty"`
	OrderID        int64  `json:"orderId,omitempty"`
	SeatID         int64  `json:"seatId,omitempty"`
	ItemID         int64  `json:"itemId,omitempty"`
	TechnicianID   int64  `json:"technicianId,omitempty"`
	DispatchType   string `json:"dispatchType,omitempty"`
	Units          int    `json:"units,omitempty"`
	ExtensionRef   string `json:"extensionRef,omitempty"`
	WorkStatus     string `json:"workStatus,omitempty"`
	ExpectedAmount *int64 `json:"expectedAmount,omitempty"`
	Lines          []Line `json:"lines,omitempty"`
	Remark         string `json:"remark,omitempty"`
	Channel        string `json:"channel,omitempty"`
	CallType       string `json:"callType,omitempty"`
	Note           string `json:"note,omitempty"`
	CallRef        string `json:"callRef,omitempty"`
	CallID         int64  `json:"callId,omitempty"`
	// 操作人（员工断网页，凭员工断网凭证认人）：云端重放时以该员工身份写入；空 = 网关配置的身份
	OperatorUserID int64  `json:"operatorUserId,omitempty"`
	OperatorName   string `json:"operatorName,omitempty"`
}

// Line 点单行
type Line struct {
	SkuID    ID  `json:"skuId"`
	Quantity int `json:"quantity"`
}

// ID 雪花编号：读入时数字或字符串都接受（前端 / 云端把大 Long 序列化为字符串），写出为数字
type ID int64

func (f *ID) UnmarshalJSON(b []byte) error {
	s := strings.Trim(string(b), `"`)
	if s == "null" || s == "" {
		*f = 0
		return nil
	}
	v, err := strconv.ParseInt(s, 10, 64)
	*f = ID(v)
	return err
}

// Append 写一条命令（在调用方事务内）；分配序号、计算哈希。leaseValid=false 表示写入时网关已判断租约过期
func Append(tx *sql.Tx, cmd *Command, state string, leaseToken int64, leaseValid bool) error {
	var prev string
	if err := tx.QueryRow(`SELECT hash FROM command_log ORDER BY seq DESC LIMIT 1`).Scan(&prev); err != nil &&
		!errors.Is(err, sql.ErrNoRows) {
		return err
	}
	res, err := tx.Exec(`INSERT INTO command_log(type, idem_key, session_ref, payload, offline, lease_token, lease_valid, state, prev_hash, hash)
		VALUES(?,?,?,?,?,?,?,?,?,?)`, cmd.Type, cmd.IdempotencyKey, cmd.SessionRef, "", store.B2I(cmd.Offline),
		leaseToken, store.B2I(leaseValid), state, prev, "")
	if err != nil {
		return err
	}
	cmd.Seq, _ = res.LastInsertId()
	payload, _ := json.Marshal(cmd)
	_, err = tx.Exec(`UPDATE command_log SET payload=?, hash=? WHERE seq=?`, string(payload),
		Hash(prev, cmd.Seq, string(payload)), cmd.Seq)
	return err
}

func Hash(prev string, seq int64, payload string) string {
	sum := sha256.Sum256([]byte(prev + "|" + strconv.FormatInt(seq, 10) + "|" + payload))
	return hex.EncodeToString(sum[:])
}

// Verify 校验整条哈希链；返回是否完整、已校验条数（断在哪一条）
func Verify(db *sql.DB) (bool, int) {
	rows, err := db.Query(`SELECT seq, payload, prev_hash, hash FROM command_log ORDER BY seq`)
	if err != nil {
		return false, 0
	}
	defer rows.Close()
	prev, n := "", 0
	for rows.Next() {
		var seq int64
		var payload, p, h string
		if err := rows.Scan(&seq, &payload, &p, &h); err != nil {
			return false, n
		}
		if p != prev || Hash(p, seq, payload) != h {
			return false, n
		}
		prev, n = h, n+1
	}
	return true, n
}

// Head 链头（最后一条的哈希），定期上报云端可防整段删除
func Head(db *sql.DB) string {
	var h string
	_ = db.QueryRow(`SELECT hash FROM command_log ORDER BY seq DESC LIMIT 1`).Scan(&h)
	return h
}

func PendingCount(db *sql.DB) int {
	var n int
	_ = db.QueryRow(`SELECT COUNT(*) FROM command_log WHERE state=?`, Pending).Scan(&n)
	return n
}

// Load 按序号读取命令（where 为条件片段，只在本包和调用方内部拼接常量）
func Load(db *sql.DB, where string, limit int) ([]Command, error) {
	rows, err := db.Query(`SELECT payload FROM command_log WHERE `+where+` ORDER BY seq LIMIT ?`, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Command
	for rows.Next() {
		var p string
		if err := rows.Scan(&p); err != nil {
			return nil, err
		}
		var c Command
		if err := json.Unmarshal([]byte(p), &c); err != nil {
			return nil, err
		}
		out = append(out, c)
	}
	return out, rows.Err()
}

// Get 按幂等键读一条命令
func Get(db *sql.DB, idemKey string) (*Command, error) {
	var p string
	if err := db.QueryRow(`SELECT payload FROM command_log WHERE idem_key=?`, idemKey).Scan(&p); err != nil {
		return nil, err
	}
	var c Command
	if err := json.Unmarshal([]byte(p), &c); err != nil {
		return nil, err
	}
	return &c, nil
}

// Mark 更新命令状态与云端结果
func Mark(db *sql.DB, idemKey, state, result string) error {
	_, err := db.Exec(`UPDATE command_log SET state=?, result=? WHERE idem_key=?`, state, result, idemKey)
	return err
}

// Counts 各状态条数
func Counts(db *sql.DB) map[string]int {
	out := map[string]int{}
	rows, err := db.Query(`SELECT state, COUNT(*) FROM command_log GROUP BY state`)
	if err != nil {
		return out
	}
	defer rows.Close()
	for rows.Next() {
		var s string
		var n int
		if rows.Scan(&s, &n) == nil {
			out[s] = n
		}
	}
	return out
}
