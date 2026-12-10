package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"math/rand"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"time"

	"realtime-poc/internal/auth"
	"realtime-poc/internal/device"
	"realtime-poc/internal/metrics"
	"realtime-poc/internal/proto"
	"realtime-poc/internal/wsclient"
)

// bench-store：单店（可多店）晚高峰端到端。broker / cloud / gateway 各一个子进程，便于分别采 CPU/内存。
func benchStore(args []string) {
	fs := flag.NewFlagSet("bench-store", flag.ExitOnError)
	stores := fs.Int("stores", 1, "门店数")
	rooms := fs.Int("rooms", 50, "每店包房数（= 播放盒数）")
	staffN := fs.Int("staff", 20, "每店员工设备数")
	custPer := fs.Int("cust-per-room", 4, "每包房顾客连接数")
	songRate := fs.Float64("song-rate", 50, "点歌总速率（次/秒，所有门店合计）")
	songDur := fs.Duration("song-dur", 60*time.Second, "点歌阶段时长")
	churn := fs.Float64("churn", 0, "每 5 秒随机断开该比例的顾客连接（验证重连补齐），0 关闭")
	out := fs.String("out", "results/store", "结果目录")
	base := fs.Int("port-base", 14000, "端口基数：nats=+222 mqtt=+883 http=+822 ws=+80")
	fs.Parse(args)
	os.MkdirAll(*out, 0o755)
	os.RemoveAll(filepath.Join(*out, "js"))

	natsPort, mqttPort, httpPort, wsPort := *base+222, *base+883, *base+822, *base+80
	natsURL := fmt.Sprintf("nats://127.0.0.1:%d", natsPort)
	mqttURL := fmt.Sprintf("tcp://127.0.0.1:%d", mqttPort)
	wsURL := fmt.Sprintf("ws://127.0.0.1:%d/ws", wsPort)

	br := spawn(*out, "broker", "broker", "-nats-port", fmt.Sprint(natsPort), "-mqtt-port", fmt.Sprint(mqttPort), "-http-port", fmt.Sprint(httpPort), "-store-dir", filepath.Join(*out, "js"))
	defer br.stop(10 * time.Second)
	waitTCP(fmt.Sprintf("127.0.0.1:%d", mqttPort), 20*time.Second)
	cl := spawn(*out, "cloud", "cloud", "-nats", natsURL, "-mqtt", mqttURL)
	defer cl.stop(5 * time.Second)
	gw := spawn(*out, "gateway", "gateway", "-nats", natsURL, "-listen", fmt.Sprintf("127.0.0.1:%d", wsPort))
	defer gw.stop(5 * time.Second)
	waitTCP(fmt.Sprintf("127.0.0.1:%d", wsPort), 10*time.Second)
	time.Sleep(time.Second)
	names := map[int]string{br.pid(): "nats-broker", cl.pid(): "cloud", gw.pid(): "ws-gateway"}

	var (
		hOpenDev, hOpenAck, hOpenStaff  metrics.Hist
		hSongBox, hSongCust, hSongStaff metrics.Hist
	)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	type roomKey struct{ s, r string }
	devs := map[roomKey]*device.Device{}
	var allDevs []*device.Device
	t0 := time.Now()
	for si := 0; si < *stores; si++ {
		st := fmt.Sprintf("s%04d", si)
		for ri := 0; ri < *rooms; ri++ {
			rm := fmt.Sprintf("r%02d", ri)
			d := device.New(device.Config{MQTTURL: mqttURL, Store: st, Room: rm,
				OnDesired: func(doc proto.ShadowDoc, _ time.Time) {
					if doc.State.Power {
						hOpenDev.AddSinceNS(doc.TS)
					}
				},
				OnSong: func(req proto.SongReq, _ time.Time) { hSongBox.AddSinceNS(req.TS) },
			})
			devs[roomKey{st, rm}] = d
			allDevs = append(allDevs, d)
			d.Start()
		}
	}
	for _, d := range allDevs {
		<-d.Connected
	}
	log.Printf("%d devices connected in %v", len(allDevs), time.Since(t0))

	// 员工与顾客连接
	type seenKey struct {
		c   *wsclient.Client
		ref string
	}
	var seenMu sync.Mutex
	seen := map[seenKey]bool{}
	first := func(c *wsclient.Client, ref string) bool {
		seenMu.Lock()
		defer seenMu.Unlock()
		k := seenKey{c, ref}
		if seen[k] {
			return false
		}
		seen[k] = true
		return true
	}
	var staff, custs []*wsclient.Client
	custByRoom := map[roomKey][]*wsclient.Client{}
	custRoom := map[*wsclient.Client]string{}
	staffByStore := map[string][]*wsclient.Client{}
	t0 = time.Now()
	for si := 0; si < *stores; si++ {
		st := fmt.Sprintf("s%04d", si)
		for i := 0; i < *staffN; i++ {
			c := &wsclient.Client{URL: wsURL, Token: auth.Issue(auth.RoleStaff, st, "", 12*time.Hour), Store: st, Strict: true}
			c.OnDelta = func(d *proto.Delta, _ time.Time) {
				if d.Ev == "status" && d.State != nil && d.Ref != "" {
					switch d.State.Status {
					case "opening":
						if first(c, d.Ref+"/opening") {
							hOpenAck.AddSinceNS(d.TS)
						}
					case "open":
						if first(c, d.Ref+"/open") {
							hOpenStaff.AddSinceNS(d.TS)
						}
					}
				}
				if d.Ev == "queue" && d.Ref != "" && first(c, d.Ref) {
					hSongStaff.AddSinceNS(d.TS)
				}
			}
			staff = append(staff, c)
			staffByStore[st] = append(staffByStore[st], c)
			go c.Run(ctx)
		}
		for ri := 0; ri < *rooms; ri++ {
			rm := fmt.Sprintf("r%02d", ri)
			for k := 0; k < *custPer; k++ {
				c := &wsclient.Client{URL: wsURL, Token: auth.Issue(auth.RoleCustomer, st, rm, 12*time.Hour), Store: st}
				c.OnDelta = func(d *proto.Delta, _ time.Time) {
					if d.Ev == "queue" && d.Ref != "" && first(c, d.Ref) {
						hSongCust.AddSinceNS(d.TS)
					}
				}
				custs = append(custs, c)
				custRoom[c] = rm
				custByRoom[roomKey{st, rm}] = append(custByRoom[roomKey{st, rm}], c)
				go c.Run(ctx)
			}
		}
	}
	all := append(append([]*wsclient.Client{}, staff...), custs...)
	for _, c := range all {
		for c.Snapshots.Load() == 0 {
			time.Sleep(10 * time.Millisecond)
		}
	}
	log.Printf("%d staff + %d customer ws connected in %v", len(staff), len(custs), time.Since(t0))
	time.Sleep(time.Second)

	stopWatch := metrics.Watch([]int{br.pid(), cl.pid(), gw.pid()}, 500*time.Millisecond)

	// ---- 阶段 1：开台风暴（所有包房同时开台，员工分摊） ----
	log.Printf("phase 1: open all rooms")
	var wg sync.WaitGroup
	var idn atomic.Int64
	for si := 0; si < *stores; si++ {
		st := fmt.Sprintf("s%04d", si)
		ss := staffByStore[st]
		for ri := 0; ri < *rooms; ri++ {
			wg.Add(1)
			go func(c *wsclient.Client, rm string) {
				defer wg.Done()
				c.Send(proto.Cmd{ID: fmt.Sprintf("open-%d", idn.Add(1)), Kind: "open_room", Store: st, Room: rm, TS: time.Now().UnixNano()})
			}(ss[ri%len(ss)], fmt.Sprintf("r%02d", ri))
		}
	}
	wg.Wait()
	wantOpen := *stores * *rooms * *staffN
	dl := time.Now().Add(30 * time.Second)
	for hOpenStaff.Count() < wantOpen && time.Now().Before(dl) {
		time.Sleep(50 * time.Millisecond)
	}
	log.Printf("open: dev %v", hOpenDev.Summary())
	log.Printf("open: staff-ack(opening) %v", hOpenAck.Summary())
	log.Printf("open: staff-open %v", hOpenStaff.Summary())
	openWatch := stopWatch()
	stopWatch = metrics.Watch([]int{br.pid(), cl.pid(), gw.pid()}, 500*time.Millisecond)

	// ---- 阶段 2：点歌（顾客点歌 → 网关 → 云端 → MQTT → 播放盒 → 队列镜像 → 网关 → 所有端） ----
	log.Printf("phase 2: songs %.0f/s for %v churn=%.2f", *songRate, *songDur, *churn)
	var sent, sendErr atomic.Int64
	var drops atomic.Int64
	if *churn > 0 {
		go func() {
			t := time.NewTicker(5 * time.Second)
			defer t.Stop()
			for {
				select {
				case <-ctx.Done():
					return
				case <-t.C:
					for _, c := range custs {
						if rand.Float64() < *churn {
							c.Drop()
							drops.Add(1)
						}
					}
					for _, c := range staff {
						if rand.Float64() < *churn {
							c.Drop()
							drops.Add(1)
						}
					}
				}
			}
		}()
	}
	interval := time.Duration(float64(time.Second) / *songRate)
	end := time.Now().Add(*songDur)
	next := time.Now()
	for time.Now().Before(end) {
		c := custs[rand.Intn(len(custs))]
		rm := custRoom[c]
		n := idn.Add(1)
		cmd := proto.Cmd{ID: fmt.Sprintf("song-%d", n), Kind: "song", Store: c.Store, Room: rm,
			Song: &proto.Song{ID: fmt.Sprintf("song-%d", n), Title: "歌曲"}, TS: time.Now().UnixNano()}
		if err := c.Send(cmd); err != nil {
			sendErr.Add(1)
		} else {
			sent.Add(1)
		}
		next = next.Add(interval)
		if d := time.Until(next); d > 0 {
			time.Sleep(d)
		}
	}
	time.Sleep(3 * time.Second)
	songWatch := stopWatch()

	// ---- 一致性检查：播放盒本地队列 == 员工视图 == 顾客视图 ----
	mismatch := 0
	for k, d := range devs {
		box := d.Queue()
		check := func(c *wsclient.Client) {
			r, ok := c.Rooms()[k.r]
			if !ok || len(r.Queue) != len(box) || r.Status != "open" || !r.Power {
				mismatch++
				return
			}
			for i := range box {
				if box[i].ID != r.Queue[i].ID {
					mismatch++
					return
				}
			}
		}
		for _, c := range staffByStore[k.s] {
			check(c)
		}
		for _, c := range custByRoom[k] {
			check(c)
		}
	}
	var gaps, snaps, reconn int64
	for _, c := range all {
		gaps += c.Gaps.Load()
		snaps += c.Snapshots.Load()
		reconn += c.Connects.Load() - 1
	}
	var gwStats map[string]int64
	// 从 gateway /stats 拿 resume/snapshot 计数
	getJSON(fmt.Sprintf("http://127.0.0.1:%d/stats", wsPort), &gwStats)

	res := map[string]any{
		"config": map[string]any{"stores": *stores, "rooms": *rooms, "staff": *staffN, "cust_per_room": *custPer,
			"song_rate": *songRate, "song_dur": songDur.String(), "churn": *churn},
		"connections": map[string]int{"devices": len(allDevs), "staff_ws": len(staff), "customer_ws": len(custs)},
		"open_room": map[string]any{
			"cmd_to_device_desired":       row(hOpenDev.Summary()),
			"cmd_to_staff_opening":        row(hOpenAck.Summary()),
			"cmd_to_staff_open_confirmed": row(hOpenStaff.Summary()),
		},
		"song": map[string]any{
			"sent": sent.Load(), "send_err": sendErr.Load(),
			"customer_to_box":            row(hSongBox.Summary()),
			"customer_to_room_customers": row(hSongCust.Summary()),
			"customer_to_staff":          row(hSongStaff.Summary()),
		},
		"consistency": map[string]any{"view_mismatch": mismatch, "staff_seq_gaps": gaps, "client_reconnects": reconn,
			"client_snapshots": snaps, "churn_drops": drops.Load(), "gateway": gwStats},
		"procs_open_phase": procRows(openWatch, names),
		"procs_song_phase": procRows(songWatch, names),
	}
	writeJSON(filepath.Join(*out, "result.json"), res)
	log.Printf("songs sent=%d err=%d", sent.Load(), sendErr.Load())
	log.Printf("song: customer->box %v", hSongBox.Summary())
	log.Printf("song: customer->room customers %v", hSongCust.Summary())
	log.Printf("song: customer->staff %v", hSongStaff.Summary())
	log.Printf("consistency: mismatch=%d gaps=%d reconnects=%d snapshots=%d drops=%d gw=%v", mismatch, gaps, reconn, snaps, drops.Load(), gwStats)
	log.Printf("procs (open phase):")
	printProcs(openWatch, names)
	log.Printf("procs (song phase):")
	printProcs(songWatch, names)
	cancel()
	for _, d := range allDevs {
		d.Stop()
	}
}
