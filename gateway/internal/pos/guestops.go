package pos

// 顾客断网点单（G1 / G2）：顾客手机连店内 Wi-Fi，在网关上点单。三种凭证（见 guestpass 包）：
//   - 会话凭证：顾客在线扫包房码时云端签发，绑定云端会话；只认网关本地该包房当前会话的云端编号
//   - 包房级凭证：网关断网后才开台（云端没有该房会话）时，顾客 4G 扫包房码由云端签发（会话字段 LOCAL）；
//     只认"断网期间本地开台、云端还不知道"的会话，且签发时间不早于该会话开台时间 - RoomPassSkew（旧凭证不能用于后开的会话）
//   - 店内码凭证：顾客手机只有店内 Wi-Fi（无 4G）时扫包房桌贴码，网关断网期间按"本房当前会话"即时签发，绑定本地会话，结账即失效
// 幂等键：顾客端生成一次 idempotencyKey，在线失败转离线沿用同一个；网关按 "g:<云端会话|L>:<客户端键>" 记账
// （与云端顾客点单的键 "g:<会话>:<客户端键>" 相同），恢复重放时云端按同一键去重，在线超时其实已成功的不会再下一单。

import (
	"encoding/json"
	"regexp"
	"strconv"
	"strings"
	"time"

	"moozu/gateway/internal/clock"
	"moozu/gateway/internal/guestpass"
)

const (
	// RoomPassSkew 包房级凭证：签发时间允许早于本地开台时间的容差（顾客可能先扫码、前台随后开台；兼顾时钟误差）
	RoomPassSkew = 2 * time.Minute
	// StickerPassTTL 店内码凭证有效期（另受会话结束约束）
	StickerPassTTL = 2 * time.Hour
)

var clientKeyRe = regexp.MustCompile(`^[A-Za-z0-9_-]{1,40}$`)

// MaxPassesPerRequest 请求头 X-Guest-Pass 可带多张凭证（逗号分隔，依次尝试）：顾客在网关离线时扫码，
// 云端会同时给会话凭证与包房级凭证（网关可能已离线结账并本地重新开台，云端的会话已过时）
const MaxPassesPerRequest = 2

// guestResolve 依次尝试请求头里的凭证，返回第一张能定位到本房当前会话的；needSession=false 时只验凭证本身
func (p *POS) guestResolve(header string, needSession bool) (*guestpass.Pass, *opSession, error) {
	parts := strings.Split(header, ",")
	if len(parts) > MaxPassesPerRequest {
		parts = parts[:MaxPassesPerRequest]
	}
	var firstErr error
	for _, raw := range parts {
		gp, err := p.guestPass(raw)
		if err == nil && !needSession {
			return gp, nil, nil
		}
		var s *opSession
		if err == nil {
			s, err = p.guestSession(gp)
		}
		if err == nil {
			return gp, s, nil
		}
		if firstErr == nil {
			firstErr = err
		}
	}
	return nil, nil, firstErr
}

// guestPass 校验一张凭证：签名、本门店本网关、未过期
func (p *POS) guestPass(pass string) (*guestpass.Pass, error) {
	if strings.TrimSpace(pass) == "" {
		return nil, perr(401, "缺少断网点单凭证：请在网络正常时扫包房码进入，或扫包房桌贴码")
	}
	gp, err := guestpass.Verify(p.ops.GuestPass.DeviceSecret, pass)
	if err != nil {
		return nil, perr(401, "断网点单凭证无效，请重新扫包房码")
	}
	id := p.ops.GuestPass
	if gp.TenantID != id.TenantID || gp.StoreID != id.StoreID || gp.GatewayCode != id.DeviceCode {
		return nil, perr(403, "断网点单凭证不属于本门店")
	}
	if gp.ExpiresAtMs <= p.clock.NowMs() {
		return nil, perr(401, "断网点单凭证已过期，请重新扫包房码")
	}
	return gp, nil
}

// guestSession 按凭证种类找该包房当前可点单的本地会话
func (p *POS) guestSession(gp *guestpass.Pass) (*opSession, error) {
	s := p.sessionByRoom(gp.RoomID)
	if s == nil || !s.Open {
		return nil, perr(409, "包房不在消费中（网关本地），请到前台开台")
	}
	switch gp.Kind {
	case guestpass.KindSession:
		if s.CloudID == 0 || s.CloudID != gp.SessionID {
			return nil, perr(403, "断网点单凭证对应的消费已结束或不是本包房当前消费，请重新扫包房码")
		}
	case guestpass.KindRoom:
		var offline int
		var openedAt int64
		if p.db.QueryRow(`SELECT offline, opened_at_ms FROM sessions WHERE ref=?`, s.Ref).Scan(&offline, &openedAt) != nil {
			return nil, perr(409, "包房不在消费中（网关本地）")
		}
		if s.CloudID != 0 || offline != 1 {
			return nil, perr(403, "该包房的消费云端已有记录，包房级凭证不能用，请重新扫包房码")
		}
		if gp.IssuedAtMs < openedAt-RoomPassSkew.Milliseconds() {
			return nil, perr(403, "断网点单凭证早于本次开台，请重新扫包房码")
		}
	case guestpass.KindGateway:
		if s.Ref == "" || s.Ref != gp.SessionRef {
			return nil, perr(403, "店内码凭证对应的消费已结束，请重新扫包房桌贴码")
		}
	default:
		return nil, perr(401, "断网点单凭证无效")
	}
	return s, nil
}

