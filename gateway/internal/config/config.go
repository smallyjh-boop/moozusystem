// Package config 网关配置（JSON 文件，见 deploy/gateway.example.json）。
package config

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
)

// ID 云端雪花编号：JSON 里可以是数字或字符串（云端把超过 JS 安全整数的 Long 序列化为字符串）
type ID int64

func (f *ID) UnmarshalJSON(b []byte) error {
	s := strings.Trim(string(b), `"`)
	if s == "null" || s == "" {
		*f = 0
		return nil
	}
	v, err := strconv.ParseInt(s, 10, 64)
	*f = ID(v)
	return err
}

func (f ID) MarshalJSON() ([]byte, error) {
	return []byte(`"` + strconv.FormatInt(int64(f), 10) + `"`), nil
}

type Config struct {
	Cloud    Cloud     `json:"cloud"`
	Lease    Lease     `json:"lease"`
	Channel  Channel   `json:"channel"`
	Relays   []Relay   `json:"relays"`
	Printers []Printer `json:"printers"`
	Rooms    []Room    `json:"rooms"`
	Pricing  Pricing   `json:"pricing"`
	// Ops 钟房 / 包房服务离线营业
	Ops Ops `json:"ops"`
	// DataDir 本地 SQLite 与模拟设备输出目录
	DataDir string `json:"dataDir"`
	// Listen 收银台 / 运维本地接口监听地址（只监听店内网段）
	Listen string `json:"listen"`
	// LocalAPIToken 本地接口口令（请求头 Authorization: Bearer <口令>）。监听非本机地址时必填：
	// 本地接口能开台、加单、现金结清，店内 Wi-Fi 上的任何人都不能免口令调用
	LocalAPIToken string `json:"localApiToken"`
	// DebugAPI 是否开放演练接口（/debug/network 模拟断网）；监听本机地址时默认开放，其它地址必须显式打开
	DebugAPI bool `json:"debugApi"`
	// FirmwareVersion 网关自身固件版本（上报云端，升级完成判断）
	FirmwareVersion string `json:"firmwareVersion"`
}

type Cloud struct {
	BaseURL  string `json:"baseUrl"`
	TenantID string `json:"tenantId"`
	StoreID  string `json:"storeId"`
	// Token 员工登录令牌：收银转发交易接口用（正式方案：网关设备凭证换取短期令牌，不再下发店长令牌）
	Token string `json:"token"`
	// DeviceCode / DeviceSecret 网关的一机一密钥（云端注册设备时返回）
	DeviceCode   string `json:"deviceCode"`
	DeviceSecret string `json:"deviceSecret"`
	// EdgeSharedSecret 租约接口的网关签名密钥（edge 模块 POC 共享密钥，正式方案改为设备证书）
	EdgeSharedSecret string `json:"edgeSharedSecret"`
	TimeoutMs        int    `json:"timeoutMs"`
}

type Lease struct {
	// Enabled 是否持有门店租约（持有期间云端拒绝非网关的交易写入，断网可离线营业）
	Enabled          bool `json:"enabled"`
	HeartbeatMs      int  `json:"heartbeatMs"`
	ReacquireDelayMs int  `json:"reacquireDelayMs"`
}

type Channel struct {
	// PollWaitMs 长轮询等待（要小于云端离线阈值）
	PollWaitMs  int `json:"pollWaitMs"`
	HeartbeatMs int `json:"heartbeatMs"`
}

type Relay struct {
	DeviceCode string `json:"deviceCode"`
	RoomID     ID     `json:"roomId"`
	// Driver sim（模拟）/ modbus-tcp（网口继电器模块或 RS485 转以太网网关，写单个线圈）
	Driver string `json:"driver"`
	// FailFirst 模拟：前 N 次执行失败（演练对账重发）
	FailFirst int `json:"failFirst"`
	// Addr modbus-tcp：模块地址 host[:502]
	Addr string `json:"addr"`
	// UnitID modbus-tcp：从站地址（默认 1）
	UnitID *int `json:"unitId"`
	// Coil modbus-tcp：线圈地址（从 0 开始）
	Coil int `json:"coil"`
	// TimeoutMs modbus-tcp：连接与单次请求超时（默认 2000）
	TimeoutMs int `json:"timeoutMs"`
	// Retries modbus-tcp：失败重试次数（默认 2；填 -1 表示不重试）
	Retries int `json:"retries"`
	// Verify modbus-tcp：写后读回确认
	Verify bool `json:"verify"`
}

