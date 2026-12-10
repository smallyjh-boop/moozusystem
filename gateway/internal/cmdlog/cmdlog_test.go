package cmdlog

import (
	"testing"

	"moozu/gateway/internal/store"
)

func TestHashChainDetectsTampering(t *testing.T) {
	db, err := store.Open(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	for i, typ := range []string{"OPEN", "ADD_ITEM", "SETTLE", "PAY"} {
		tx, _ := db.Begin()
		cmd := &Command{Type: typ, IdempotencyKey: "k" + string(rune('a'+i)), SessionRef: "s1", Offline: true}
		if err := Append(tx, cmd, Pending, 3, true); err != nil {
			t.Fatal(err)
		}
		if err := tx.Commit(); err != nil {
			t.Fatal(err)
		}
		if cmd.Seq != int64(i+1) {
			t.Fatalf("序号应单调：%d", cmd.Seq)
		}
	}
	if ok, n := Verify(db); !ok || n != 4 {
		t.Fatalf("完整的链应通过：%v %d", ok, n)
	}
	if PendingCount(db) != 4 {
		t.Fatal("待重放 4 条")
	}
	cmds, err := Load(db, `state='PENDING'`, 10)
	if err != nil || len(cmds) != 4 || cmds[2].Type != "SETTLE" {
		t.Fatalf("按序读取：%v %v", cmds, err)
	}
	// 篡改第 2 条的内容
	if _, err := db.Exec(`UPDATE command_log SET payload=replace(payload, 'ADD_ITEM', 'VOID') WHERE seq=2`); err != nil {
		t.Fatal(err)
	}
	if ok, n := Verify(db); ok || n != 1 {
		t.Fatalf("篡改应被发现、断在第 2 条：%v %d", ok, n)
	}
	// 删单（删掉中间一条）同样被发现
	db.Exec(`UPDATE command_log SET payload=replace(payload, 'VOID', 'ADD_ITEM') WHERE seq=2`)
	if ok, _ := Verify(db); !ok {
		t.Fatal("还原后应通过")
	}
	db.Exec(`DELETE FROM command_log WHERE seq=3`)
	if ok, n := Verify(db); ok || n != 2 {
		t.Fatalf("删单应被发现：%v %d", ok, n)
	}
}
