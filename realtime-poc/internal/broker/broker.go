// Package broker 嵌入式启动 NATS Server（开启 JetStream + MQTT）。
package broker

import (
	"fmt"
	"time"

	"github.com/nats-io/nats-server/v2/server"
)

type Config struct {
	Host          string
	NATSPort      int
	MQTTPort      int
	HTTPPort      int // 监控端口，0 关闭
	ProfPort      int // pprof 端口，0 关闭
	StoreDir      string
	AckWait       time.Duration
	MaxAckPending uint16
	MaxConn       int
	// Accounts>0 时创建 A0..A{n-1} 个账户（用户 u<i>/密码 p<i>）。每个账户有独立的 $MQTT_msgs 流和消费者集合，
	// 用于验证"按账户分片"能否缓解 QoS1 确认时 O(消费者数) 的开销。
	Accounts int
	Debug    bool
}

func Start(c Config) (*server.Server, error) {
	opts := &server.Options{
		ServerName: "rtpoc-nats",
		Host:       c.Host,
		Port:       c.NATSPort,
		HTTPPort:   c.HTTPPort,
		ProfPort:   c.ProfPort,
		JetStream:  true,
		StoreDir:   c.StoreDir,
		MaxConn:    c.MaxConn,
		MaxPayload: 1 << 20,
		// MQTT 需要 JetStream 存会话、QoS1 消息与保留消息
		MQTT: server.MQTTOpts{
			Host:          c.Host,
			Port:          c.MQTTPort,
			AckWait:       c.AckWait,
			MaxAckPending: c.MaxAckPending,
		},
		NoSigs: true,
	}
	if c.MaxConn == 0 {
		opts.MaxConn = 1 << 20
	}
	if c.Debug {
		opts.Debug, opts.Trace = true, false
	}
	for i := 0; i < c.Accounts; i++ {
		a := server.NewAccount(fmt.Sprintf("A%d", i))
		opts.Accounts = append(opts.Accounts, a)
		opts.Users = append(opts.Users, &server.User{Username: fmt.Sprintf("u%d", i), Password: fmt.Sprintf("p%d", i), Account: a})
	}
	s, err := server.NewServer(opts)
	if err != nil {
		return nil, err
	}
	if c.Debug {
		s.ConfigureLogger()
	}
	go s.Start()
	if !s.ReadyForConnections(15 * time.Second) {
		return nil, fmt.Errorf("nats server not ready")
	}
	// 代码方式创建的账户默认没开 JetStream，MQTT 需要它（否则连接报 "JetStream not enabled for account"）
	for i := 0; i < c.Accounts; i++ {
		a, err := s.LookupAccount(fmt.Sprintf("A%d", i))
		if err != nil {
			return nil, err
		}
		lim := server.JetStreamAccountLimits{MaxMemory: -1, MaxStore: -1, MaxStreams: -1, MaxConsumers: -1, MaxAckPending: -1, MemoryMaxStreamBytes: -1, StoreMaxStreamBytes: -1}
		if err := a.EnableJetStream(map[string]server.JetStreamAccountLimits{"": lim}, nil); err != nil {
			return nil, err
		}
	}
	return s, nil
}