type Printer struct {
	DeviceCode string `json:"deviceCode"`
	// Driver sim-file（ESC/POS 字节追加写入文件）/ tcp9100（网络打印机 RAW 9100 端口）
	Driver string `json:"driver"`
	Path   string `json:"path"`
	// Addr tcp9100：打印机地址 host[:9100]
	Addr string `json:"addr"`
	// TimeoutMs tcp9100：连接与写入超时（默认 5000）
	TimeoutMs int `json:"timeoutMs"`
	// Retries tcp9100：失败重试次数（默认 1；填 -1 表示不重试）
	Retries int `json:"retries"`
	// StatusQuery tcp9100：健康检查时发 DLE EOT 1 查询脱机状态
	StatusQuery bool `json:"statusQuery"`
}

type Room struct {
	ID       ID     `json:"id"`
	RoomType string `json:"roomType"`
}

type Ops struct {
	// ExtensionConfirmTTLMinutes 离线加钟确认码有效期（与云端 clock.extension.confirmTtlMinutes 一致）
	ExtensionConfirmTTLMinutes int `json:"extensionConfirmTtlMinutes"`
	// RequireCustomerConfirm 加钟须顾客确认（与云端 clock.extension.requireCustomerConfirm 一致；默认 true）
	RequireCustomerConfirm *bool `json:"requireCustomerConfirm"`
	// TicketPrinter 出品单默认打印机设备编号；StationPrinters 按档口指定
	TicketPrinter   string            `json:"ticketPrinter"`
	StationPrinters map[string]string `json:"stationPrinters"`
	// ClockPrinter 到点提醒打印机（空 = 只记事件）
	ClockPrinter string `json:"clockPrinter"`
	// ConfirmURL 离线加钟确认页前缀（店内网段），默认 http://<listen>/local/clock/confirm?token=
	ConfirmURL string `json:"confirmUrl"`
	// CatalogRefreshMs 在线时拉取目录 / 镜像云端未结会话明细的间隔
	CatalogRefreshMs int `json:"catalogRefreshMs"`
	// MaxQuantity 点单每行最大数量
	MaxQuantity int `json:"maxQuantity"`
	// GuestBaseURL 顾客手机在店内 Wi-Fi 下访问网关的地址（如 http://192.168.1.2:8090），随设备通道轮询上报云端，
	// 顾客扫包房码时下发（断网自动切换到网关点单，G2）。不填则自动取监听网卡的私网 IPv4 + 监听端口；云端只下发私网地址
	GuestBaseURL string `json:"guestBaseUrl"`
	// GuestCallMergeSeconds 顾客断网呼叫（G3）：同一包房同一类型在该秒数内重复呼叫合并为一条（默认 60）
	GuestCallMergeSeconds int `json:"guestCallMergeSeconds"`
	// CallPrinter 顾客断网呼叫打印呼叫单提醒员工的打印机（空 = 用 ticketPrinter；"none" = 不打印，只在呼叫列表里）
	CallPrinter string `json:"callPrinter"`
}

// Pricing 房费正式按云端同步的已发布规则计算（internal/pos/pricing.go）；下面的单价只在 allowPlaceholder 时用
type Pricing struct {
	// AllowPlaceholder 没有同步到规则时允许用本地单价估算收款（演练 / 旧配置）。默认 false：断网结账报错并说明原因
	AllowPlaceholder bool             `json:"allowPlaceholder"`
	DefaultPerHour   int64            `json:"defaultPerHour"`
	PerHour          map[string]int64 `json:"perHour"`
}

// Load 读取并补默认值、校验
func Load(path string) (*Config, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	c := &Config{}
	if err := json.Unmarshal(b, c); err != nil {
		return nil, fmt.Errorf("解析配置 %s：%w", path, err)
	}
	c.applyDefaults()
	return c, c.Validate()
}

