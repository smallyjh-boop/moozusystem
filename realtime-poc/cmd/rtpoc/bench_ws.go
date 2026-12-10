package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"math/rand"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/nats-io/nats.go"

	"realtime-poc/internal/auth"
	"realtime-poc/internal/metrics"
	"realtime-poc/internal/proto"
	"realtime-poc/internal/wsclient"
)

// bench-ws：broker + cloud + K 个网关进程 + M 个客户端进程；驱动端经 NATS 向云端发"公告"指令，
// 云端分配序号后发布增量，网关扇出到每个连接。测：网关内存/CPU、稳态与突发广播延迟。
//
// 容器 ulimit -n 硬限制 20000 且无 CAP_SYS_RESOURCE，单进程最多约 1.9 万连接，
// 所以 5 万连接需要在同一台机器上跑多个网关进程（SO_REUSEPORT 或多端口均可，这里用多端口）。
func benchWS(args []string) {
	fs := flag.NewFlagSet("bench-ws", flag.ExitOnError)
	conns := fs.Int("conns", 50000, "总连接数")
	gws := fs.Int("gateways", 3, "网关进程数")
	cprocs := fs.Int("client-procs", 4, "客户端进程数")
	perStore := fs.Int("per-store", 50, "每门店连接数（10% 员工，其余顾客）")
	rate := fs.Float64("rate", 200, "稳态公告速率（条/秒，随机门店）")
	steady := fs.Duration("steady", 30*time.Second, "稳态阶段时长")
	bursts := fs.Int("bursts", 5, "突发次数：每次给所有门店各发 1 条（全量扇出）")
	restart := fs.Bool("restart-gw", false, "最后杀掉 gateway0 并原端口重启，测重连风暴恢复时间")
	out := fs.String("out", "results/ws", "结果目录")
	base := fs.Int("port-base", 24000, "端口基数")
	fs.Parse(args)
	os.MkdirAll(*out, 0o755)
	os.RemoveAll(filepath.Join(*out, "js"))
	natsPort, mqttPort := *base+222, *base+883
	natsURL := fmt.Sprintf("nats://127.0.0.1:%d", natsPort)
	mqttURL := fmt.Sprintf("tcp://127.0.0.1:%d", mqttPort)
	br := spawn(*out, "broker", "broker", "-nats-port", fmt.Sprint(natsPort), "-mqtt-port", fmt.Sprint(mqttPort), "-http-port", "0", "-store-dir", filepath.Join(*out, "js"))
	defer br.stop(10 * time.Second)
	waitTCP(fmt.Sprintf("127.0.0.1:%d", mqttPort), 20*time.Second)
	cl := spawn(*out, "cloud", "cloud", "-nats", natsURL, "-mqtt", mqttURL, "-pub-conns", "1")
	defer cl.stop(5 * time.Second)
	names := map[int]string{br.pid(): "nats", cl.pid(): "cloud"}
	var gwPids []int
	var urls []string
	var gwChildren []*child
	for i := 0; i < *gws; i++ {
		addr := fmt.Sprintf("127.0.0.1:%d", *base+100+i)
		g := spawn(*out, fmt.Sprintf("gateway%d", i), "gateway", "-nats", natsURL, "-listen", addr)
		defer g.stop(10 * time.Second)
		gwChildren = append(gwChildren, g)
		waitTCP(addr, 10*time.Second)
		urls = append(urls, "ws://"+addr+"/ws")
		gwPids = append(gwPids, g.pid())
		names[g.pid()] = fmt.Sprintf("gateway%d", i)
	}
	time.Sleep(500 * time.Millisecond)
	idle := map[int]metrics.ProcSample{}
	for _, p := range gwPids {
		idle[p], _ = metrics.ReadProc(p)
	}
	stores := (*conns + *perStore - 1) / *perStore
	per := (*conns + *cprocs - 1) / *cprocs
	var clients []*child
	t0 := time.Now()
	for i := 0; i < *cprocs; i++ {
		n := min(per, *conns-i*per)
		c := spawn(*out, fmt.Sprintf("clients%d", i), "ws-clients", "-urls", strings.Join(urls, ","), "-n", fmt.Sprint(n),
			"-offset", fmt.Sprint(i*per), "-per-store", fmt.Sprint(*perStore), "-out", filepath.Join(*out, fmt.Sprintf("clients%d", i)))
		clients = append(clients, c)
		names[c.pid()] = fmt.Sprintf("clients%d", i)
	}
	// 等连接建立
	var total int64
	lastChange, lastTotal := time.Now(), int64(-1)
	for {
		total = 0
		for _, u := range urls {
			var st map[string]int64
			if getJSON(strings.Replace(strings.Replace(u, "ws://", "http://", 1), "/ws", "/stats", 1), &st) == nil {
				total += st["conns"]
			}
		}
		if total != lastTotal {
			lastTotal, lastChange = total, time.Now()
		}
		if total >= int64(*conns) || time.Since(lastChange) > 20*time.Second {
			break
		}
		time.Sleep(time.Second)
	}
	connectDur := time.Since(t0)
	log.Printf("connected %d/%d in %v", total, *conns, connectDur)
	time.Sleep(5 * time.Second) // 等快照发完、GC 平稳
	var connected []metrics.ProcSample
	var gwRSS float64
	for _, p := range gwPids {
		s, _ := metrics.ReadProc(p)
		connected = append(connected, s)
		gwRSS += float64(s.RSSKB-idle[p].RSSKB) / 1024
	}
	log.Printf("gateway RSS delta total %.0fMB => %.1f KB/conn", gwRSS, gwRSS*1024/float64(total))

	nc, err := nats.Connect(natsURL)
	if err != nil {
		log.Fatal(err)
	}
	defer nc.Close()
	// 分段计时：指令 ts → 云端发布的增量到达 NATS 订阅者（= 驱动发布 + 云端处理 + NATS），用于拆分突发延迟
	var hCloudSteady, hCloudBurst metrics.Hist
	csub, _ := nc.Subscribe(proto.SubjDeltaAll, func(m *nats.Msg) {
		var d proto.Delta
		if json.Unmarshal(m.Data, &d) == nil {
			switch d.Text {
			case "steady":
				hCloudSteady.AddSinceNS(d.TS)
			case "burst":
				hCloudBurst.AddSinceNS(d.TS)
			}
		}
	})
	csub.SetPendingLimits(-1, -1)
	pids := append([]int{br.pid(), cl.pid()}, gwPids...)
	for _, c := range clients {
		pids = append(pids, c.pid())
	}
	var idn atomic.Int64
	pub := func(store, tag string) {
		b, _ := json.Marshal(proto.Cmd{ID: fmt.Sprintf("n%d", idn.Add(1)), Kind: "notice", Store: store, Text: tag, TS: time.Now().UnixNano()})
		nc.Publish(proto.SubjCmd(store), b)
	}
	storeID := func(i int) string { return fmt.Sprintf("w%05d", i) }

	// 稳态
	log.Printf("steady: %.0f notices/s for %v (~%.0f msgs/s fan-out)", *rate, *steady, *rate*float64(*perStore))
	w := metrics.Watch(pids, time.Second)
	interval := time.Duration(float64(time.Second) / *rate)
	end, next := time.Now().Add(*steady), time.Now()
	for time.Now().Before(end) {
		pub(storeID(rand.Intn(stores)), "steady")
		next = next.Add(interval)
		if d := time.Until(next); d > 0 {
			time.Sleep(d)
		}
	}
	nc.Flush()
	time.Sleep(3 * time.Second)
	steadyProcs := w()

	// 突发：所有门店同时各 1 条
	log.Printf("burst: %d x %d stores (=%d msgs per burst)", *bursts, stores, total)
	w = metrics.Watch(pids, 250*time.Millisecond)
	for b := 0; b < *bursts; b++ {
		for i := 0; i < stores; i++ {
			pub(storeID(i), "burst")
		}
		nc.Flush()
		time.Sleep(5 * time.Second)
	}
	burstProcs := w()

	// 重连风暴：杀掉一个网关进程后原地重启，统计其连接恢复时间
	restartInfo := map[string]any{}
	if *restart {
		g0 := gwChildren[0]
		var before map[string]int64
		statsURL := strings.Replace(strings.Replace(urls[0], "ws://", "http://", 1), "/ws", "/stats", 1)
		getJSON(statsURL, &before)
		addr := strings.TrimSuffix(strings.TrimPrefix(urls[0], "ws://"), "/ws")
		g0.cmd.Process.Kill()
		g0.cmd.Wait()
		killed := time.Now()
		ng := spawn(*out, "gateway0-restarted", "gateway", "-nats", natsURL, "-listen", addr)
		defer ng.stop(10 * time.Second)
		names[ng.pid()] = "gateway0-restarted"
		waitTCP(addr, 10*time.Second)
		up := time.Since(killed)
		var back time.Duration
		for time.Since(killed) < 3*time.Minute {
			var st map[string]int64
			if getJSON(statsURL, &st) == nil && st["conns"] >= before["conns"] {
				back = time.Since(killed)
				break
			}
			time.Sleep(200 * time.Millisecond)
		}
		// 恢复后再发一轮突发，确认重连后的连接仍能收到
		for i := 0; i < stores; i++ {
			pub(storeID(i), "after-restart")
		}
		nc.Flush()
		time.Sleep(5 * time.Second)
		var st map[string]int64
		getJSON(statsURL, &st)
		rp, _ := metrics.ReadProc(ng.pid())
		restartInfo = map[string]any{"conns_before": before["conns"], "listener_up_after": up.String(), "all_conns_back_after": back.String(),
			"conns_after": st["conns"], "accepted": st["accepted"], "snapshots": st["snapshots"], "resumes": st["resumes"], "rss_mb": rp.RSSKB / 1024}
		log.Printf("restart gateway0: %v", restartInfo)
	}

	// 收集
	for _, c := range clients {
		c.stop(60 * time.Second)
	}
	var hs, hb, hconn metrics.Hist
	type cres struct {
		Connected, Failed, Snapshots, Deltas, Gaps, Reconnects int64
	}
	var agg cres
	for i := range clients {
		p := filepath.Join(*out, fmt.Sprintf("clients%d", i))
		readSamples(p+".steady.lat", &hs)
		readSamples(p+".burst.lat", &hb)
		readSamples(p+".connect.lat", &hconn)
		var r cres
		if b, err := os.ReadFile(p + ".json"); err == nil {
			json.Unmarshal(b, &r)
		}
		agg.Connected += r.Connected
		agg.Failed += r.Failed
		agg.Snapshots += r.Snapshots
		agg.Deltas += r.Deltas
		agg.Gaps += r.Gaps
		agg.Reconnects += r.Reconnects
	}
	var gwStats []map[string]int64
	for _, u := range urls {
		var st map[string]int64
		getJSON(strings.Replace(strings.Replace(u, "ws://", "http://", 1), "/ws", "/stats", 1), &st)
		gwStats = append(gwStats, st)
	}
	res := map[string]any{
		"config": map[string]any{"conns": *conns, "gateways": *gws, "client_procs": *cprocs, "per_store": *perStore, "stores": stores,
			"steady_rate_notices": *rate, "steady_fanout_msgs_per_s": *rate * float64(*perStore), "steady": steady.String(), "bursts": *bursts},
		"connected": total, "connect_duration": connectDur.String(),
		"ws_handshake_plus_snapshot": row(hconn.Summary()),
		"gateway_rss_delta_mb":       int(gwRSS), "gateway_kb_per_conn": fmt.Sprintf("%.1f", gwRSS*1024/float64(total)),
		"steady_latency": row(hs.Summary()), "burst_latency": row(hb.Summary()),
		"stage_cmd_to_cloud_delta_steady": row(hCloudSteady.Summary()), "stage_cmd_to_cloud_delta_burst": row(hCloudBurst.Summary()),
		"clients": agg, "gateway_stats": gwStats, "gateway_restart": restartInfo,
		"procs_steady": procRows(steadyProcs, names), "procs_burst": procRows(burstProcs, names),
	}
	writeJSON(filepath.Join(*out, "result.json"), res)
	log.Printf("connect(handshake+snapshot) %v", hconn.Summary())
	log.Printf("steady  %v", hs.Summary())
	log.Printf("burst   %v", hb.Summary())
	log.Printf("stage cmd->cloud delta: steady %v", hCloudSteady.Summary())
	log.Printf("stage cmd->cloud delta: burst  %v", hCloudBurst.Summary())
	log.Printf("clients %+v", agg)
	log.Printf("procs steady:")
	printProcs(steadyProcs, names)
	log.Printf("procs burst:")
	printProcs(burstProcs, names)
	_ = connected
}

