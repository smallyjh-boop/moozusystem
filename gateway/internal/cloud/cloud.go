// Package cloud 云端客户端：交易 / 租约接口（员工令牌 + 网关租约签名）与设备通道接口（一机一密钥签名）。
package cloud

import (
	"bytes"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync/atomic"
	"time"

	"moozu/gateway/internal/clock"
)

// ErrOffline 与云端网络不通（真实网络错误，或演练用的"拔网线"开关）
var ErrOffline = errors.New("cloud unreachable")

// 云端错误码（与后端 EdgeErrorCodes / DeviceErrorCodes 一致）
const (
	CodeStoreLeaseHeldByGateway = 1_102_000_000
	CodeLeaseHeldByOther        = 1_102_000_001
	CodeLeaseTokenStale         = 1_102_000_002
	CodeDeviceAuthFailed        = 1_131_000_000
	CodeDeviceRevoked           = 1_131_000_001
)

// Error 云端返回的业务错误
type Error struct {
	Code int
	Msg  string
}

func (e *Error) Error() string { return fmt.Sprintf("cloud code=%d msg=%s", e.Code, e.Msg) }

// Code 取业务错误码（非业务错误返回 0）
func Code(err error) int {
	var ce *Error
	if errors.As(err, &ce) {
		return ce.Code
	}
	return 0
}

type Client struct {
	Base         string // http://host:port（不含 /admin-api）
	Tenant       string
	Store        string
	Token        string
	DeviceCode   string
	DeviceSecret string
	EdgeSecret   string
	Clock        *clock.Clock
	HTTP         *http.Client
	// PollHTTP 设备通道长轮询用的 HTTP 客户端（超时要长于轮询等待，否则空闲时每次都超时）；nil 用 HTTP
	PollHTTP *http.Client
	netUp    atomic.Bool
	// failedAt 最近一次连不上云端的时刻（start 起的纳秒，0 = 最近一次请求是通的），见 Reachable
	failedAt atomic.Int64
	start    time.Time
	lastOKMs atomic.Int64
}

// unreachableFor 连不上云端后，多久内收银 / 钟房操作不再先等一次超时、直接按断网处理。
// 期间租约心跳照常探测，任何一次请求成功立即恢复；没有心跳（未启用租约）时到期后重新尝试
const unreachableFor = 30 * time.Second

func New(base, tenant, store string, clk *clock.Clock, timeout time.Duration) *Client {
	c := &Client{Base: strings.TrimRight(base, "/"), Tenant: tenant, Store: store, Clock: clk, start: time.Now(),
		HTTP: &http.Client{Timeout: timeout}}
	c.netUp.Store(true)
	return c
}

// SetNetUp 演练用：模拟断网 / 恢复
func (c *Client) SetNetUp(up bool) { c.netUp.Store(up) }
func (c *Client) NetUp() bool      { return c.netUp.Load() }

// Reachable 现在值不值得先试云端：真实断网时每个请求都要等到超时，柜台不能每次操作都等
func (c *Client) Reachable() bool {
	if !c.netUp.Load() {
		return false
	}
	at := c.failedAt.Load()
	return at == 0 || time.Since(c.start)-time.Duration(at) > unreachableFor
}

// LastOKMs 最近一次与云端通信成功的时间（网关估算的云端毫秒；0 = 启动后还没通过）
func (c *Client) LastOKMs() int64 { return c.lastOKMs.Load() }

// EdgeSign 与后端 GatewayAuthenticator.sign 同一算法（租约接口）
func EdgeSign(secret, gatewayID, storeID, leaseToken string, tsMs int64, method, uri string) string {
	text := gatewayID + "\n" + storeID + "\n" + leaseToken + "\n" + strconv.FormatInt(tsMs, 10) + "\n" +
		strings.ToUpper(method) + "\n" + uri
	return hmacHex(secret, text)
}

// DeviceSign 与后端 DeviceCrypto.sign 同一算法（设备通道）
func DeviceSign(secret, deviceCode, storeID string, tsMs int64, nonce, method, uri string, body []byte) string {
	sum := sha256.Sum256(body)
	text := strings.Join([]string{deviceCode, storeID, strconv.FormatInt(tsMs, 10), nonce, strings.ToUpper(method), uri,
		hex.EncodeToString(sum[:])}, "\n")
	return hmacHex(secret, text)
}

func hmacHex(key, text string) string {
	m := hmac.New(sha256.New, []byte(key))
	m.Write([]byte(text))
	return hex.EncodeToString(m.Sum(nil))
}

func nonce() string {
	var b [12]byte
	_, _ = rand.Read(b[:])
	return hex.EncodeToString(b[:])
}

