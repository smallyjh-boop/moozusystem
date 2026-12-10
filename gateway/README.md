# moozu 门店网关（正式版）

由 `gateway-poc/`（T6 离线演练原型，保留不动）演进而来。架构方案第 7、8 节；设备协议见 `docs/device-protocol.md`。

```
 收银台 / 平板 ──局域网──▶ 门店网关（本目录）──公网 / 4G──▶ 云端
                          │ pos       在线转发交易接口（员工令牌 + 网关签名 + fencing token）/ 断网本地记账
                          │ lease     门店租约：一直持有、心跳续约、本地判断过期、恢复后重新获取 → 重放 → 交还
                          │ cmdlog    命令日志：单调序号 + 哈希链（防篡改、防删单）
                          │ devicechan 设备通道客户端：长轮询取期望 / 事件，代管下级上报，断网缓冲补报
                          │ relay     继电器驱动接口 + 模拟继电器 + Modbus TCP 驱动（按包房通电 / 断电，状态持久化）
                          │ printer   打印驱动接口 + ESC/POS 编码 + 模拟打印机（字节写文件）+ 网络打印机 9100 驱动
                          │ store     本地 SQLite（纯 Go，WAL + synchronous=FULL）
 继电器 / 打印机 ──RS485 / USB / 网口──┘
```

## 目录

| 路径 | 内容 |
|---|---|
| `cmd/moozu-gateway` | 入口（`-config`、`-version`） |
| `internal/config` | JSON 配置、默认值、校验（雪花编号可写字符串） |
| `internal/clock` | 网关时间（云端锚点 + 单调时钟，不信系统时间）、UUIDv7、占位房费 |
| `internal/cloud` | 云端客户端：交易 / 租约（员工令牌 + `X-Gateway-*` 签名）、设备通道（一机一密钥 `X-Device-*` 签名）、断网开关 |
| `internal/store` | SQLite 建表（收银、命令日志、继电器状态、上报缓冲、已处理事件、已知版本、上行缓冲） |
| `internal/cmdlog` | 命令日志追加 / 校验 / 读取 |
| `internal/lease` | 租约状态机 |
| `internal/pos` | 收银：开台、加单、现金结账；离线白名单；重放与交还；开台本地合闸、结清本地分闸 |
| `internal/relay`、`internal/printer` | 驱动接口、模拟实现、真实驱动（`relay.ModbusTCP`、`printer.TCP`） |
| `internal/devicechan` | 设备通道客户端（见下） |
| `internal/app` | 组装 + 本地接口 |
| `deploy/` | 配置示例、systemd 单元 |

## 关键规则

1. **通电以网关为店内本地权威**：开台立即本地合闸，结清立即本地分闸（断网也能关电防飞单）；在线时云端随后下发同样的期望（幂等）。
2. **有未重放的离线命令时，不执行云端的通电期望**（云端还不知道离线结账，旧期望会把刚断的电重新合上）；重放完成后云端期望自然变为断电，影子收敛。
3. 继电器状态变化统一先写本地 `report_outbox`（带网关估算的变化时间）再发送；断网期间积压，恢复后先补报再轮询，云端通电区间用真实的离线断电时间关闭。
4. 下发事件按 `msgId` 幂等（`seen_events`）；打印完成上行 `printer.done`。
5. 期望状态的"已知版本"持久化，重启后不会把旧期望当新期望重放；继电器状态持久化，重启后按记录恢复（不误合闸）。

## 真实驱动（按配置选择，与模拟驱动同一接口）

继电器 `relays[].driver`：

| 驱动 | 说明 | 配置 |
|---|---|---|
| `sim`（默认） | 内存模拟，`failFirst` 演练失败重发 | — |
| `modbus-tcp` | Modbus TCP：写单个线圈（0x05，合闸 FF00 / 分闸 0000）、读线圈（0x01）回读；连接复用，失败断开重连；超时与重试；从站明确拒绝（异常码非 6）不重试；`verify` 写后读回不一致视为失败。网口继电器模块或 RS485 转以太网网关都可用，多路模块每路一个设备编号 | `addr`（host[:502]）、`unitId`（默认 1）、`coil`（从 0 开始）、`timeoutMs`（默认 2000）、`retries`（默认 2，-1 不重试）、`verify` |

