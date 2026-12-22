package clock

import (
	"strings"
	"testing"
	"time"
)

func TestAnchorAndUUIDv7(t *testing.T) {
	c := New()
	if c.Anchored() {
		t.Fatal("未锚定")
	}
	c.Anchor(1_000_000, 10*time.Millisecond)
	if !c.Anchored() || c.NowMs() < 1_000_005 || c.NowMs() > 1_000_500 {
		t.Fatalf("锚定后按云端时间：%d", c.NowMs())
	}
	c.Anchor(0, 0) // 无效的服务器时间不覆盖锚点
	if c.NowMs() < 1_000_005 {
		t.Fatal("无效锚点被忽略")
	}
	id := NewUUIDv7(1_700_000_000_000)
	if len(id) != 36 || id[14] != '7' || !strings.HasPrefix(id, "018bcfe5") {
		t.Fatalf("UUIDv7：%s", id)
	}
}

func TestRoomFee(t *testing.T) {
	if RoomFee(6000, RoomMinutes(0, 90*60_000_000)) != 9000 {
		t.Fatal("1.5 小时 = 9000")
	}
	if RoomFee(100, RoomMinutes(0, 59_999_999)) != 0 || RoomMinutes(10, 0) != 0 {
		t.Fatal("不足一分钟按 0")
	}
	if RoomFee(70, RoomMinutes(0, 60_000_000)) != 1 { // 70/60 = 1.17 → 1
		t.Fatal("四舍五入")
	}
}
