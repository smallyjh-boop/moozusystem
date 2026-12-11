package guestpass

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"os"
	"path/filepath"
	"strconv"
	"testing"
)

// 与 Java 共用的测试向量（backend/moozu-module-device/src/test/resources/guest-offline-pass/vectors.json）
type vectors struct {
	MasterKey     string `json:"masterKey"`
	TenantID      string `json:"tenantId"`
	StoreID       string `json:"storeId"`
	GatewayCode   string `json:"gatewayCode"`
	SecretVersion int    `json:"secretVersion"`
	DeviceSecret  string `json:"deviceSecret"`
	PassKey       string `json:"passKey"`
	Cases         []struct {
		SessionID   string `json:"sessionId"`
		RoomID      string `json:"roomId"`
		ExpiresAtMs int64  `json:"expiresAtMs"`
		Payload     string `json:"payload"`
		Pass        string `json:"pass"`
	} `json:"cases"`
	Invalid   []string `json:"invalid"`
	RoomCases []struct {
		RoomID      string `json:"roomId"`
		ExpiresAtMs int64  `json:"expiresAtMs"`
		IssuedAtMs  int64  `json:"issuedAtMs"`
		Payload     string `json:"payload"`
		Pass        string `json:"pass"`
	} `json:"roomCases"`
	StickerKeyRoom7 string `json:"stickerKeyRoom7"`
}

func load(t *testing.T) vectors {
	b, err := os.ReadFile(filepath.Join("..", "..", "..", "backend", "moozu-module-device", "src", "test", "resources",
		"guest-offline-pass", "vectors.json"))
	if err != nil {
		t.Fatalf("读共享测试向量：%v", err)
	}
	var v vectors
	if err := json.Unmarshal(b, &v); err != nil {
		t.Fatal(err)
	}
	return v
}

func TestSharedVectors(t *testing.T) {
	v := load(t)
	m := hmac.New(sha256.New, []byte(v.MasterKey))
	m.Write([]byte("moozu-device|" + v.TenantID + "|" + v.StoreID + "|" + v.GatewayCode + "|" + strconv.Itoa(v.SecretVersion)))
	if got := hex.EncodeToString(m.Sum(nil)); got != v.DeviceSecret {
		t.Fatalf("设备密钥派生与云端不一致：%s", got)
	}
	if got := DeriveKey(v.DeviceSecret); got != v.PassKey {
		t.Fatalf("凭证子密钥不一致：%s", got)
	}
	for _, c := range v.Cases {
		sess, _ := strconv.ParseInt(c.SessionID, 10, 64)
		room, _ := strconv.ParseInt(c.RoomID, 10, 64)
		want := Pass{TenantID: v.TenantID, StoreID: v.StoreID, GatewayCode: v.GatewayCode, SessionID: sess, RoomID: room,
			ExpiresAtMs: c.ExpiresAtMs}
		if Payload(want) != c.Payload {
			t.Fatalf("载荷不一致：%s", Payload(want))
		}
		if got := Sign(v.DeviceSecret, want); got != c.Pass {
			t.Fatalf("签发结果与 Java 不一致：%s", got)
		}
		p, err := Verify(v.DeviceSecret, c.Pass)
		if err != nil || *p != want {
			t.Fatalf("验签：%v %+v", err, p)
		}
		if _, err := Verify(DeriveKey("another-device-secret"), c.Pass); err == nil {
			t.Fatal("别的设备密钥验不过")
		}
	}
	for _, s := range v.Invalid {
		if _, err := Verify(v.DeviceSecret, s); err == nil {
			t.Fatalf("篡改 / 格式错误的凭证应被拒：%q", s)
		}
	}
	if _, err := Verify("", v.Cases[0].Pass); err == nil {
		t.Fatal("网关没配设备密钥时一律拒绝")
	}
}

// 包房级凭证（G2）与店内码：与 Java 共用向量；店内码凭证（网关自己签发）往返
func TestRoomPassVectorsAndSticker(t *testing.T) {
	v := load(t)
	if len(v.RoomCases) == 0 {
		t.Fatal("缺少包房级凭证向量")
	}
	for _, c := range v.RoomCases {
		room, _ := strconv.ParseInt(c.RoomID, 10, 64)
		want := Pass{TenantID: v.TenantID, StoreID: v.StoreID, GatewayCode: v.GatewayCode, RoomID: room,
			ExpiresAtMs: c.ExpiresAtMs, Kind: KindRoom, IssuedAtMs: c.IssuedAtMs}
		if Payload(want) != c.Payload {
			t.Fatalf("包房级载荷：%s", Payload(want))
		}
		if got := Sign(v.DeviceSecret, want); got != c.Pass {
			t.Fatalf("包房级签发与 Java 不一致：%s", got)
		}
		p, err := Verify(v.DeviceSecret, c.Pass)
		if err != nil || *p != want {
			t.Fatalf("包房级验签：%v %+v", err, p)
		}
	}
	if got := StickerKey(v.DeviceSecret, 7); got != v.StickerKeyRoom7 {
		t.Fatalf("桌贴码密钥：%s", got)
	}
	if !CheckStickerKey(v.DeviceSecret, 7, v.StickerKeyRoom7) || CheckStickerKey(v.DeviceSecret, 8, v.StickerKeyRoom7) ||
		CheckStickerKey("", 7, "") {
		t.Fatal("桌贴码密钥只对本包房有效")
	}
	gw := Pass{TenantID: "1", StoreID: "2", GatewayCode: "gw", RoomID: 5, ExpiresAtMs: 9, Kind: KindGateway,
		SessionRef: "0190-abc", IssuedAtMs: 3}
	p, err := Verify("s", Sign("s", gw))
	if err != nil || *p != gw {
		t.Fatalf("店内码凭证往返：%v %+v", err, p)
	}
	// 8 段但会话字段是数字、或 GW: 后为空：拒绝
	for _, bad := range []string{"v1|1|2|gw|5|5|9|3", "v1|1|2|gw|GW:|5|9|3", "v1|1|2|gw|LOCAL|5|9"} {
		body := base64.RawURLEncoding.EncodeToString([]byte(bad))
		if _, err := Verify("s", body+"."+base64.RawURLEncoding.EncodeToString(mac(DeriveKey("s"), body))); err == nil {
			t.Fatalf("格式错误应被拒：%s", bad)
		}
	}
}
