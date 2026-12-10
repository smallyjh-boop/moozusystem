package main

import (
	"regexp"
	"testing"
	"time"
)

// 与后端 EdgeRulesTest 同一向量（Python hmac 独立计算）
func TestSignMatchesBackend(t *testing.T) {
	got := Sign("k", "gw-01", "123", "7", 1_700_000_000_000, "post", "/admin-api/trade/session/open")
	if got != "72f13ce24c92d57710e6772208fb8796227e5a34a3fe966f5c5120882ab43bbd" {
		t.Fatal(got)
	}
}

func TestUUIDv7(t *testing.T) {
	re := regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`)
	a := NewUUIDv7(1_700_000_000_000)
	b := NewUUIDv7(1_700_000_000_001)
	if !re.MatchString(a) || !re.MatchString(b) || a >= b {
		t.Fatal(a, b)
	}
}

// 与后端 RoomFeeCalculator 一致：分钟向下取整，四舍五入
func TestRoomFee(t *testing.T) {
	cases := []struct{ perHour, ms, want int64 }{
		{10000, 59_999, 0}, {10000, 60_000, 167}, {10000, 90 * 60_000, 15000}, {9900, 7 * 60_000, 1155},
	}
	for _, c := range cases {
		if got := RoomFee(c.perHour, 0, c.ms); got != c.want {
			t.Errorf("RoomFee(%d, %d) = %d, want %d", c.perHour, c.ms, got, c.want)
		}
	}
}

func TestClockAnchoredMonotonic(t *testing.T) {
	c := NewClock()
	c.Anchor(1_000_000, 0)
	time.Sleep(20 * time.Millisecond)
	n := c.NowMs()
	if n < 1_000_020 || n > 1_000_500 {
		t.Fatal(n)
	}
}