// Call 交易 / 租约接口：员工令牌 + 门店头；asGateway=true 时带网关签名和租约令牌（可为空）
func (c *Client) Call(method, path string, asGateway bool, leaseToken string, body any) (json.RawMessage, time.Duration, error) {
	return c.CallAs("", method, path, asGateway, leaseToken, body)
}

// CallAs 同 Call，但用调用方（员工 / 技师）自己的登录令牌转发（云端按本人鉴权、记操作人）；bearer 为空时用网关配置的令牌
func (c *Client) CallAs(bearer, method, path string, asGateway bool, leaseToken string, body any) (json.RawMessage, time.Duration, error) {
	data, err := marshal(body)
	if err != nil {
		return nil, 0, err
	}
	if bearer == "" {
		bearer = c.Token
	}
	full := c.Base + "/admin-api" + path
	h := map[string]string{"Authorization": "Bearer " + bearer, "store-id": c.Store}
	if asGateway {
		u, _ := url.Parse(full)
		ts := c.Clock.NowMs()
		h["X-Gateway-Id"] = c.DeviceCode
		h["X-Gateway-Ts"] = strconv.FormatInt(ts, 10)
		h["X-Lease-Token"] = leaseToken
		h["X-Gateway-Sign"] = EdgeSign(c.EdgeSecret, c.DeviceCode, c.Store, leaseToken, ts, method, u.Path)
	}
	raw, rtt, err := c.do(c.HTTP, method, full, data, h)
	// 只看交易 / 租约请求：设备长轮询的超时不代表断网
	if errors.Is(err, ErrOffline) && c.netUp.Load() {
		c.failedAt.Store(int64(time.Since(c.start)) + 1)
	}
	return raw, rtt, err
}

// Device 设备通道接口（POST /admin-api/device/channel/{path}），一机一密钥签名
func (c *Client) Device(path string, body any) (json.RawMessage, time.Duration, error) {
	data, err := marshal(body)
	if err != nil {
		return nil, 0, err
	}
	if data == nil {
		data = []byte("{}")
	}
	uri := "/admin-api/device/channel/" + path
	ts := c.Clock.NowMs()
	n := nonce()
	h := map[string]string{
		"X-Device-Store": c.Store, "X-Device-Id": c.DeviceCode, "X-Device-Ts": strconv.FormatInt(ts, 10),
		"X-Device-Nonce": n, "X-Device-Sign": DeviceSign(c.DeviceSecret, c.DeviceCode, c.Store, ts, n, "POST", uri, data),
	}
	hc := c.HTTP
	if path == "poll" && c.PollHTTP != nil {
		hc = c.PollHTTP
	}
	return c.do(hc, "POST", c.Base+uri, data, h)
}

func marshal(body any) ([]byte, error) {
	if body == nil {
		return nil, nil
	}
	return json.Marshal(body)
}

func (c *Client) do(hc *http.Client, method, full string, data []byte, headers map[string]string) (json.RawMessage, time.Duration, error) {
	if !c.netUp.Load() {
		return nil, 0, ErrOffline
	}
	var rd io.Reader
	if data != nil {
		rd = bytes.NewReader(data)
	}
	req, err := http.NewRequest(method, full, rd)
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("tenant-id", c.Tenant)
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	start := time.Now()
	resp, err := hc.Do(req)
	rtt := time.Since(start)
	if err != nil {
		return nil, rtt, ErrOffline
	}
	defer resp.Body.Close()
	if !c.netUp.Load() {
		// 请求进行中被"拔网线"：按断网处理，结果丢弃（幂等键保证重发安全）
		return nil, rtt, ErrOffline
	}
	if resp.StatusCode == http.StatusBadGateway || resp.StatusCode == http.StatusServiceUnavailable ||
		resp.StatusCode == http.StatusGatewayTimeout {
		// 反向代理还在、后端连不上：对门店来说与断网相同（幂等键保证重发安全）
		return nil, rtt, ErrOffline
	}
	var r struct {
		Code int             `json:"code"`
		Data json.RawMessage `json:"data"`
		Msg  string          `json:"msg"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&r); err != nil {
		// 不是云端的应答（上网认证页、应答中途断线等）：按网络不通处理
		return nil, rtt, ErrOffline
	}
	c.failedAt.Store(0)
	c.lastOKMs.Store(c.Clock.NowMs())
	if r.Code != 0 {
		return nil, rtt, &Error{Code: r.Code, Msg: r.Msg}
	}
	return r.Data, rtt, nil
}

// FlexInt 云端把超过 JS 安全整数的 Long（雪花 ID）序列化为字符串，这里两种都接受
type FlexInt int64

func (f *FlexInt) UnmarshalJSON(b []byte) error {
	s := strings.Trim(string(b), `"`)
	if s == "null" || s == "" {
		return nil
	}
	v, err := strconv.ParseInt(s, 10, 64)
	*f = FlexInt(v)
	return err
}
