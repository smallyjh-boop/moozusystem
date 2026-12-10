package relay

import (
	"testing"

	"moozu/gateway/internal/store"
)

func TestApplyReportsOnlyChangesAndPersists(t *testing.T) {
	dir := t.TempDir()
	db, err := store.Open(dir)
	if err != nil {
		t.Fatal(err)
	}
	var changes []Change
	m := NewManager(db, func(c Change) { changes = append(changes, c) })
	sim := NewSim(1)
	m.Add("relay-1", 100, sim)
	if err := m.Apply("relay-1", true, 1000, "CLOUD", nil, false); err == nil {
		t.Fatal("模拟继电器第一次应执行失败")
	}
	if len(changes) != 0 {
		t.Fatal("失败不应上报")
	}
	v := int64(3)
	if err := m.Apply("relay-1", true, 2000, "CLOUD", &v, false); err != nil {
		t.Fatal(err)
	}
	if !sim.On() || len(changes) != 1 || changes[0].ChangedAtMs != 2000 || *changes[0].AppliedVersion != 3 {
		t.Fatalf("合闸并上报：%v", changes)
	}
	_ = m.Apply("relay-1", true, 3000, "CLOUD", nil, false)
	if len(changes) != 1 {
		t.Fatal("状态没变不重复上报")
	}
	if m.States()["relay-1"].ChangedAtMs != 2000 {
		t.Fatal("变化时间保持首次变化")
	}
	m.SetRoom(100, false, 4000)
	if sim.On() || len(changes) != 2 || m.States()["relay-1"].Source != "LOCAL" {
		t.Fatalf("按包房本地断电：%v", changes)
	}
	db.Close()

	// 重启：从本地库恢复状态并重新下发到驱动
	db2, _ := store.Open(dir)
	defer db2.Close()
	m2 := NewManager(db2, nil)
	sim2 := NewSim(0)
	_ = sim2.Set(true)
	m2.Add("relay-1", 100, sim2)
	if sim2.On() || m2.States()["relay-1"].ChangedAtMs != 4000 {
		t.Fatal("重启后应恢复为断电")
	}
}