// ws-clients：子进程，建立 n 个连接，记录广播延迟，SIGTERM 时落盘。
func wsClients(args []string) {
	fs := flag.NewFlagSet("ws-clients", flag.ExitOnError)
	urlsF := fs.String("urls", "", "网关地址，逗号分隔")
	n := fs.Int("n", 1000, "连接数")
	offset := fs.Int("offset", 0, "全局编号偏移")
	perStore := fs.Int("per-store", 50, "每门店连接数")
	conc := fs.Int("dial-conc", 200, "并发建连数")
	out := fs.String("out", "clients", "输出前缀")
	fs.Parse(args)
	urls := strings.Split(*urlsF, ",")
	var hs, hb, hconn metrics.Hist
	ctx, cancel := context.WithCancel(context.Background())
	var cs []*wsclient.Client
	sem := make(chan struct{}, *conc)
	var wg sync.WaitGroup
	for i := 0; i < *n; i++ {
		g := *offset + i
		st := fmt.Sprintf("w%05d", g / *perStore)
		var tok string
		if g%*perStore < *perStore/10 {
			tok = auth.Issue(auth.RoleStaff, st, "", 24*time.Hour)
		} else {
			tok = auth.Issue(auth.RoleCustomer, st, fmt.Sprintf("r%02d", g%*perStore), 24*time.Hour)
		}
		c := &wsclient.Client{URL: urls[g%len(urls)], Token: tok, Store: st}
		c.OnDelta = func(d *proto.Delta, recv time.Time) {
			if d.TS == 0 {
				return
			}
			switch d.Text {
			case "steady":
				hs.Add(recv.Sub(time.Unix(0, d.TS)))
			case "burst":
				hb.Add(recv.Sub(time.Unix(0, d.TS)))
			}
		}
		cs = append(cs, c)
		sem <- struct{}{}
		wg.Add(1)
		start := time.Now()
		var once sync.Once
		snapCh := make(chan struct{})
		c.OnSnapshot = func(*proto.Snapshot) {
			once.Do(func() { hconn.Add(time.Since(start)); close(snapCh) })
		}
		go func() {
			select {
			case <-snapCh:
			case <-time.After(60 * time.Second): // 建连失败也释放并发槽
			}
			<-sem
			wg.Done()
		}()
		go c.Run(ctx)
	}
	// 超时兜底，不让失败的连接卡死
	doneCh := make(chan struct{})
	go func() { wg.Wait(); close(doneCh) }()
	select {
	case <-doneCh:
	case <-time.After(10 * time.Minute):
	}
	log.Printf("ws-clients: %d connected", hconn.Count())
	waitSignal()
	cancel()
	writeSamples(*out+".steady.lat", &hs)
	writeSamples(*out+".burst.lat", &hb)
	writeSamples(*out+".connect.lat", &hconn)
	var r struct{ Connected, Failed, Snapshots, Deltas, Gaps, Reconnects int64 }
	r.Connected = int64(hconn.Count())
	r.Failed = int64(*n) - r.Connected
	for _, c := range cs {
		r.Snapshots += c.Snapshots.Load()
		r.Deltas += c.Deltas.Load()
		r.Gaps += c.Gaps.Load()
		r.Reconnects += max(0, c.Connects.Load()-1)
	}
	writeJSON(*out+".json", r)
	log.Printf("ws-clients done %+v", r)
}
