// Package guestpass 断网点单凭证（安全审查 G1）。
//
// 顾客在网络正常时扫包房码进入，云端（moozu-module-device 的 GuestOfflinePassCrypto）用本门店网关的设备密钥派生的子密钥签发凭证；
// 网关断网时用自己的设备密钥派生同一子密钥验签。不下发任何云端共享密钥。
//
//	子密钥 = hex(HMAC-SHA256(设备密钥, "moozu-guest-offline-pass|v1"))
//	载荷   = "v1|租户|门店|网关设备编号|会话|包房|过期毫秒"                      （会话凭证：云端签发，绑定云端会话）
//	       = "v1|租户|门店|网关设备编号|LOCAL|包房|过期毫秒|签发毫秒"           （包房级凭证 G2：网关断网、云端没有该房会话时云端签发）
//	       = "v1|租户|门店|网关设备编号|GW:本地会话|包房|过期毫秒|签发毫秒"     （店内码凭证 G2：网关断网时自己签发，绑定网关本地会话）
//	凭证   = base64url(载荷) "." base64url(HMAC-SHA256(子密钥, base64url(载荷)))    （base64url 不带填充）
//
// 测试向量与 Java 共用：backend/moozu-module-device/src/test/resources/guest-offline-pass/vectors.json。
package guestpass

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"errors"
	"strconv"
	"strings"
)

const (
	Version     = "v1"
	deriveLabel = "moozu-guest-offline-pass|v1"
	// MaxLen 凭证长度上限（防止超长请求头拖慢验签）
	MaxLen = 512
)

// 凭证种类
const (
	// KindSession 会话凭证（Kind 为空）：绑定云端会话编号 SessionID
	KindSession = ""
	// KindRoom 包房级凭证：会话字段 = LOCAL，只绑定包房 + 签发时间；网关只接受断网期间本地开台、云端还不知道的会话
	KindRoom = "ROOM"
	// KindGateway 店内码凭证：网关断网时凭包房桌贴码自己签发，绑定网关本地会话 SessionRef
	KindGateway = "GATEWAY"

	localMarker = "LOCAL"
	gwPrefix    = "GW:"
)

// Pass 验签通过后的凭证内容
type Pass struct {
	TenantID    string
	StoreID     string
	GatewayCode string
	SessionID   int64
	RoomID      int64
	ExpiresAtMs int64
	// Kind 见 KindSession / KindRoom / KindGateway
	Kind string
	// SessionRef 店内码凭证绑定的网关本地会话
	SessionRef string
	// IssuedAtMs 签发时间（包房级 / 店内码凭证）
	IssuedAtMs int64
}

// ErrInvalid 格式或签名不对（不区分，避免给伪造者提示）
var ErrInvalid = errors.New("断网点单凭证无效")

// DeriveKey 从设备密钥派生凭证子密钥（hex）
func DeriveKey(deviceSecret string) string {
	return hmacHex([]byte(deviceSecret), deriveLabel)
}

// Payload 拼载荷
func Payload(p Pass) string {
	session := strconv.FormatInt(p.SessionID, 10)
	switch p.Kind {
	case KindRoom:
		session = localMarker
	case KindGateway:
		session = gwPrefix + p.SessionRef
	}
	f := []string{Version, p.TenantID, p.StoreID, p.GatewayCode, session,
		strconv.FormatInt(p.RoomID, 10), strconv.FormatInt(p.ExpiresAtMs, 10)}
	if p.Kind != KindSession {
		f = append(f, strconv.FormatInt(p.IssuedAtMs, 10))
	}
	return strings.Join(f, "|")
}

// StickerKey 包房桌贴码（店内码）的包房密钥：hex(HMAC(子密钥, "room-sticker|包房"))[:20]。
// 桌贴二维码 = http://<网关店内地址>/guest/#room=<包房>&k=<本值>；网关密钥轮换后需重印
func StickerKey(deviceSecret string, roomID int64) string {
	if deviceSecret == "" {
		return ""
	}
	return hmacHex([]byte(DeriveKey(deviceSecret)), "room-sticker|"+strconv.FormatInt(roomID, 10))[:20]
}

// CheckStickerKey 常量时间比较桌贴码密钥
func CheckStickerKey(deviceSecret string, roomID int64, key string) bool {
	want := StickerKey(deviceSecret, roomID)
	return want != "" && hmac.Equal([]byte(want), []byte(strings.TrimSpace(key)))
}

// Sign 签发（会话 / 包房级凭证由云端签发，这里供测试与向量生成；店内码凭证由网关签发）
func Sign(deviceSecret string, p Pass) string {
	body := base64.RawURLEncoding.EncodeToString([]byte(Payload(p)))
	return body + "." + base64.RawURLEncoding.EncodeToString(mac(DeriveKey(deviceSecret), body))
}

// Verify 只验格式与签名（常量时间比较），过期、门店、会话等业务校验由调用方做
func Verify(deviceSecret, token string) (*Pass, error) {
	token = strings.TrimSpace(token)
	if deviceSecret == "" || token == "" || len(token) > MaxLen {
		return nil, ErrInvalid
	}
	body, sig, ok := strings.Cut(token, ".")
	if !ok || body == "" || sig == "" {
		return nil, ErrInvalid
	}
	got, err := base64.RawURLEncoding.DecodeString(sig)
	if err != nil || !hmac.Equal(got, mac(DeriveKey(deviceSecret), body)) {
		return nil, ErrInvalid
	}
	raw, err := base64.RawURLEncoding.DecodeString(body)
	if err != nil {
		return nil, ErrInvalid
	}
	f := strings.Split(string(raw), "|")
	if (len(f) != 7 && len(f) != 8) || f[0] != Version {
		return nil, ErrInvalid
	}
	p := &Pass{TenantID: f[1], StoreID: f[2], GatewayCode: f[3]}
	switch {
	case len(f) == 7:
		if p.SessionID, err = strconv.ParseInt(f[4], 10, 64); err != nil {
			return nil, ErrInvalid
		}
	case f[4] == localMarker:
		p.Kind = KindRoom
	case strings.HasPrefix(f[4], gwPrefix) && len(f[4]) > len(gwPrefix):
		p.Kind, p.SessionRef = KindGateway, f[4][len(gwPrefix):]
	default:
		return nil, ErrInvalid
	}
	if len(f) == 8 {
		if p.IssuedAtMs, err = strconv.ParseInt(f[7], 10, 64); err != nil {
			return nil, ErrInvalid
		}
	}
	if p.RoomID, err = strconv.ParseInt(f[5], 10, 64); err != nil {
		return nil, ErrInvalid
	}
	if p.ExpiresAtMs, err = strconv.ParseInt(f[6], 10, 64); err != nil {
		return nil, ErrInvalid
	}
	return p, nil
}

func mac(key, text string) []byte {
	m := hmac.New(sha256.New, []byte(key))
	m.Write([]byte(text))
	return m.Sum(nil)
}

func hmacHex(key []byte, text string) string {
	m := hmac.New(sha256.New, key)
	m.Write([]byte(text))
	return hex.EncodeToString(m.Sum(nil))
}
