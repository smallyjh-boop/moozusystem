package staffpass

import (
	"encoding/json"
	"os"
	"reflect"
	"testing"

	"moozu/gateway/internal/guestpass"
)

type vectors struct {
	TenantID, StoreID, GatewayCode, DeviceSecret, PassKey string
	Cases                                                 []struct {
		UserID, TechnicianID    int64 `json:",string"`
		Perms                   []string
		IssuedAtMs, ExpiresAtMs int64
		Name, ReturnOrigin      string
		Payload, Pass, Key      string
	}
	Invalid  []string
	Requests []struct{ Key, Method, URI, Ts, Nonce, Body, Sign string }
}

func load(t *testing.T) vectors {
	t.Helper()
	b, err := os.ReadFile("../../../backend/moozu-module-device/src/test/resources/staff-offline-pass/vectors.json")
	if err != nil {
		t.Fatal(err)
	}
	var v vectors
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatal(err)
	}
	return v
}

// 与 Java / 前端共用的测试向量
func TestSharedVectors(t *testing.T) {
	v := load(t)
	if DeriveKey(v.DeviceSecret) != v.PassKey {
		t.Fatal("子密钥派生不一致")
	}
	if guestpass.DeriveKey(v.DeviceSecret) == v.PassKey {
		t.Fatal("员工凭证与顾客凭证必须用不同的派生子密钥")
	}
	for _, c := range v.Cases {
		p := Pass{TenantID: v.TenantID, StoreID: v.StoreID, GatewayCode: v.GatewayCode, UserID: c.UserID, TechnicianID: c.TechnicianID,
			Perms: c.Perms, IssuedAtMs: c.IssuedAtMs, ExpiresAtMs: c.ExpiresAtMs, Name: c.Name, ReturnOrigin: c.ReturnOrigin}
		if Payload(p) != c.Payload || Sign(v.DeviceSecret, p) != c.Pass || Key(v.DeviceSecret, c.Pass) != c.Key {
			t.Fatalf("签发与向量不一致：%s", c.Name)
		}
		got, err := Verify(v.DeviceSecret, c.Pass)
		if err != nil || !reflect.DeepEqual(*got, p) {
			t.Fatalf("验签：%+v %v", got, err)
		}
		if _, err := Verify(v.DeviceSecret+"x", c.Pass); err == nil {
			t.Fatal("别的设备密钥应验不过")
		}
	}
	for _, bad := range v.Invalid {
		if _, err := Verify(v.DeviceSecret, bad); err == nil {
			t.Fatalf("篡改 / 格式错误应验不过：%q", bad)
		}
	}
	for _, r := range v.Requests {
		if !CheckRequest(r.Key, r.Method, r.URI, r.Ts, r.Nonce, []byte(r.Body), r.Sign) {
			t.Fatalf("请求签名与向量不一致：%s", r.URI)
		}
		if CheckRequest(r.Key, r.Method, r.URI, r.Ts, r.Nonce, []byte(r.Body+" "), r.Sign) {
			t.Fatal("请求体被改仍验过")
		}
	}
}

// 顾客凭证不能当员工凭证，反过来也不行
func TestNotInterchangeableWithGuestPass(t *testing.T) {
	v := load(t)
	g := guestpass.Sign(v.DeviceSecret, guestpass.Pass{TenantID: "101", StoreID: "202", GatewayCode: "gw-01", SessionID: 1, RoomID: 2, ExpiresAtMs: 1 << 50})
	if _, err := Verify(v.DeviceSecret, g); err == nil {
		t.Fatal("顾客凭证不能当员工凭证")
	}
	if _, err := guestpass.Verify(v.DeviceSecret, v.Cases[0].Pass); err == nil {
		t.Fatal("员工凭证不能当顾客凭证")
	}
}
