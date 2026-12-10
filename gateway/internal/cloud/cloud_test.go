package cloud

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"moozu/gateway/internal/clock"
)

// 与后端 DeviceCryptoTest、device_e2e.py 同一组测试向量
func TestDeviceSignVector(t *testing.T) {
	m := hmac.New(sha256.New, []byte("master-key-for-test"))
	m.Write([]byte("moozu-device|101|202|relay-01|1"))
	secret := hex.EncodeToString(m.Sum(nil))
	if secret != "5a34bb1836b28c505beb39be4839d44f7acbeeb4545a5645662a09d3e46fca7c" {
		t.Fatalf("派生密钥不一致：%s", secret)
	}
	got := DeviceSign(secret, "relay-01", "202", 1700000000000, "abcdefghijklmnop", "post",
		"/admin-api/device/channel/poll", []byte(`{"waitMs":0}`))
	if got != "158b618b9bc7da8036fa0efd444ef4918e052f7a7ea97e60a169ad3c1061e39f" {
		t.Fatalf("签名不一致：%s", got)
	}
}

func TestDeviceCallHeadersAndOffline(t *testing.T) {
	var seen *http.Request
	var body []byte
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen = r
		body, _ = io.ReadAll(r.Body)
		_ = json.NewEncoder(w).Encode(map[string]any{"code": 0, "data": map[string]any{"ok": true}})
	}))
	defer srv.Close()
	c := New(srv.URL, "7", "8", clock.New(), time.Second)
	c.DeviceCode, c.DeviceSecret = "gw-1", "s3cret"
	if _, _, err := c.Device("poll", map[string]any{"waitMs": 0}); err != nil {
		t.Fatal(err)
	}
	ts := seen.Header.Get("X-Device-Ts")
	var tsMs int64
	_ = json.Unmarshal([]byte(ts), &tsMs)
	want := DeviceSign("s3cret", "gw-1", "8", tsMs, seen.Header.Get("X-Device-Nonce"), "POST",
		"/admin-api/device/channel/poll", body)
	if seen.Header.Get("X-Device-Sign") != want || seen.Header.Get("tenant-id") != "7" || seen.Header.Get("X-Device-Store") != "8" {
		t.Fatalf("请求头不对：%v", seen.Header)
	}
	c.SetNetUp(false)
	if _, _, err := c.Device("poll", nil); err != ErrOffline {
		t.Fatalf("断网应返回 ErrOffline：%v", err)
	}
}

func TestBusinessErrorCode(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"code": CodeDeviceRevoked, "msg": "设备已吊销"})
	}))
	defer srv.Close()
	c := New(srv.URL, "7", "8", clock.New(), time.Second)
	_, _, err := c.Device("heartbeat", nil)
	if Code(err) != CodeDeviceRevoked {
		t.Fatalf("应解析出业务错误码：%v", err)
	}
}
