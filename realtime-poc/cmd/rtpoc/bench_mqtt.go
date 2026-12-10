package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"math/rand"
	"os"
	"os/signal"
	"path/filepath"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	mqtt "github.com/eclipse/paho.mqtt.golang"
	"github.com/nats-io/nats.go"

	"realtime-poc/internal/device"
	"realtime-poc/internal/metrics"
	"realtime-poc/internal/proto"
)

// bench-mqtt：单个 NATS 进程承载尽量多的 MQTT 设备（持久会话 + 2 个 QoS1 订阅），
// "云端"用 MQTT QoS1 下发点歌，设备收到后用 QoS1 上报队列镜像（= 状态消息），云端用 NATS 订阅接收。
// 进入 Broker 的消息速率 = 点歌速率 × 2。
func benchMQTT(args []string) {
	fs := flag.NewFlagSet("bench-mqtt", flag.ExitOnError)
	devicesN := fs.Int("devices", 18000, "设备总数（单个 NATS 进程受 ulimit -n=20000 限制）")
	procs := fs.Int("procs", 3, "设备模拟进程数")
	songRate := fs.Float64("song-rate", 2500, "点歌下发速率（条/秒）；每条触发 1 条设备上报，Broker 入站 = 2 倍")
	dur := fs.Duration("dur", 60*time.Second, "消息阶段时长")
	pubConns := fs.Int("pub-conns", 8, "云端下发 MQTT 连接数")
	conc := fs.Int("conc", 50, "每个设备进程的并发建连数")
	accounts := fs.Int("accounts", 0, "NATS 账户数（0=单一默认账户）；设备按门店哈希分到账户")
	songQoS := fs.Int("song-qos", 1, "点歌下发/订阅 QoS")
	reportQoS := fs.Int("report-qos", 1, "设备上报 QoS")
	desiredQoS := fs.Int("desired-qos", 1, "期望状态订阅 QoS")
	clean := fs.Bool("clean", false, "设备用 clean_session=true（无持久会话）")
	storm := fs.Bool("storm", true, "消息阶段中让一个设备进程整体掉线 10 秒再重连（模拟门店断网/重连风暴）")
	out := fs.String("out", "results/mqtt", "结果目录")
	base := fs.Int("port-base", 20000, "端口基数")
	fs.Parse(args)
	os.MkdirAll(*out, 0o755)
	os.RemoveAll(filepath.Join(*out, "js"))
	natsPort, mqttPort, httpPort := *base+222, *base+883, *base+822
	natsURL := fmt.Sprintf("nats://127.0.0.1:%d", natsPort)
	mqttURL := fmt.Sprintf("tcp://127.0.0.1:%d", mqttPort)
	mon := fmt.Sprintf("http://127.0.0.1:%d", httpPort)
	br := spawn(*out, "broker", "broker", "-nats-port", fmt.Sprint(natsPort), "-mqtt-port", fmt.Sprint(mqttPort),
		"-http-port", fmt.Sprint(httpPort), "-prof-port", fmt.Sprint(*base+900), "-store-dir", filepath.Join(*out, "js"), "-accounts", fmt.Sprint(*accounts))
	defer br.stop(30 * time.Second)
	waitTCP(fmt.Sprintf("127.0.0.1:%d", mqttPort), 20*time.Second)
	time.Sleep(500 * time.Millisecond)
	idle, _ := metrics.ReadProc(br.pid())
	names := map[int]string{br.pid(): "nats-broker"}

	// 设备进程
	per := (*devicesN + *procs - 1) / *procs
	var devs []*child
	t0 := time.Now()
	for i := 0; i < *procs; i++ {
		n := min(per, *devicesN-i*per)
		c := spawn(*out, fmt.Sprintf("devices%d", i), "mqtt-devices", "-mqtt", mqttURL, "-n", fmt.Sprint(n), "-offset", fmt.Sprint(i*per),
			"-conc", fmt.Sprint(*conc), "-accounts", fmt.Sprint(*accounts), "-song-qos", fmt.Sprint(*songQoS), "-report-qos", fmt.Sprint(*reportQoS), "-desired-qos", fmt.Sprint(*desiredQoS), fmt.Sprintf("-clean=%v", *clean), "-out", filepath.Join(*out, fmt.Sprintf("devices%d", i)))
		devs = append(devs, c)
		names[c.pid()] = fmt.Sprintf("devices%d", i)
	}
	pids := []int{br.pid()}
	for _, c := range devs {
		pids = append(pids, c.pid())
	}
	wConn := metrics.Watch(pids, time.Second)
	// 等待全部连上（读 broker /varz 的连接数）
	var conns int64
	last, lastChange := int64(-1), time.Now()
	for {
		var vz map[string]any
		if getJSON(mon+"/varz", &vz) == nil {
			conns = int64(vz["connections"].(float64))
		}
		if conns != last {
			last, lastChange = conns, time.Now()
		}
		if conns >= int64(*devicesN) || time.Since(lastChange) > 30*time.Second {
			break
		}
		time.Sleep(time.Second)
	}
	// 等设备进程报告"全部 onConnect 完成"（订阅已建立）
	for i := range devs {
		p := filepath.Join(*out, fmt.Sprintf("devices%d", i)) + ".ready"
		dl := time.Now().Add(5 * time.Minute)
		for time.Now().Before(dl) {
			if _, err := os.Stat(p); err == nil {
				break
			}
			time.Sleep(500 * time.Millisecond)
		}
	}
	connDur := time.Since(t0)
	connProcs := wConn()
	time.Sleep(3 * time.Second)
	conn, _ := metrics.ReadProc(br.pid())
	brokerMB := float64(conn.RSSKB-idle.RSSKB) / 1024
	var jsz map[string]any
	getJSON(mon+"/jsz", &jsz)
	log.Printf("devices connected=%d in %v; broker RSS +%.0fMB (%.1f KB/device); jsz consumers=%v streams=%v",
		conns, connDur, brokerMB, brokerMB*1024/float64(max(conns, 1)), jsz["consumers"], jsz["streams"])

	// 云端：MQTT 下发 + NATS 订阅上报
	var hRT metrics.Hist
	var mirrors atomic.Int64
	nAcc := max(*accounts, 1)
	acctOpt := func(i int) (string, string) {
		if *accounts == 0 {
			return "", ""
		}
		return fmt.Sprintf("u%d", i), fmt.Sprintf("p%d", i)
	}
	pubs := make([][]mqtt.Client, nAcc)
	perAcc := max(1, *pubConns/nAcc)
	for a := 0; a < nAcc; a++ {
		u, pw := acctOpt(a)
		nc, err := nats.Connect(natsURL, nats.UserInfo(u, pw))
		if err != nil {
			log.Fatal(err)
		}
		defer nc.Close()
		sub, _ := nc.Subscribe(proto.SubjQueueAll, func(m *nats.Msg) {
			var q proto.QueueMirror
			if json.Unmarshal(m.Data, &q) == nil {
				hRT.AddSinceNS(q.TS)
				mirrors.Add(1)
			}
		})
		sub.SetPendingLimits(-1, -1)
		for i := 0; i < perAcc; i++ {
			o := mqtt.NewClientOptions().AddBroker(mqttURL).SetClientID(fmt.Sprintf("cloud-pub-%d-%d", a, i)).SetCleanSession(true).
				SetOrderMatters(false).SetKeepAlive(30 * time.Second)
			if u != "" {
				o.SetUsername(u).SetPassword(pw)
			}
			c := mqtt.NewClient(o)
			if t := c.Connect(); t.Wait() && t.Error() != nil {
				log.Fatal(t.Error())
			}
			pubs[a] = append(pubs[a], c)
		}
	}
	var sent, pubErr, pubTimeout atomic.Int64
	var hPubAck metrics.Hist
	log.Printf("messages: %.0f songs/s (+%.0f device reports/s) for %v", *songRate, *songRate, *dur)
	wMsg := metrics.Watch(pids, time.Second)
	stormAt := time.Now().Add(*dur / 3)
	stormDone := !*storm
	interval := time.Duration(float64(time.Second) / *songRate)
	end, next := time.Now().Add(*dur), time.Now()
	var stormChild *child
	for time.Now().Before(end) {
		if !stormDone && time.Now().After(stormAt) {
			stormChild = devs[len(devs)-1]
			log.Printf("storm: SIGUSR1 -> %s", stormChild.name)
			stormChild.cmd.Process.Signal(syscall.SIGUSR1)
			stormDone = true
		}
		g := rand.Intn(*devicesN)
		st, rm := fmt.Sprintf("m%05d", g/50), fmt.Sprintf("r%02d", g%50)
		n := sent.Add(1)
		now := time.Now()
		b, _ := json.Marshal(proto.SongReq{ID: fmt.Sprintf("x%d", n), Song: proto.Song{ID: fmt.Sprint(n), Title: "歌曲"}, TS: now.UnixNano()})
		ap := pubs[(g/50)%nAcc]
		t := ap[int(n)%len(ap)].Publish(proto.TopicSong(st, rm), byte(*songQoS), false, b)
		go func() {
			if !t.WaitTimeout(30 * time.Second) {
				pubTimeout.Add(1)
				return
			}
			if t.Error() != nil {
				pubErr.Add(1)
				return
			}
			hPubAck.Add(time.Since(now))
		}()
		next = next.Add(interval)
		if d := time.Until(next); d > 0 {
			time.Sleep(d)
		}
	}
	actualDur := *dur
	log.Printf("drain 15s ...")
	time.Sleep(15 * time.Second)
	msgProcs := wMsg()
	var vz map[string]any
	getJSON(mon+"/varz", &vz)
	getJSON(mon+"/jsz", &jsz)

	for _, c := range devs {
		c.stop(60 * time.Second)
	}
	var hSong, hCatch, hConn metrics.Hist
	type dres struct {
		N, Connected, SongsRecv, Dups, Connects int64
		StormReconnect                          string
		StormDevices                            int64
	}
	var agg dres
	var stormInfo []string
	for i := range devs {
		p := filepath.Join(*out, fmt.Sprintf("devices%d", i))
		readSamples(p+".song.lat", &hSong)
		readSamples(p+".catchup.lat", &hCatch)
		readSamples(p+".connect.lat", &hConn)
		var r dres
		if b, err := os.ReadFile(p + ".json"); err == nil {
			json.Unmarshal(b, &r)
		}
		agg.N += r.N
		agg.Connected += r.Connected
		agg.SongsRecv += r.SongsRecv
		agg.Dups += r.Dups
		agg.Connects += r.Connects
		if r.StormReconnect != "" {
			stormInfo = append(stormInfo, fmt.Sprintf("%s: %d devices reconnected in %s", devs[i].name, r.StormDevices, r.StormReconnect))
		}
	}
	res := map[string]any{
		"config": map[string]any{"devices": *devicesN, "procs": *procs, "song_rate": *songRate, "broker_inbound_msgs_per_s": *songRate * 2,
			"dur": actualDur.String(), "pub_conns": *pubConns, "storm": *storm, "accounts": *accounts, "song_qos": *songQoS, "report_qos": *reportQoS, "desired_qos": *desiredQoS, "clean_session": *clean},
		"broker_connections": conns, "connect_all_duration": connDur.String(),
		"connect_rate_per_s":     fmt.Sprintf("%.0f", float64(conns)/connDur.Seconds()),
		"device_connect_latency": row(hConn.Summary()),
		"broker_rss_delta_mb":    int(brokerMB), "broker_kb_per_device": fmt.Sprintf("%.1f", brokerMB*1024/float64(max(conns, 1))),
		"songs_sent": sent.Load(), "pub_err": pubErr.Load(), "pub_timeout": pubTimeout.Load(),
		"songs_recv_by_devices": agg.SongsRecv, "dups": agg.Dups, "mirrors_recv_by_cloud": mirrors.Load(),
		"cloud_publish_puback":          row(hPubAck.Summary()),
		"song_cloud_to_device":          row(hSong.Summary()),
		"song_catchup_after_storm":      row(hCatch.Summary()),
		"round_trip_cloud_device_cloud": row(hRT.Summary()),
		"storm":                         stormInfo,
		"jsz":                           map[string]any{"streams": jsz["streams"], "consumers": jsz["consumers"], "messages": jsz["messages"], "bytes": jsz["bytes"], "memory": jsz["memory"], "storage": jsz["storage"]},
		"varz":                          map[string]any{"mem": vz["mem"], "cpu": vz["cpu"], "connections": vz["connections"], "in_msgs": vz["in_msgs"], "out_msgs": vz["out_msgs"], "slow_consumers": vz["slow_consumers"]},
		"procs_connect":                 procRows(connProcs, names), "procs_msgs": procRows(msgProcs, names),
	}
	writeJSON(filepath.Join(*out, "result.json"), res)
	log.Printf("connect: %v", hConn.Summary())
	log.Printf("sent=%d recv=%d dups=%d mirrors=%d pubErr=%d pubTimeout=%d", sent.Load(), agg.SongsRecv, agg.Dups, mirrors.Load(), pubErr.Load(), pubTimeout.Load())
	log.Printf("puback       %v", hPubAck.Summary())
	log.Printf("cloud->device %v", hSong.Summary())
	log.Printf("catchup      %v", hCatch.Summary())
	log.Printf("round-trip   %v", hRT.Summary())
	log.Printf("storm        %v", stormInfo)
	log.Printf("procs connect phase:")
	printProcs(connProcs, names)
	log.Printf("procs message phase:")
	printProcs(msgProcs, names)
	for _, ap := range pubs {
		for _, c := range ap {
			c.Disconnect(100)
		}
	}
}

