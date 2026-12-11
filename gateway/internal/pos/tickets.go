package pos

// 出品单去重（G3）：同一点单幂等键 + 档口只打一张。
//
// 两条打印路径都在本网关：
//   - 网关离线本地下单（员工代下单 / 顾客店内扫码）：place() 按档口本地打印
//   - 云端在线下单（顾客 4G 扫码、经网关转发的员工点单）：云端出品单经设备通道下发 svc.ticket 事件给本网关，
//     本网关按同一套档口 → 打印机配置打印（云端 moozu-module-device GatewaySvcTicketPrinter）
//
// 顾客在线点单超时但云端其实已成功、且网关还没镜像到这张单时，顾客端用同一幂等键转网关下单：两条路径都会想打。
// 先到的登记 printed_tickets(order_key, station) 并打印，后到的发现已登记、只累加 skipped 不再打印（两种先后顺序都覆盖）。
// 恢复后重放到云端：云端按幂等键去重（已有点单直接返回，不再建出品单），或新建的出品单标记"网关已打印"不下发，不会再触发打印。

import (
	"encoding/json"
	"fmt"
	"strings"

	"moozu/gateway/internal/printer"
)

// claimTicket 登记"该点单键的该档口出品单已打印"；返回 false 表示另一条路径已打印过（本次不要打印）
func (p *POS) claimTicket(orderKey, station, source, msgID string) bool {
	res, err := p.db.Exec(`INSERT OR IGNORE INTO printed_tickets(order_key, station, source, msg_id, at_ms, skipped)
		VALUES(?,?,?,?,?,0)`, orderKey, station, source, msgID, p.clock.NowMs())
	if err != nil {
		p.log("出品单登记失败（照常打印）：%v", err)
		return true
	}
	if n, _ := res.RowsAffected(); n == 1 {
		return true
	}
	_, _ = p.db.Exec(`UPDATE printed_tickets SET skipped = skipped + 1 WHERE order_key=? AND station=?`, orderKey, station)
	return false
}

// stationPrinter 档口 → 打印机设备编号（没单独配置的用默认出品打印机）
func (p *POS) stationPrinter(station string) string {
	if dev := p.ops.StationPrinters[station]; dev != "" {
		return dev
	}
	return p.ops.TicketPrinter
}

// ticketMsgID 出品单打印任务号（两条路径相同，ESC/POS 小票末尾打印 #任务号）
func ticketMsgID(orderKey, station string) string { return "svc-" + orderKey + "-" + station }

// CloudTicket 云端出品单（设备通道事件 svc.ticket 的 payload）
type CloudTicket struct {
	OrderKey string   `json:"orderKey"`
	OrderID  string   `json:"orderId"`
	Station  string   `json:"station"`
	Title    string   `json:"title"`
	Lines    []string `json:"lines"`
}

// 云端出品单处理结果（回报云端 svc.ticket.done 的 status）
const (
	TicketPrinted   = "PRINTED"    // 本次打印
	TicketDuplicate = "DUPLICATE"  // 同一点单键 + 档口已由网关打印过（离线本地下单），不再打印
	TicketNoPrinter = "NO_PRINTER" // 档口没有配置打印机（出品单留在云端档口列表）
)

// PrintCloudTicket 处理云端经设备通道下发的出品单：同一点单键 + 档口已打印过（网关离线时本地打过）则不再打印。
// 返回处理结果（TicketPrinted / TicketDuplicate / TicketNoPrinter），由设备通道回报云端确认
func (p *POS) PrintCloudTicket(raw json.RawMessage) (string, error) {
	var t CloudTicket
	if err := json.Unmarshal(raw, &t); err != nil {
		return "", err
	}
	t.OrderKey, t.Station = strings.TrimSpace(t.OrderKey), strings.ToUpper(strings.TrimSpace(t.Station))
	if t.OrderKey == "" || t.Station == "" {
		return "", fmt.Errorf("出品单缺少 orderKey / station")
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	dev := p.stationPrinter(t.Station)
	if _, ok := p.printers[dev]; !ok || t.Station == "NONE" {
		p.log("云端出品单 %s（%s）：档口没有配置打印机，跳过", t.OrderKey, t.Station)
		return TicketNoPrinter, nil
	}
	msgID := ticketMsgID(t.OrderKey, t.Station)
	if !p.claimTicket(t.OrderKey, t.Station, "CLOUD", msgID) {
		p.log("云端出品单 %s（%s）已由网关打印过，不重复打印", t.OrderKey, t.Station)
		return TicketDuplicate, nil
	}
	title := t.Title
	if title == "" {
		title = "出品单 " + t.Station
	}
	p.print(dev, printer.Job{MsgID: msgID, Title: title, Lines: t.Lines})
	return TicketPrinted, nil
}

// PrintedTickets 出品单打印记录（运维 / 演练）
func (p *POS) PrintedTickets() []map[string]any {
	p.mu.Lock()
	defer p.mu.Unlock()
	rows, err := p.db.Query(`SELECT order_key, station, source, msg_id, at_ms, skipped FROM printed_tickets ORDER BY at_ms`)
	if err != nil {
		return nil
	}
	defer rows.Close()
	out := []map[string]any{}
	for rows.Next() {
		var key, st, src, msg string
		var at, skipped int64
		if rows.Scan(&key, &st, &src, &msg, &at, &skipped) == nil {
			out = append(out, map[string]any{"orderKey": key, "station": st, "source": src, "msgId": msg, "atMs": at,
				"skipped": skipped})
		}
	}
	return out
}
