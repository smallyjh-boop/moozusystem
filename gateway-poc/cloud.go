package main

import (
	"bytes"
	"crypto/hmac"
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
)

// ErrOffline 与云端的网络不通（真实网络错误，或演练用的"拔网线"开关）
var ErrOffline = errors.New("cloud unreachable")

// 云端错误码（与后端 EdgeErrorCodes / TradeErrorCodes 一致）
const (
	CodeStoreLeaseHeldByGateway = 1_102_000_000
	CodeLeaseHeldByOther        = 1_102_000_001
	CodeLeaseTokenStale         = 1_102_000_002
)

// CloudError 云端返回的业务错误
type CloudError struct {
	Code int
	Msg  string
}

func (e *CloudError) Error() string { return fmt.Sprintf("cloud code=%d msg=%s", e.Code, e.Msg) }

// Cloud 云端客户端。网关身份 POC：请求头 + 共享密钥 HMAC 签名（正式方案：一机一证 mTLS）。
type Cloud struct {
	Base      string // http://host:port（不含 /admin-api）
	Tenant    string
	Store     string
	Token     string // 登录令牌（POC 用店长账号；正式方案用网关设备凭证换取）
	GatewayID string
	Secret    string
	Clock     *Clock
	NetUp     atomic.Bool
	HTTP      *http.Client
}

// Sign 与后端 GatewayAuthenticator.sign 同一算法
func Sign(secret, gatewayID, storeID, leaseToken string, tsMs int64, method, uri string) string {
	text := gatewayID + "\n" + storeID + "\n" + leaseToken + "\n" + strconv.FormatInt(tsMs, 10) + "\n" +
		strings.ToUpper(method) + "\n" + uri
	m := hmac.New(sha256.New, []byte(secret))
	m.Write([]byte(text))
	return hex.EncodeToString(m.Sum(nil))
}

// Call 调用云端接口。asGateway=true 时带网关签名头和租约令牌（leaseToken 可为空）。
// 返回 data 原始 JSON；网络不通返回 ErrOffline；业务错误返回 *CloudError。
func (c *Cloud) Call(method, path string, asGateway bool, leaseToken string, body any) (json.RawMessage, time.Duration, error) {
	if !c.NetUp.Load() {
		return nil, 0, ErrOffline
	}
	var rd io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return nil, 0, err
		}
		rd = bytes.NewReader(b)
	}
	full := c.Base + "/admin-api" + path
	req, err := http.NewRequest(method, full, rd)
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+c.Token)
	req.Header.Set("tenant-id", c.Tenant)
	req.Header.Set("store-id", c.Store)
	if asGateway {
		u, _ := url.Parse(full)
		ts := c.Clock.NowMs()
		req.Header.Set("X-Gateway-Id", c.GatewayID)
		req.Header.Set("X-Gateway-Ts", strconv.FormatInt(ts, 10))
		req.Header.Set("X-Lease-Token", leaseToken)
		req.Header.Set("X-Gateway-Sign", Sign(c.Secret, c.GatewayID, c.Store, leaseToken, ts, method, u.Path))
	}
	start := time.Now()
	resp, err := c.HTTP.Do(req)
	rtt := time.Since(start)
	if err != nil {
		return nil, rtt, ErrOffline
	}
	defer resp.Body.Close()
	var r struct {
		Code int             `json:"code"`
		Data json.RawMessage `json:"data"`
		Msg  string          `json:"msg"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&r); err != nil {
		return nil, rtt, fmt.Errorf("decode %s: http %d: %w", path, resp.StatusCode, err)
	}
	if r.Code != 0 {
		return nil, rtt, &CloudError{Code: r.Code, Msg: r.Msg}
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

func cloudCode(err error) int {
	var ce *CloudError
	if errors.As(err, &ce) {
		return ce.Code
	}
	return 0
}
