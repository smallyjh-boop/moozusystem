// Package proto 定义云端、网关、设备之间的消息格式与主题命名。
package proto

import "fmt"

// ---------- 房态（推给员工/顾客端） ----------

type Song struct {
	ID    string `json:"id"`
	Title string `json:"title"`
	By    string `json:"by,omitempty"`
}

type Room struct {
	Status   string `json:"status"` // idle / opening / open
	Power    bool   `json:"power"`  // 设备上报的实际通电状态
	Online   bool   `json:"online"` // 播放盒在线
	Queue    []Song `json:"queue,omitempty"`
	QueueVer uint64 `json:"qver,omitempty"`
}

// Delta 是带门店级序号的增量；携带变更包房的完整房态，客户端幂等覆盖即可。
type Delta struct {
	T     string `json:"t"` // "delta"
	Store string `json:"store"`
	Seq   uint64 `json:"seq"`
	Room  string `json:"room,omitempty"`
	Ev    string `json:"ev"` // status / queue / online / notice
	State *Room  `json:"state,omitempty"`
	Text  string `json:"text,omitempty"`
	Ref   string `json:"ref,omitempty"` // 触发该增量的指令 ID
	TS    int64  `json:"ts"`            // 触发源时间戳（unix ns），用于测端到端延迟
}

type Snapshot struct {
	T     string           `json:"t"` // "snapshot"
	Store string           `json:"store"`
	Seq   uint64           `json:"seq"`
	Rooms map[string]*Room `json:"rooms"`
}

// ---------- 客户端 -> 网关 ----------

type ClientMsg struct {
	Op      string `json:"op"` // sub / cmd
	Store   string `json:"store,omitempty"`
	LastSeq uint64 `json:"last_seq,omitempty"`
	HasSeq  bool   `json:"has_seq,omitempty"` // last_seq 是否有效（0 也可能有效）
	Cmd     *Cmd   `json:"cmd,omitempty"`
}

// Cmd 由网关校验权限后转发到云端（NATS subject rt.cmd.<store>）。
type Cmd struct {
	ID    string `json:"id"`
	Kind  string `json:"kind"` // open_room / close_room / song / notice
	Store string `json:"store"`
	Room  string `json:"room,omitempty"`
	Song  *Song  `json:"song,omitempty"`
	Text  string `json:"text,omitempty"`
	TS    int64  `json:"ts"`
	Role  string `json:"role,omitempty"`
}

type ServerMsg struct {
	T   string `json:"t"` // ack / err
	Ref string `json:"ref,omitempty"`
	Err string `json:"err,omitempty"`
}

// ---------- 设备影子（MQTT） ----------

type DeviceState struct {
	Power   bool   `json:"power"`
	Session string `json:"session,omitempty"`
}

type ShadowDoc struct {
	Ver   uint64      `json:"ver"`
	State DeviceState `json:"state"`
	TS    int64       `json:"ts"`
}

type SongReq struct {
	ID   string `json:"id"`
	Song Song   `json:"song"`
	TS   int64  `json:"ts"`
}

type QueueMirror struct {
	Ver   uint64 `json:"ver"`
	Queue []Song `json:"queue"`
	Ref   string `json:"ref,omitempty"`
	TS    int64  `json:"ts"`
}

// MQTT 主题（NATS 内部会把 '/' 映射为 '.'）
func TopicDesired(store, room string) string { return fmt.Sprintf("shadow/%s/%s/desired", store, room) }
func TopicReported(store, room string) string {
	return fmt.Sprintf("shadow/%s/%s/reported", store, room)
}
func TopicSong(store, room string) string   { return fmt.Sprintf("dev/%s/%s/song", store, room) }
func TopicQueue(store, room string) string  { return fmt.Sprintf("dev/%s/%s/queue", store, room) }
func TopicStatus(store, room string) string { return fmt.Sprintf("dev/%s/%s/status", store, room) }

// NATS 主题
const (
	SubjReportedAll = "shadow.*.*.reported"
	SubjQueueAll    = "dev.*.*.queue"
	SubjStatusAll   = "dev.*.*.status"
	SubjDeltaAll    = "rt.delta.*"
	SubjCmdAll      = "rt.cmd.*"
)

func SubjDelta(store string) string { return "rt.delta." + store }
func SubjCmd(store string) string   { return "rt.cmd." + store }
func SubjSnap(store string) string  { return "rt.snap." + store }