// mqtt-devices：子进程，n 台设备（持久会话），记录点歌延迟；SIGUSR1 = 全部掉线 10 秒后重连。
func mqttDevices(args []string) {
	fs := flag.NewFlagSet("mqtt-devices", flag.ExitOnError)
	url := fs.String("mqtt", "tcp://127.0.0.1:1883", "MQTT 地址")
	n := fs.Int("n", 1000, "设备数")
	offset := fs.Int("offset", 0, "全局编号偏移")
	conc := fs.Int("conc", 50, "并发建连数")
	keep := fs.Duration("keepalive", 60*time.Second, "MQTT keepalive")
	offline := fs.Duration("offline", 10*time.Second, "SIGUSR1 掉线时长")
	out := fs.String("out", "devices", "输出前缀")
	accounts := fs.Int("accounts", 0, "NATS 账户数")
	songQoS := fs.Int("song-qos", 1, "点歌订阅 QoS")
	reportQoS := fs.Int("report-qos", 1, "上报 QoS")
	desiredQoS := fs.Int("desired-qos", 1, "期望状态订阅 QoS")
	clean := fs.Bool("clean", false, "clean_session=true")
	fs.Parse(args)
	var hSong, hCatch, hConn metrics.Hist
	var revivedAt atomic.Int64
	ds := make([]*device.Device, *n)
	sem := make(chan struct{}, *conc)
	var wg sync.WaitGroup
	var connected atomic.Int64
	t0 := time.Now()
	for i := 0; i < *n; i++ {
		g := *offset + i
		d := device.New(device.Config{MQTTURL: *url, Store: fmt.Sprintf("m%05d", g/50), Room: fmt.Sprintf("r%02d", g%50), KeepAlive: *keep,
			NoReportOnConnect: true, SongQoS: byte(*songQoS), ReportQoS: byte(*reportQoS), SongQoSSet: true,
			DesiredQoS: byte(*desiredQoS), CleanSession: *clean,
			Username: userOf(g, *accounts), Password: passOf(g, *accounts),
			OnSong: func(req proto.SongReq, recv time.Time) {
				lat := recv.Sub(time.Unix(0, req.TS))
				if ra := revivedAt.Load(); ra > 0 && req.TS < ra && recv.UnixNano() >= ra {
					hCatch.Add(lat) // 离线期间下发、重连后补投
				} else {
					hSong.Add(lat)
				}
			}})
		ds[i] = d
		sem <- struct{}{}
		wg.Add(1)
		go func() {
			defer wg.Done()
			s := time.Now()
			select {
			case <-d.Connected: // onConnect 完成（含订阅发出）
				hConn.Add(time.Since(s))
				connected.Add(1)
			case <-time.After(120 * time.Second):
			}
			<-sem
		}()
		d.Start()
	}
	wg.Wait()
	log.Printf("mqtt-devices: %d/%d connected in %v", connected.Load(), *n, time.Since(t0))
	os.WriteFile(*out+".ready", []byte("ok"), 0o644)

	var stormDur time.Duration
	var stormN int64
	sig := make(chan os.Signal, 4)
	signal.Notify(sig, syscall.SIGUSR1, syscall.SIGTERM, syscall.SIGINT)
	for s := range sig {
		if s != syscall.SIGUSR1 {
			break
		}
		log.Printf("storm: killing %d devices for %v", len(ds), *offline)
		for _, d := range ds {
			for len(d.Connected) > 0 {
				<-d.Connected
			}
			d.Kill()
		}
		time.Sleep(*offline)
		rs := time.Now()
		revivedAt.Store(rs.UnixNano())
		for _, d := range ds {
			d.Revive()
		}
		var rw sync.WaitGroup
		for _, d := range ds {
			rw.Add(1)
			go func(d *device.Device) {
				defer rw.Done()
				select {
				case <-d.Connected:
					atomic.AddInt64(&stormN, 1)
				case <-time.After(3 * time.Minute):
				}
			}(d)
		}
		rw.Wait()
		stormDur = time.Since(rs)
		log.Printf("storm: %d reconnected in %v", stormN, stormDur)
	}
	writeSamples(*out+".song.lat", &hSong)
	writeSamples(*out+".catchup.lat", &hCatch)
	writeSamples(*out+".connect.lat", &hConn)
	r := map[string]any{"N": *n, "Connected": connected.Load()}
	var songs, dups, connects int64
	for _, d := range ds {
		songs += d.SongsRecv.Load()
		dups += d.Dups.Load()
		connects += d.Connects.Load()
	}
	r["SongsRecv"], r["Dups"], r["Connects"] = songs, dups, connects
	if stormDur > 0 {
		r["StormReconnect"], r["StormDevices"] = stormDur.String(), stormN
	}
	writeJSON(*out+".json", r)
	log.Printf("mqtt-devices done %v", r)
	// 直接退出：TCP 断开后 Broker 保留持久会话（clean_session=false）
}

func userOf(g, accounts int) string {
	if accounts == 0 {
		return ""
	}
	return fmt.Sprintf("u%d", (g/50)%accounts)
}

func passOf(g, accounts int) string {
	if accounts == 0 {
		return ""
	}
	return fmt.Sprintf("p%d", (g/50)%accounts)
}