打印机 `printers[].driver`：

| 驱动 | 说明 | 配置 |
|---|---|---|
| `sim-file`（默认） | ESC/POS 字节追加写文件 | `path` |
| `tcp9100` | 网络打印机 RAW 9100：每次打印新建连接、写完半关闭；同一台串行；失败重试；健康检查可选 DLE EOT 1 实时状态（bit3 脱机即不健康） | `addr`（host[:9100]）、`timeoutMs`（默认 5000）、`retries`（默认 1，-1 不重试）、`statusQuery` |

```json
"relays":   [{ "deviceCode": "relay-v302", "roomId": "1900000000000000102", "driver": "modbus-tcp", "addr": "192.168.1.60:502", "unitId": 1, "coil": 0, "verify": true }],
"printers": [{ "deviceCode": "printer-bar", "driver": "tcp9100", "addr": "192.168.1.50:9100", "statusQuery": true }]
```

单元测试用本地假服务器（`net.Listener`）逐字节校验请求（MBAP 头、功能码、地址、值）和打印字节流，覆盖超时重连、写后读回不一致、异常码、不可达。注意：小票文本按 UTF-8 发送，只认 GB18030 的中文打印机需转码（未做）；RAW 协议在"写了一半断线"时重试可能重复打印半张。

## 本地接口（只监听店内网段，部署时用防火墙限制来源）

| 接口 | 说明 |
|---|---|
| `GET /status` | 租约、设备通道、继电器、命令日志（待重放数、哈希链）、事件日志 |
| `POST /pos/open` `{"roomId","guestCount"}` | 开台 |
| `POST /pos/add-item` `{"sessionRef","itemType","name","quantity","unitPrice"}` | 加单（PRODUCT / SERVICE） |
| `POST /pos/settle-cash` `{"sessionRef"}` | 现金结账 |
| `POST /debug/network` `{"up": false}` | 演练：断网 / 恢复 |

## 构建、测试、部署

```bash
cd gateway
export GOTOOLCHAIN=local
go test ./...                 # 单元测试（签名向量、哈希链、继电器、打印、设备通道、离线收银与重放、配置）
make linux-amd64 linux-arm64  # CGO_ENABLED=0 交叉编译到 bin/
# 部署：见 deploy/moozu-gateway.service 顶部注释；配置见 deploy/gateway.example.json（含设备密钥，0640）
```

端到端（后端 48089 实例 + 本网关二进制）：`backend/scripts/e2e/device_e2e.py` 第 5 部分（网关取租约 → 经网关开台 → 云端期望通电 → 模拟继电器执行上报 → 打印事件 → 断网 → 云端判定离线 → 离线加单结账、本地断电 → 恢复 → 重放 + 补报 → 云端会话关闭、通电区间以离线时间关闭、影子收敛、哈希链完整）。

## 与原型的区别

- 包结构拆分；配置文件代替命令行参数；systemd、交叉编译。
- 新增设备通道客户端、继电器 / 打印驱动接口与模拟实现、上报断网缓冲、事件幂等。
- 网关设备身份改为一机一密钥（设备通道）；租约接口仍用 edge 模块的共享密钥签名（见下一步）。

## 下一步（未做）

- 租约接口也改用设备密钥 / 证书认证（edge 的 `GatewayAuthenticator` 接受设备签名），去掉共享密钥和下发到网关的员工令牌。
- 真实驱动：已做 Modbus TCP 继电器、网络 9100 打印机；未做 RS485 直连（Modbus RTU 串口）、USB 打印机（/dev/usb/lp0）、GB18030 转码；未在真机上验证。
- NATS MQTT 通道（Go 侧订阅 `desired` 保留消息），HTTP 长轮询保留为降级。
- 计价接 CEL 规则（`rules-poc/go`）；4G 下单排队转发；两级租约；命令日志链头定期上报云端。
