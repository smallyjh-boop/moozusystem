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

	drv := filepath.Join(t.TempDir(), "drv.json")
	_ = os.WriteFile(drv, []byte(`{"cloud":{"baseUrl":"x","tenantId":"1","storeId":"2","deviceCode":"g","deviceSecret":"s"},
		"relays":[{"deviceCode":"r1","driver":"modbus-tcp","addr":"10.0.0.8","coil":2,"unitId":3,"verify":true}],
		"printers":[{"deviceCode":"p1","driver":"tcp9100","addr":"10.0.0.9"}]}`), 0o600)
	c2, err := Load(drv)
	if err != nil || c2.Relays[0].Coil != 2 || *c2.Relays[0].UnitID != 3 || c2.Printers[0].Addr != "10.0.0.9" {
		t.Fatalf("真实驱动配置：%v %+v", err, c2)
	}
	_ = os.WriteFile(drv, []byte(`{"cloud":{"baseUrl":"x","tenantId":"1","storeId":"2","deviceCode":"g","deviceSecret":"s"},
		"relays":[{"deviceCode":"r1","driver":"modbus-tcp"},{"deviceCode":"r2","driver":"gpio"}],
		"printers":[{"deviceCode":"p1","driver":"tcp9100"}]}`), 0o600)
	if _, err := Load(drv); err == nil {
		t.Fatal("缺 addr、未知驱动应报错")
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