func (c *Config) applyDefaults() {
	if c.Cloud.TimeoutMs <= 0 {
		c.Cloud.TimeoutMs = 10_000
	}
	if c.Lease.HeartbeatMs <= 0 {
		c.Lease.HeartbeatMs = 10_000
	}
	if c.Lease.ReacquireDelayMs <= 0 {
		c.Lease.ReacquireDelayMs = 10_000
	}
	if c.Channel.PollWaitMs <= 0 {
		c.Channel.PollWaitMs = 20_000
	}
	if c.Channel.HeartbeatMs <= 0 {
		c.Channel.HeartbeatMs = 10_000
	}
	if c.DataDir == "" {
		c.DataDir = "/var/lib/moozu-gateway"
	}
	if c.Listen == "" {
		c.Listen = "127.0.0.1:8090"
	}
	if c.FirmwareVersion == "" {
		c.FirmwareVersion = "1.0.0"
	}
	if c.Ops.ExtensionConfirmTTLMinutes <= 0 {
		c.Ops.ExtensionConfirmTTLMinutes = 10
	}
	if c.Ops.RequireCustomerConfirm == nil {
		t := true
		c.Ops.RequireCustomerConfirm = &t
	}
	if c.Ops.CatalogRefreshMs <= 0 {
		c.Ops.CatalogRefreshMs = 30_000
	}
	if c.Ops.GuestCallMergeSeconds <= 0 {
		c.Ops.GuestCallMergeSeconds = 60
	}
	if c.Ops.MaxQuantity <= 0 {
		c.Ops.MaxQuantity = 99
	}
	if c.Ops.ConfirmURL == "" {
		c.Ops.ConfirmURL = "http://" + c.Listen + "/local/clock/confirm?token="
	}
	if c.Pricing.DefaultPerHour <= 0 {
		c.Pricing.DefaultPerHour = 6000
	}
}

func (c *Config) Validate() error {
	var errs []error
	if c.Cloud.BaseURL == "" || c.Cloud.TenantID == "" || c.Cloud.StoreID == "" {
		errs = append(errs, errors.New("cloud.baseUrl / tenantId / storeId 必填"))
	}
	if c.Cloud.DeviceCode == "" || c.Cloud.DeviceSecret == "" {
		errs = append(errs, errors.New("cloud.deviceCode / deviceSecret 必填（云端注册网关设备时返回）"))
	}
	if c.Lease.Enabled && (c.Cloud.EdgeSharedSecret == "" || c.Cloud.Token == "") {
		errs = append(errs, errors.New("启用租约时 cloud.edgeSharedSecret 与 cloud.token 必填"))
	}
	if !ListenIsLoopback(c.Listen) && len(strings.TrimSpace(c.LocalAPIToken)) < 16 {
		errs = append(errs, fmt.Errorf("listen=%s 不是本机地址：必须配置 localApiToken（至少 16 位随机串）", c.Listen))
	}
	seen := map[string]bool{}
	for _, r := range c.Relays {
		if r.DeviceCode == "" || seen[r.DeviceCode] {
			errs = append(errs, fmt.Errorf("继电器设备编号为空或重复：%q", r.DeviceCode))
		}
		seen[r.DeviceCode] = true
		switch r.Driver {
		case "", "sim":
		case "modbus-tcp":
			if r.Addr == "" {
				errs = append(errs, fmt.Errorf("继电器 %s：modbus-tcp 需要 addr", r.DeviceCode))
			}
			if r.Coil < 0 || r.Coil > 0xFFFF || (r.UnitID != nil && (*r.UnitID < 0 || *r.UnitID > 255)) {
				errs = append(errs, fmt.Errorf("继电器 %s：coil 0–65535、unitId 0–255", r.DeviceCode))
			}
		default:
			errs = append(errs, fmt.Errorf("继电器 %s：未知驱动 %q（sim / modbus-tcp）", r.DeviceCode, r.Driver))
		}
	}
	for _, p := range c.Printers {
		if p.DeviceCode == "" || seen[p.DeviceCode] {
			errs = append(errs, fmt.Errorf("打印机设备编号为空或重复：%q", p.DeviceCode))
		}
		seen[p.DeviceCode] = true
		switch p.Driver {
		case "", "sim-file":
		case "tcp9100":
			if p.Addr == "" {
				errs = append(errs, fmt.Errorf("打印机 %s：tcp9100 需要 addr", p.DeviceCode))
			}
		default:
			errs = append(errs, fmt.Errorf("打印机 %s：未知驱动 %q（sim-file / tcp9100）", p.DeviceCode, p.Driver))
		}
	}
	return errors.Join(errs...)
}

// ListenIsLoopback 监听地址是否只在本机（127.x / localhost / ::1）；":8090"、"0.0.0.0:8090" 都不是
func ListenIsLoopback(listen string) bool {
	host := listen
	if i := strings.LastIndex(listen, ":"); i >= 0 {
		host = listen[:i]
	}
	host = strings.Trim(host, "[]")
	return host == "localhost" || host == "::1" || strings.HasPrefix(host, "127.")
}

// ApplyDefaults 补默认值（测试 / 程序内构造配置时用；Load 已调用）
func (c *Config) ApplyDefaults() { c.applyDefaults() }
