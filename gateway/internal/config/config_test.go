package config

import (
	"os"
	"path/filepath"
	"testing"
)

func TestLoadExampleAndValidate(t *testing.T) {
	c, err := Load(filepath.Join("..", "..", "deploy", "gateway.example.json"))
	if err != nil {
		t.Fatalf("示例配置应能加载：%v", err)
	}
	if c.Channel.PollWaitMs <= 0 || c.Lease.HeartbeatMs <= 0 || len(c.Relays) == 0 || c.Relays[0].RoomID == 0 {
		t.Fatalf("默认值 / 字符串编号：%+v", c)
	}
	bad := filepath.Join(t.TempDir(), "bad.json")
	_ = os.WriteFile(bad, []byte(`{"cloud":{"baseUrl":"x"},"lease":{"enabled":true},
		"relays":[{"deviceCode":"r"},{"deviceCode":"r"}]}`), 0o600)
	if _, err := Load(bad); err == nil {
		t.Fatal("缺必填项、重复设备编号应报错")
	}
}

func TestLanListenRequiresLocalAPIToken(t *testing.T) {
	c := &Config{Cloud: Cloud{BaseURL: "x", TenantID: "1", StoreID: "2", DeviceCode: "gw", DeviceSecret: "s"},
		Listen: "0.0.0.0:8090"}
	if err := c.Validate(); err == nil {
		t.Fatal("监听店内网段且没有 localApiToken 应报错")
	}
	c.LocalAPIToken = "0123456789abcdef"
	if err := c.Validate(); err != nil {
		t.Fatalf("配了口令应通过：%v", err)
	}
	c.LocalAPIToken, c.Listen = "", "127.0.0.1:8090"
	if err := c.Validate(); err != nil {
		t.Fatalf("本机监听无口令应通过：%v", err)
	}
}
