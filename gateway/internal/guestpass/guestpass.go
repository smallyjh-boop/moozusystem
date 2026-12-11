// Package guestpass 断网点单凭证（安全审查 G1）。
//
// 顾客在网络正常时扫包房码进入，云端（moozu-module-device 的 GuestOfflinePassCrypto）用本门店网关的设备密钥派生的子密钥签发凭证；
// 网关断网时用自己的设备密钥派生同一子密钥验签。不下发任何云端共享密钥。
//
//	子密钥 = hex(HMAC-SHA256(设备密钥, "moozu-guest-offline-pass|v1"))
//	载荷   = "v1|租户|门店|网关设备编号|会话|包房|过期毫秒"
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

// Pass 验签通过后的凭证内容
type Pass struct {
	TenantID    string
	StoreID     string
	GatewayCode string
	SessionID   int64
	RoomID      int64
	ExpiresAtMs int64
}

// ErrInvalid 格式或签名不对（不区分，避免给伪造者提示）
var ErrInvalid = errors.New("断网点单凭证无效")

// DeriveKey 从设备密钥派生凭证子密钥（hex）
func DeriveKey(deviceSecret string) string {
	return hmacHex([]byte(deviceSecret), deriveLabel)
}

// Payload 拼载荷
func Payload(p Pass) string {
	return strings.Join([]string{Version, p.TenantID, p.StoreID, p.GatewayCode, strconv.FormatInt(p.SessionID, 10),
		strconv.FormatInt(p.RoomID, 10), strconv.FormatInt(p.ExpiresAtMs, 10)}, "|")
}

// Sign 签发（网关不签发，供测试与向量生成）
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
	if len(f) != 7 || f[0] != Version {
		return nil, ErrInvalid
	}
	p := &Pass{TenantID: f[1], StoreID: f[2], GatewayCode: f[3]}
	if p.SessionID, err = strconv.ParseInt(f[4], 10, 64); err != nil {
		return nil, ErrInvalid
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
