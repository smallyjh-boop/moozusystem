// rtpoc：实时推送与设备通信原型 + 压测工具（单一二进制，多个子命令）。
package main

import (
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"realtime-poc/internal/broker"
	"realtime-poc/internal/cloud"
	"realtime-poc/internal/gateway"
)

const usage = `用法: rtpoc <子命令> [参数]

服务:
  broker       嵌入式 NATS Server（JetStream + MQTT）
  cloud        云端房态/设备影子服务
  gateway      WebSocket 网关
  allinone     broker + cloud + gateway 一个进程（演示用）

压测:
  bench-store  (a) 单店晚高峰：50 播放盒 + 20 员工 + 200 顾客，开台 + 点歌端到端延迟
  bench-ws     (b) WebSocket 网关大量连接：内存 + 广播延迟（自动拉起子进程）
  bench-mqtt   (c) NATS MQTT 大量设备连接 + 点歌/状态消息吞吐（自动拉起子进程）

内部（由 bench-* 拉起）: ws-clients, mqtt-devices
`

func main() {
	log.SetFlags(log.Ltime | log.Lmicroseconds)
	if len(os.Args) < 2 {
		fmt.Print(usage)
		os.Exit(2)
	}
	cmd, args := os.Args[1], os.Args[2:]
	switch cmd {
	case "broker":
		runBroker(args)
	case "cloud":
		runCloud(args)
	case "gateway":
		runGateway(args)
	case "allinone":
		runAllInOne(args)
	case "bench-store":
		benchStore(args)
	case "bench-ws":
		benchWS(args)
	case "ws-clients":
		wsClients(args)
	case "bench-mqtt":
		benchMQTT(args)
	case "mqtt-devices":
		mqttDevices(args)
	default:
		fmt.Print(usage)
		os.Exit(2)
	}
}

func waitSignal() {
	ch := make(chan os.Signal, 1)
	signal.Notify(ch, syscall.SIGINT, syscall.SIGTERM)
	<-ch
}

func brokerFlags(fs *flag.FlagSet) func() broker.Config {
	c := &broker.Config{}
	fs.StringVar(&c.Host, "host", "127.0.0.1", "监听地址")
	fs.IntVar(&c.NATSPort, "nats-port", 4222, "NATS 端口")
	fs.IntVar(&c.MQTTPort, "mqtt-port", 1883, "MQTT 端口")
	fs.IntVar(&c.HTTPPort, "http-port", 8222, "监控端口（/varz /jsz /connz）")
	fs.IntVar(&c.ProfPort, "prof-port", 0, "pprof 端口（0 关闭）")
	fs.IntVar(&c.Accounts, "accounts", 0, "创建 N 个账户（u<i>/p<i>），0 = 无认证单账户")
	fs.StringVar(&c.StoreDir, "store-dir", os.TempDir()+"/rtpoc-js", "JetStream 存储目录")
	fs.DurationVar(&c.AckWait, "ack-wait", 30*time.Second, "MQTT QoS1 未确认重投间隔")
	ap := fs.Uint("max-ack-pending", 1024, "每订阅最大未确认 QoS1 消息数")
	fs.BoolVar(&c.Debug, "debug", false, "调试日志")
	return func() broker.Config { c.MaxAckPending = uint16(*ap); return *c }
}

func runBroker(args []string) {
	fs := flag.NewFlagSet("broker", flag.ExitOnError)
	cf := brokerFlags(fs)
	fs.Parse(args)
	c := cf()
	s, err := broker.Start(c)
	if err != nil {
		log.Fatal(err)
	}
	log.Printf("[broker] nats=%s mqtt=%s:%d http=%d", s.ClientURL(), c.Host, c.MQTTPort, c.HTTPPort)
	waitSignal()
	s.Shutdown()
}

func cloudFlags(fs *flag.FlagSet) *cloud.Config {
	c := &cloud.Config{}
	fs.StringVar(&c.NATSURL, "nats", "nats://127.0.0.1:4222", "NATS 地址")
	fs.StringVar(&c.MQTTURL, "mqtt", "tcp://127.0.0.1:1883", "MQTT 地址")
	fs.IntVar(&c.PubConns, "pub-conns", 8, "下发用 MQTT 连接数")
	fs.DurationVar(&c.ResendAfter, "resend-after", 3*time.Second, "影子未收敛多久后重发")
	return c
}

func runCloud(args []string) {
	fs := flag.NewFlagSet("cloud", flag.ExitOnError)
	c := cloudFlags(fs)
	fs.Parse(args)
	svc, err := cloud.New(*c)
	if err != nil {
		log.Fatal(err)
	}
	go func() {
		for range time.Tick(10 * time.Second) {
			svc.LogStats()
		}
	}()
	log.Printf("[cloud] up")
	waitSignal()
	svc.LogStats()
	svc.Close()
}

func runGateway(args []string) {
	fs := flag.NewFlagSet("gateway", flag.ExitOnError)
	natsURL := fs.String("nats", "nats://127.0.0.1:4222", "NATS 地址")
	listen := fs.String("listen", "127.0.0.1:8080", "WS 监听地址")
	ring := fs.Int("ring", 1024, "每门店增量环形缓冲条数")
	fs.Parse(args)
	g, err := gateway.New(gateway.Config{NATSURL: *natsURL, RingSize: *ring, Name: *listen})
	if err != nil {
		log.Fatal(err)
	}
	srv := &http.Server{Addr: *listen, Handler: g.Handler()}
	go func() {
		if err := listenAndServe(srv); err != nil && err != http.ErrServerClosed {
			log.Fatal(err)
		}
	}()
	log.Printf("[gateway] ws://%s/ws", *listen)
	waitSignal()
	srv.Close()
	g.Close()
}

func runAllInOne(args []string) {
	fs := flag.NewFlagSet("allinone", flag.ExitOnError)
	bcf := brokerFlags(fs)
	listen := fs.String("listen", "127.0.0.1:8080", "WS 监听地址")
	fs.Parse(args)
	bc := bcf()
	s, err := broker.Start(bc)
	if err != nil {
		log.Fatal(err)
	}
	mq := fmt.Sprintf("tcp://%s:%d", bc.Host, bc.MQTTPort)
	svc, err := cloud.New(cloud.Config{NATSURL: s.ClientURL(), MQTTURL: mq})
	if err != nil {
		log.Fatal(err)
	}
	g, err := gateway.New(gateway.Config{NATSURL: s.ClientURL()})
	if err != nil {
		log.Fatal(err)
	}
	srv := &http.Server{Addr: *listen, Handler: g.Handler()}
	go listenAndServe(srv)
	log.Printf("[allinone] nats=%s mqtt=%s ws=ws://%s/ws", s.ClientURL(), mq, *listen)
	waitSignal()
	srv.Close()
	g.Close()
	svc.Close()
	s.Shutdown()
}
