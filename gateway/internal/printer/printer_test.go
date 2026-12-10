package printer

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
)

func TestEncodeAndSimFile(t *testing.T) {
	data := Encode(Job{MsgID: "m1", Title: "结账单", Lines: []string{"房费 60.00", "啤酒 x2 30.00"}})
	if !bytes.HasPrefix(data, []byte{0x1b, '@'}) || !bytes.HasSuffix(data, []byte{0x1d, 'V', 66, 3}) {
		t.Fatalf("应以初始化开头、切纸结尾：% x", data)
	}
	if !bytes.Contains(data, []byte("结账单\n")) || !bytes.Contains(data, []byte("#m1\n")) {
		t.Fatal("应包含标题与消息编号")
	}
	if bytes.HasSuffix(Encode(Job{Lines: []string{"x"}, NoCut: true}), []byte{0x1d, 'V', 66, 3}) {
		t.Fatal("NoCut 不切纸")
	}
	p := &SimFile{Path: filepath.Join(t.TempDir(), "p.bin")}
	_ = p.Print(data)
	_ = p.Print(data)
	b, _ := os.ReadFile(p.Path)
	if len(b) != 2*len(data) {
		t.Fatal("追加写入")
	}
}
