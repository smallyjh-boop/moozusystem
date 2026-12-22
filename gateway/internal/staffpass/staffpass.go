// Package staffpass 员工断网凭证（H2，安全审查 S17）。
//
// 员工在线登录时，云端（moozu-module-device 的 StaffOfflinePassCrypto）用本门店网关的设备密钥派生子密钥签发「凭证 + 本人 key」；
// 断网时员工页面 / 小程序对每个请求签名，网关用自己的设备密钥派生同一子密钥，验凭证、算出 key、验签名。不需要联网，不下发云端共享密钥。
//
//	子密钥 = hex(HMAC-SHA256(设备密钥, "moozu-staff-offline-pass|v1"))      （派生标签与顾客点单凭证不同，两种凭证不能互用）
//	载荷   = "s1|租户|门店|网关设备编号|用户编号|技师编号（0 = 不是技师）|权限（逗号分隔）|签发毫秒|过期毫秒|base64url(显示名)|base64url(返回来源)"
//	凭证   = base64url(载荷) "." base64url(HMAC-SHA256(子密钥, base64url(载荷)))
//	key    = hex(HMAC-SHA256(子密钥, 凭证))                                  （只给本人；永远不发给网关、不在店内网络上传输）
//	签名   = hex(HMAC-SHA256(key, 方法 \n 路径含查询 \n 时间戳毫秒 \n 随机数 \n hex(SHA256(请求体))))
//
// 凭证本身在店内 http 上是明文、可能被同一 Wi-Fi 的人嗅探，所以它不是 bearer：没有 key 签不出请求。
// 测试向量与 Java / 前端共用：backend/moozu-module-device/src/test/resources/staff-offline-pass/vectors.json。
package staffpass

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
	Version     = "s1"
	deriveLabel = "moozu-staff-offline-pass|v1"
	// MaxLen 凭证长度上限
	MaxLen = 1024
)

// 权限代码（云端按员工的真实权限映射，见 StaffOfflinePassCrypto / GatewayStaffPassService）
const (
	PermOpen      = "open"   // trade:session:operate 开台
	PermView      = "view"   // trade:session:query 看账单
	PermSettle    = "settle" // trade:bill:settle 结账收款
	PermOrder     = "order"  // service:order:place 代客点单
	PermCallQuery = "callq"  // service:call:query 看呼叫
	PermCall      = "call"   // service:call:operate 呼叫完成
	PermBoard     = "board"  // clock:board:query 钟房看板
	PermClock     = "clock"  // clock:order:operate 派钟、上钟、下钟
	PermExtend    = "ext"    // clock:extension:request 发起加钟
	PermWork      = "work"   // clock:rotation:manage 改技师上下班
	PermTech      = "tech"   // clock:tech:self 技师本人（只能动自己的钟）
)

// Pass 凭证内容
type Pass struct {
	TenantID     string
	StoreID      string
	GatewayCode  string
	UserID       int64
	TechnicianID int64
	Perms        []string
	IssuedAtMs   int64
	ExpiresAtMs  int64
	Name         string
	// ReturnOrigin 签发时员工所在页面的来源（https://…），网络恢复后只允许回到这个来源；空 = 不自动返回
	ReturnOrigin string
}

// Can 是否有某权限
func (p *Pass) Can(perm string) bool {
	for _, v := range p.Perms {
		if v == perm {
			return true
		}
	}
	return false
}

// ErrInvalid 格式或签名不对
var ErrInvalid = errors.New("员工断网凭证无效")

// DeriveKey 从设备密钥派生凭证子密钥（hex）
func DeriveKey(deviceSecret string) string { return macHex(deviceSecret, deriveLabel) }

// Payload 拼载荷
func Payload(p Pass) string {
	i := func(v int64) string { return strconv.FormatInt(v, 10) }
	return strings.Join([]string{Version, p.TenantID, p.StoreID, p.GatewayCode, i(p.UserID), i(p.TechnicianID),
		strings.Join(p.Perms, ","), i(p.IssuedAtMs), i(p.ExpiresAtMs), b64([]byte(p.Name)), b64([]byte(p.ReturnOrigin))}, "|")
}

// Sign 签发（正式由云端签发，这里供测试与向量核对）
func Sign(deviceSecret string, p Pass) string {
	body := b64([]byte(Payload(p)))
	return body + "." + b64(mac(DeriveKey(deviceSecret), body))
}

// Key 凭证对应的本人 key（网关验签时现算，云端签发时随凭证返回给本人）
func Key(deviceSecret, pass string) string { return macHex(DeriveKey(deviceSecret), pass) }

// Verify 只验格式与签名（常量时间比较）；过期、门店、权限由调用方判断
func Verify(deviceSecret, pass string) (*Pass, error) {
	if deviceSecret == "" || pass == "" || len(pass) > MaxLen {
		return nil, ErrInvalid
	}
	body, sig, ok := strings.Cut(pass, ".")
	if !ok || body == "" || sig == "" {
		return nil, ErrInvalid
	}
	got, err := base64.RawURLEncoding.Strict().DecodeString(sig)
	if err != nil || !hmac.Equal(got, mac(DeriveKey(deviceSecret), body)) {
		return nil, ErrInvalid
	}
	raw, err := base64.RawURLEncoding.DecodeString(body)
	if err != nil {
		return nil, ErrInvalid
	}
	f := strings.Split(string(raw), "|")
	if len(f) != 11 || f[0] != Version {
		return nil, ErrInvalid
	}
	p := &Pass{TenantID: f[1], StoreID: f[2], GatewayCode: f[3]}
	if f[6] != "" {
		p.Perms = strings.Split(f[6], ",")
	}
	for _, x := range []struct {
		s string
		v *int64
	}{{f[4], &p.UserID}, {f[5], &p.TechnicianID}, {f[7], &p.IssuedAtMs}, {f[8], &p.ExpiresAtMs}} {
		if *x.v, err = strconv.ParseInt(x.s, 10, 64); err != nil {
			return nil, ErrInvalid
		}
	}
	for _, x := range []struct {
		s string
		v *string
	}{{f[9], &p.Name}, {f[10], &p.ReturnOrigin}} {
		b, err := base64.RawURLEncoding.DecodeString(x.s)
		if err != nil {
			return nil, ErrInvalid
		}
		*x.v = string(b)
	}
	return p, nil
}

// SignRequest 请求签名（页面 / 小程序端同一算法，这里供验签与测试）
func SignRequest(key, method, uri, ts, nonce string, body []byte) string {
	sum := sha256.Sum256(body)
	return macHex(key, strings.Join([]string{strings.ToUpper(method), uri, ts, nonce, hex.EncodeToString(sum[:])}, "\n"))
}

// CheckRequest 常量时间比较请求签名
func CheckRequest(key, method, uri, ts, nonce string, body []byte, sig string) bool {
	return hmac.Equal([]byte(SignRequest(key, method, uri, ts, nonce, body)), []byte(strings.ToLower(sig)))
}

func b64(b []byte) string { return base64.RawURLEncoding.EncodeToString(b) }

func mac(key, text string) []byte {
	m := hmac.New(sha256.New, []byte(key))
	m.Write([]byte(text))
	return m.Sum(nil)
}

func macHex(key, text string) string { return hex.EncodeToString(mac(key, text)) }
