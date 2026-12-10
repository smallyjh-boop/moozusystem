// Package printer 打印驱动接口 + ESC/POS 编码 + 模拟打印机（字节追加写入文件）。
package printer

import (
	"bytes"
	"fmt"
	"os"
	"sync"
)

// Job 打印任务（云端事件 printer.print 的 payload）
type Job struct {
	MsgID string   `json:"msgId"`
	Title string   `json:"title"`
	Lines []string `json:"lines"`
	// Cut 打印后切纸（默认切）
	NoCut bool `json:"noCut"`
}

// Driver 打印驱动。真实实现：USB（/dev/usb/lp0）、网口 9100、蓝牙；字节流就是 ESC/POS
type Driver interface {
	Print(data []byte) error
	Healthy() bool
}

// ESC/POS 指令
var (
	escInit      = []byte{0x1b, '@'}
	escAlignC    = []byte{0x1b, 'a', 1}
	escAlignL    = []byte{0x1b, 'a', 0}
	escBoldOn    = []byte{0x1b, 'E', 1}
	escBoldOff   = []byte{0x1b, 'E', 0}
	escDoubleOn  = []byte{0x1d, '!', 0x11}
	escDoubleOff = []byte{0x1d, '!', 0x00}
	escFeedCut   = []byte{0x1d, 'V', 66, 3} // 走纸 3 行后半切
)

// Encode 把任务编码为 ESC/POS 字节。文本按 UTF-8 输出（中文打印机需切换到 GB18030 时由驱动转换，见 README）
func Encode(job Job) []byte {
	var b bytes.Buffer
	b.Write(escInit)
	if job.Title != "" {
		b.Write(escAlignC)
		b.Write(escBoldOn)
		b.Write(escDoubleOn)
		b.WriteString(job.Title + "\n")
		b.Write(escDoubleOff)
		b.Write(escBoldOff)
		b.Write(escAlignL)
	}
	for _, l := range job.Lines {
		b.WriteString(l + "\n")
	}
	if job.MsgID != "" {
		b.WriteString(fmt.Sprintf("#%s\n", job.MsgID))
	}
	if !job.NoCut {
		b.Write(escFeedCut)
	}
	return b.Bytes()
}

// SimFile 模拟打印机：ESC/POS 字节追加写入文件
type SimFile struct {
	mu   sync.Mutex
	Path string
}

func (s *SimFile) Print(data []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	f, err := os.OpenFile(s.Path, os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0o640)
	if err != nil {
		return err
	}
	defer f.Close()
	_, err = f.Write(data)
	return err
}

func (s *SimFile) Healthy() bool { return s.Path != "" }