// GuestPlace 店内扫码点单：只在断网时用；在线时顾客直接用云端扫码点单。凭证只能给自己的包房点单
func (p *POS) GuestPlace(pass string, r PlaceReq) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	gp, _, err := p.guestResolve(pass, false)
	if err != nil {
		return nil, err
	}
	if int64(r.RoomID) != 0 && int64(r.RoomID) != gp.RoomID {
		return nil, perr(403, "断网点单凭证只能给自己的包房点单")
	}
	if p.online() {
		return nil, perr(409, "网络正常，请直接扫包房码在线点单")
	}
	gp, s, err := p.guestResolve(pass, true)
	if err != nil {
		return nil, err
	}
	if int64(r.RoomID) != 0 && int64(r.RoomID) != gp.RoomID {
		return nil, perr(403, "断网点单凭证只能给自己的包房点单")
	}
	client := strings.TrimSpace(r.IdempotencyKey)
	if client == "" {
		client = clock.NewUUIDv7(p.clock.NowMs())
	}
	if !clientKeyRe.MatchString(client) {
		return nil, perr(400, "幂等键只能是 1–40 位字母、数字、- 或 _")
	}
	scope := "L"
	if s.CloudID != 0 {
		scope = strconv.FormatInt(s.CloudID, 10)
	}
	r.IdempotencyKey = "g:" + scope + ":" + client
	return p.place("", s, r, "GUEST")
}

// GuestMenu 店内点单页的菜单（网关缓存的本店菜单，只读）：凭断网点单凭证
func (p *POS) GuestMenu(pass string) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	gp, _, err := p.guestResolve(pass, false)
	if err != nil {
		return nil, err
	}
	var raw json.RawMessage
	if !p.loadCatalog("service.menu", &raw) {
		raw = json.RawMessage("[]")
	}
	return map[string]any{"roomId": strconv.FormatInt(gp.RoomID, 10), "online": p.online(),
		"maxQuantity": p.ops.MaxQuantity, "menu": raw}, nil
}

// GuestOrders 本包房当前会话经网关记下的点单（店内点单页展示用）：凭断网点单凭证
func (p *POS) GuestOrders(pass string) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	_, s, err := p.guestResolve(pass, true)
	if err != nil {
		return nil, err
	}
	rows, err := p.db.Query(`SELECT key FROM svc_orders WHERE session_ref=? ORDER BY at_ms`, s.Ref)
	if err != nil {
		return nil, err
	}
	var keys []string
	for rows.Next() {
		var k string
		if rows.Scan(&k) == nil {
			keys = append(keys, k)
		}
	}
	rows.Close()
	out := []any{}
	for _, k := range keys {
		out = append(out, p.svcOrderView(k, "LOCAL"))
	}
	return out, nil
}

// GuestStickerPass 包房桌贴码换店内码凭证（顾客手机只有店内 Wi-Fi、拿不到云端凭证时）：
// 桌贴码密钥对、断网中、该包房有正在消费的会话 → 即时签发绑定该会话的短时凭证（结账即失效）
func (p *POS) GuestStickerPass(roomID int64, key string) (any, error) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if roomID == 0 || !guestpass.CheckStickerKey(p.ops.GuestPass.DeviceSecret, roomID, key) {
		return nil, perr(401, "包房码无效，请扫本包房桌上的二维码")
	}
	if p.online() {
		return nil, perr(409, "网络正常，请扫包房码在线点单")
	}
	s := p.sessionByRoom(roomID)
	if s == nil || !s.Open || s.Ref == "" {
		return nil, perr(409, "包房不在消费中（网关本地），请到前台开台")
	}
	now := p.clock.NowMs()
	id := p.ops.GuestPass
	exp := now + StickerPassTTL.Milliseconds()
	pass := guestpass.Sign(id.DeviceSecret, guestpass.Pass{TenantID: id.TenantID, StoreID: id.StoreID,
		GatewayCode: id.DeviceCode, RoomID: roomID, ExpiresAtMs: exp, Kind: guestpass.KindGateway, SessionRef: s.Ref,
		IssuedAtMs: now})
	p.log("店内码凭证：包房 %d 会话 %s", roomID, s.Ref)
	return map[string]any{"pass": pass, "roomId": strconv.FormatInt(roomID, 10), "expiresAtMs": exp}, nil
}

// GuestStickers 包房桌贴码清单（安装时打印一次，运维接口，需本地口令）：base = 网关店内地址
func (p *POS) GuestStickers(base string) []map[string]any {
	out := []map[string]any{}
	for _, r := range p.opts.Rooms {
		k := guestpass.StickerKey(p.ops.GuestPass.DeviceSecret, r.ID)
		if k == "" {
			continue
		}
		id := strconv.FormatInt(r.ID, 10)
		out = append(out, map[string]any{"roomId": id, "key": k,
			"url": strings.TrimRight(base, "/") + "/guest/#room=" + id + "&k=" + k})
	}
	return out
}

// SeedCatalog 写目录缓存（测试与演练用；正常由 RefreshFromCloud 拉取）
func (p *POS) SeedCatalog(kind, payload string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.saveCatalog(kind, json.RawMessage(payload))
}
