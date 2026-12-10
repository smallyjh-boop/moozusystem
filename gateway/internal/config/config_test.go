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
