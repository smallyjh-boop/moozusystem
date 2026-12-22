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
| `internal/clock` | 网关时间（云端锚点 + 单调时钟，不信系统时间）、UUIDv7、按小时房费 |
| `internal/cloud` | 云端客户端：交易 / 租约（员工令牌 + `X-Gateway-*` 签名）、设备通道（一机一密钥 `X-Device-*` 签名）、断网开关 |
| `internal/store` | SQLite 建表（收银、命令日志、继电器状态、上报缓冲、已处理事件、已知版本、上行缓冲） |
| `internal/cmdlog` | 命令日志追加 / 校验 / 读取 |
| `internal/lease` | 租约状态机 |
| `internal/pos` | 会话镜像（`mirror.go`）、断网计价（`pricing.go`）、应收预估（`estimate.go`）；收银：开台、加单、现金结账；离线白名单；重放与交还；开台本地合闸、结清本地分闸。钟房（`clockops.go`）与包房服务点单 / 呼叫（`svcops.go`）、目录缓存与云端镜像（`ops.go`） |
| `internal/rules` | 房费规则引擎（CEL + 决策表，与 Java `moozu-framework-rules` 跑同一份共享用例，用例以 Java 模块里的为唯一权威） |
| `internal/staffpass` | 员工断网凭证与请求签名（共享向量 `backend/moozu-module-device/src/test/resources/staff-offline-pass/`） |
| `internal/app/staffpage` | 员工断网页（静态文件，编进二进制） |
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

鉴权（安全审查 E2）：`listen` 不是本机地址时必须配置 `localApiToken`（≥16 位随机串，否则启动报错），调用带 `Authorization: Bearer <口令>`；演练接口 `/debug/*` 只在监听本机地址或 `debugApi: true` 时开放。顾客接口凭各自凭证、不要求该口令（清单见 `localauth.go` 的 `selfAuthenticatedPath`）。员工接口 `/admin-api/*` 必须带本地口令，或云端认可的员工登录令牌（在线核对，断网只认 24 小时内验过的，S16）；技师接口 `/admin-api/clock/tech/*` 必须带技师自己的令牌。其余 `/local/*`、`/pos/*`、`/status` 都要口令。

| 接口 | 说明 |
|---|---|
| `GET /status` | 租约、设备通道、继电器、命令日志（待重放数、哈希链）、事件日志 |
| `POST /pos/open` `{"roomId","guestCount"}` | 开台 |
| `POST /pos/add-item` `{"sessionRef","itemType","name","quantity","unitPrice"}` | 加单（PRODUCT / SERVICE） |
| `POST /pos/settle-cash` `{"sessionRef"}` | 现金结账（可重复调用：已结清返回 `duplicate:true`，不再收款） |
| `GET /pos/estimate?ref=` | 到此刻应收（不落库），`ref` = 会话引用或云端会话编号，见「断网收银」 |
| `POST /debug/network` `{"up": false}` | 演练：断网 / 恢复 |
| `/admin-api/clock/...`、`/admin-api/service/...` | 钟房与点单：与云端同路径的最小子集，见下节 |
| `POST /local/guest/order` `{"roomId","lines","remark","idempotencyKey"}` + 请求头 `X-Guest-Pass` | 断网时店内扫码点单（顾客连店内 Wi-Fi），渠道 GUEST；必须带断网点单凭证（见下「断网点单凭证」），`roomId` 可省略（按凭证里的包房） |
| `POST /local/guest/call` `{"roomId","callType","note"}` + 请求头 `X-Guest-Pass` | 断网时顾客呼叫服务（G3，见下「出品单去重与断网呼叫」） |
| `GET /local/clock/confirm?token=` | 离线加钟顾客确认页（店内 Wi-Fi） |
| `GET /staff/`、`/local/staff/*` | 员工断网页与接口，见「员工断网页（H2）」 |
| `GET /local/clock/orders`、`GET /local/ops/sync` | 运维：本地钟单；立即拉目录 / 镜像云端未结会话 |
| `GET /local/ops/printed-tickets` | 运维：出品单打印记录（点单键 + 档口、先打的来源 LOCAL / CLOUD、被跳过次数，G3） |

## 断网收银（H1）

**镜像全部未结会话**（`internal/pos/mirror.go`）：在线、持有租约且没有待重放命令时，每 `ops.catalogRefreshMs` 调一次云端
`GET /admin-api/edge/sync/snapshot`（网关签名 + 当前租约令牌 + `edge:gateway:sync` 权限），一次返回本店全部未结会话（占用段、并入会话、明细、收款、
会员计价身份、可抵扣定金、钟单、点单）、未完成呼叫、包房、计价配置与钟房配置，整体写进本地表。
- 会话引用：经本网关开台的 = 开台幂等键（UUIDv7）；云端后台开的 = `c<云端会话编号>`。断网后两种会话一视同仁（加单、派钟、上下钟、加钟、点单、呼叫、结账）。
- 云端已结 / 取消 / 转房 / 并房随下一次镜像同步到本地；快照不完整或请求失败时保留上次镜像，不会误关会话。
- 取代原来逐会话拉详情的 `mirrorOpenSessions`；**后端要先升级**，旧后端没有快照接口时网关断网结账会报错（不会乱收钱）。

**断网计价**（`internal/pos/pricing.go`）：与云端结账同一口径——占用段 + 商品金额 + 会员身份 → 门店绑定的已发布规则（`internal/rules`）→ 房费、折扣、低消补足；
门店没绑定规则时按云端配置的每小时单价（云端也是这么算）。没同步到计价配置、规则网关解析不了、规则无法计价时，**拒绝结账并说明原因**，不用占位价。
`pricing.allowPlaceholder: true` 才允许用本地 `defaultPerHour / perHour` 估算（演练 / 旧配置），结果标 `estimated`。

`POS.EstimateDue(ref)` 返回 `roomFee,items,discount,minSpendTopUp,paid,deposit,due,remaining,estimated,reasons`：
`due = roomFee + items − discount + minSpendTopUp`，`paid` 含可抵扣定金（`deposit`），`remaining` = 还需收的现金。

**算不准 / 不能算的情况**（`estimated=true` + `reasons`，或直接拒绝）：

| 情况 | 处理 |
|---|---|
| 会话绑定了会员 | 估算：等级折扣按最后一次同步的等级；次卡、优惠券、积分、储值断网不能用 |
| 计价规则超过 24 小时没同步 | 估算：期间调价不反映 |
| 断网前最后一次同步会话没成功（差 2 分钟以上） | 估算：云端后来的点单、收款可能没计入 |
| 网关断网期间重启过（没有云端校时） | 估算：按本机系统时间计时 |
| 用了占位价（`allowPlaceholder`） | 估算 |
| 有没下钟的钟 | 预估里提示；**拒绝结账**（云端也会拒绝） |
| 定金大于还需付金额 | 不抵扣、提示恢复后处理（云端也只能整笔抵扣） |
| 从没同步到计价配置 / 规则不能识别 | **拒绝结账** |
| 并过房 | 可以结账：各房各算再相加，一起收款 |

**没有标记、但可能有差异的**：最后一次镜像（默认 30 秒内）到断网之间云端的改动，以及断网到云端发现（心跳新鲜窗口）之间顾客 4G 的点单——网关不知道，恢复后按下面处理。

**重放与差异**：镜像会话的命令按云端会话编号定位，幂等。店内已收的现金一律原样入账（云端 `OfflineBillService`）：
- 结账应收不一致 → 以店内实收为准，差额写一条 `ADJUST` 明细，账单照常结清（否则包房会一直被占用、后面的离线单全部重放失败）；
- 现金超出云端未付金额（断网期间云端已有人付过）→ 现金照样入账，多出部分写 `ADJUST` 明细，等店长核实退款；
- 会话在云端已取消 / 并走等没法入账 → 命令标 REJECTED。
以上都进每日对账（`EdgeOfflineReconcileCheck`）和防飞单异常事件（`OFFLINE_MISMATCH` / `OFFLINE_REJECTED`，重放完成立即登记）。

**断网判定**：交易 / 租约请求连不上云端（含反向代理 502–504）后 30 秒内的操作直接按断网处理，不再每次等超时；任何一次请求成功立即恢复。

**员工直连云端**：云端 `moozu.edge.staff-write-fresh-ms`（默认 25000，容忍丢一次心跳；0 = 员工写入一律必须经网关）：
网关心跳新鲜时放行、断网后照样拒绝。

端到端：`backend/scripts/e2e/offline_cashier_e2e.py`（网关监听 0.0.0.0 + 口令，断网由代理真实切断）。

## 员工断网页（H2）

断网时员工的后台、技师端、手表自动转到网关的 `/staff/` 页继续干活，恢复并同步完成后自动回到原页面，员工不用做任何设置。

**凭证**：员工在线时，前端静默调用云端 `POST /admin-api/device/staff-offline-pass/issue`（默认 12 小时，`moozu.device.staff-pass-ttl-minutes`，在线定时续签）：
- 子密钥 = hex(HMAC(设备密钥, `moozu-staff-offline-pass|v1`))；凭证 = b64url(载荷) + `.` + b64url(HMAC(子密钥, 载荷))；`key` = hex(HMAC(子密钥, 凭证))。
- 载荷 `s1|租户|门店|网关|用户|技师|权限|签发|过期|姓名|返回来源`：权限是签发时该员工在本店的权限，网关逐个接口检查。
- `key` 只在员工设备上，不发给网关；经 URL 片段（`#`）带入，页面读完立即从地址栏清掉。

**每次请求都签名**：`X-Staff-Pass / X-Staff-Ts / X-Staff-Nonce / X-Staff-Sign`，签名 = hex(HMAC(key, 方法\n路径含查询\n时间\n随机数\nhex(SHA256(请求体))))。
允许偏差 ±120 秒，随机数不可重用，网关本次启动之前签的请求拒绝。`code` 401 = 凭证 / 签名无效，4011 = 时间偏差（页面用 `GET /local/staff/time` 校时后重试一次），HTTP 403 = 没有权限。

| 权限代码 | 云端权限 | 能做什么 |
|---|---|---|
| `open` / `view` / `settle` | `trade:session:operate` / `trade:session:query` / `trade:bill:settle` | 开台 / 看账单 / 收现金 |
| `order` | `service:order:place` | 代客点单 |
| `callq` / `call` | `service:call:query` / `service:call:operate` | 看 / 完成呼叫 |
| `board` / `clock` / `ext` / `work` | `clock:board:query` / `clock:order:operate` / `clock:extension:request` / `clock:rotation:manage` | 看板 / 派钟上下钟 / 加钟码 / 上下班 |
| `tech` | `clock:tech:self` | 只能操作自己的钟和上下班 |

- 员工页的操作一律先写本地和命令日志（带操作人编号、姓名），再立即重放；不用网关自己的店长令牌代发。云端按该员工记账和写审计（`moozu_edge_command_log.operator_user_id / operator_name`）。
- 收现金：账单按报价时刻固定，3 分钟内有效；有新点单、金额变了就拒绝，要求重新核对。同一幂等键重复提交返回第一次的结果（表 `staff_requests`，schema v7，保留 48 小时）。
- 算不了账时显示原因、不给收款按钮；估算时逐条显示原因。
- 自动返回的条件：当前页来源就是签发时的来源、网关在线、没有待同步命令、来源连续两次可达、没有打开的对话框。只允许跳回签发时的来源，防开放跳转。
- 只有私网地址的网关才会被前端采用。监听 `0.0.0.0` 时加钟确认码用网关的私网地址。

**什么时候切**：后台连续失败 ≥3 次且持续 ≥10 秒才切；员工设备能连云端（4G）但门店网关断了时，云端拒绝写入（错误码 1_102_000_000）也会切。没有网关的门店不切换。刚切换过 2 分钟内不再自动跳，只给按钮。

**部署要求**：员工设备与顾客 Wi-Fi 分开（独立 SSID / VLAN）。网关是 http，签名能防嗅探和重放，防不了有人在同一网络里主动冒充网关、改写页面。

端到端：`backend/scripts/e2e/offline_staff_e2e.py`（`STAFF_UI_SMOKE=1` 加跑浏览器冒烟，`STAFF_UI_ONLY=switch|tech` 只跑其中一个）；页面签名自测 `node --test internal/app/staffpage/crypto.test.cjs`。

## 钟房与点单离线（E3）

门店租约守卫（edge `moozu.edge.guarded-path-prefixes`）覆盖交易、钟房营业（`/admin-api/clock/order|extension|rotation|tech|customer/`）、
包房服务点单与呼叫（`/admin-api/service/order|call/`）的 POST：**网关持有租约期间这些写入只能经网关**（在线转发或离线重放），
员工 / 技师直连云端返回 `1_102_000_000`。顾客直连（扫码点单 / 呼叫、扫码确认加钟，不带 store-id）走交易扩展点 `StoreLeaseWriteGuard`：
网关心跳新鲜（`moozu.edge.customer-write-fresh-ms`，默认 15 秒）时照常放行，网关断网后拒绝（"门店离线营业中，请到前台"）。

**网关上与云端同路径的接口**（返回芋道 `CommonResult`；带调用方自己的 `Authorization`，在线时网关用它转发云端 + 网关签名 + 租约令牌）：

| 接口 | 在线 | 断网 |
|---|---|---|
| `POST /admin-api/clock/order/dispatch` | 转发（`idempotencyKey` = 网关钟单编号） | 点钟按指定技师；轮钟按网关本地队列（空闲、会做该项目、排队最早）；同一客位有未下钟的钟拒绝 |
| `POST /admin-api/clock/order/start\|finish?orderId=`、技师端 `/clock/tech/report-start\|report-finish` | 转发 | 本地计时（到点 = 上钟 + 时长 ×（1 + 已确认加钟））；下钟按项目价 ×（1 + 加钟）（提前下钟按门店配置 `clock.finish.earlyChargeMode`）记本地账单，技师回队尾 |
| `POST /admin-api/clock/extension/request`、`/clock/tech/request-extension` | 转发（网关记住令牌摘要） | 网关生成一次性确认码（只存摘要）+ 店内确认页地址 `confirmUrl` |
| `POST /admin-api/clock/customer/extension/confirm` `{"token"}` | 转发 | 顾客凭确认码在店内确认（有效期 `ops.extensionConfirmTtlMinutes`，与云端配置一致） |
| `POST /admin-api/clock/rotation/work-status`、`/clock/tech/work-status` | 转发 | 本地排钟（上钟中不能改）|
| `GET /admin-api/clock/board`、`/clock/tech/my`、`/clock/item/list`、`/clock/technician/list` | 转发 | 本地看板 / 我的钟 / 目录缓存 |
| `POST /admin-api/service/order/place` | 转发 | 按缓存菜单报价（门店价、售罄），记本地账单，按档口本地打印出品单（`ops.stationPrinters` / `ops.ticketPrinter`） |
| `POST /admin-api/service/call/create`、`/service/call/done?id=` | 转发 | 本地登记 / 完成（同会话同类型连按返回同一条） |
| `GET /admin-api/service/call/active` | 转发 | 网关本地未完成的呼叫（含顾客经店内网络的呼叫，`channel` = GUEST，G3） |
| `GET /admin-api/service/store-menu` | 转发 | 缓存菜单 |

- **断网点单凭证（G1，安全审查 S13）**：顾客在网络正常时扫包房码进入（`/app-api/customer/room/enter`），门店登记了网关（设备类型 GATEWAY、未吊销；多台取最近在线）时云端额外返回 `offlinePass`；顾客断网点单时放在请求头 `X-Guest-Pass`。
  - 格式：`base64url(载荷) "." base64url(HMAC-SHA256(子密钥, base64url(载荷)))`（不带填充，约 130 字符），载荷 `v1|租户|门店|网关设备编号|云端会话|包房|过期毫秒`
  - 密钥：子密钥 = `hex(HMAC-SHA256(设备密钥, "moozu-guest-offline-pass|v1"))`，设备密钥就是配置里的 `cloud.deviceSecret`（云端由设备主密钥派生，不入库）；**不向网关下发任何云端共享密钥**。实现 `internal/guestpass`，Java 侧 `moozu-module-device` `GuestOfflinePassCrypto`，共享测试向量 `backend/moozu-module-device/src/test/resources/guest-offline-pass/vectors.json`（两边测试读同一份）
  - 网关校验：签名（常量时间）→ 租户 / 门店 / 网关设备编号 = 本网关配置（否则 403 "不属于本门店"）→ 未过期（401）→ 请求的 `roomId` = 凭证包房（否则 403 "只能给自己的包房点单"）→ 断网中 → 该包房网关本地当前打开的会话的云端编号 = 凭证会话（否则 403）。无凭证 / 签名不对返回 401。
  - 有效期 = min(顾客会话令牌过期（默认 12 小时）, 24 小时)；结账后会话不再是当前会话，凭证自然失效。网关密钥轮换后旧凭证失效，顾客重新扫码即可。
  - 断网后才开台的包房（云端没有会话）：G2 起顾客 4G 扫码拿包房级凭证、无 4G 扫包房桌贴码（见下条）；没装网关的门店不返回凭证。重放到云端的行为不变（渠道 GUEST）。
- **断网顾客点单界面（G2，顾客不做任何设置、不增加员工操作）**：
  - **网关店内地址自动下发**：网关每次设备通道轮询带上 `guestBaseUrl`（配置 `ops.guestBaseUrl`；不填则自动取监听网卡的私网 IPv4 + 监听端口，监听回环 / 公网时为空）；云端存最新值（`moozu_device.guest_base_url`，Flyway V4.7.0），只存 / 只下发私网 IPv4（10/8、172.16/12、192.168/16）；`/app-api/customer/room/enter` 随凭证返回 `offlineGatewayUrl`（只给签凭证的那台网关）。
  - **自动切换**：顾客端在线点单（8 秒超时）失败且判定为门店断网（网络错误 / 超时、`1_102_000_000`、HTTP 502–504）时，有凭证与网关地址就自动改走网关，沿用同一个幂等键；没有则提示请服务员协助。微信小程序直接 `uni.request` 网关（见下"小程序局域网规则"）；H5（https）顶层跳转到网关店内点单页 `http://<网关>/guest/#room=…&pass=…&order=…&back=…`（片段不发给服务器；页面读完存会话存储并从地址栏去掉），网关页自动下单、提示"网络中断，已通过店内网络下单 / Network down, ordered via in-store network"，可继续点、带"返回原页面"链接。
  - **店内点单页与接口**（免本地口令）：`GET /guest/`（Go 内嵌静态页 `internal/app/guestpage/index.html`，中英文）、`GET /local/guest/menu`（网关缓存的本店菜单，需凭证）、`GET /local/guest/orders`（本房本次经网关的点单，需凭证）、`POST /local/guest/order`（同 G1）、`POST /local/guest/pass`（桌贴码换凭证）。数量上限沿用 `ops.maxQuantity`；出品单照常按档口本地打印，恢复后照常重放（出品单不重打）。
  - **幂等（不重复下单）**：网关把顾客点单记为 `g:<云端会话|L>:<客户端键>`，与云端顾客点单的键相同；恢复重放时云端按键去重（edge 重放只允许渠道 GUEST 用 `g:` 键，会话号须一致）。网关镜像云端未结会话时也按云端幂等键镜像点单：在线其实已成功（顾客端以为超时）的单，断网后再经网关下会返回 `DUPLICATE`，不记账、不打印。
  - **断网后才开台的包房**：顾客 4G 扫包房码，云端发现门店网关已离线（租约心跳不新鲜）且云端没有该房会话 → 返回 `offlineOnly=true` + **包房级凭证**（会话字段 `LOCAL`、带签发时间，有效期 `moozu.device.guest-room-pass-ttl-minutes` 默认 240）+ 网关地址，没有会话令牌，顾客端直接进网关点单。网关只认"断网期间本地开台、云端还不知道"的会话，签发时间 ≥ 开台 − 2 分钟（旧凭证不能用于后来的会话）；云端已有会话的房只认会话凭证。网关离线时扫已有云端会话的房，云端额外给一张包房级凭证（`offlineRoomPass`），顾客端用逗号连在 `X-Guest-Pass` 里，网关依次尝试（网关可能已离线结账并本地重开）。
  - **手机只有店内 Wi-Fi（无 4G）**：包房桌贴码。安装时用 `GET /local/guest/stickers`（需本地口令）导出每间包房的地址 `http://<网关>/guest/#room=<包房>&k=<包房密钥>` 打印成二维码贴在包房桌上（一次性；网关设备密钥轮换后需重印）。**平常不用这个接口**：后台"门店管理 → 包房二维码"直接打印，云端算出的码与这里导出的一致（I2），换过密钥 / 地址会自动提示重打。断网时顾客扫它 → 网关在本房正在消费时即时签发绑定本次本地会话的凭证（2 小时、结账即失效），在线时提示扫包房码在线点单。风险评估见 `docs/security-review.md` S14。
  - **小程序局域网规则（官方文档 [局域网通信](https://developers.weixin.qq.com/miniprogram/dev/framework/ability/mDNS.html)）**：`wx.request` / `connectSocket` / `uploadFile` / `downloadFile` 的 url 可用 `${IP}:${PORT}/${PATH}`，**当且仅当该 IP 与手机处于同一网段且不是本机 IP** 时成功；局域网请求**不校验安全域名（不受服务器域名白名单限制），可以用 http / ws**。因此网关地址必须是 IP 字面地址（不能用主机名），顾客手机须连店内 Wi-Fi（与网关同网段）；mDNS 发现在 iOS 微信 7.0.18 起不可用，所以地址由云端下发而不靠发现。
  - **H5 注意**：https 页面不能 `fetch` 店内 http 网关（混合内容），所以用顶层导航；Chrome 的"私有网络访问"目前只限制子资源请求，顶层导航到私网地址不受限（如以后收紧，可给网关配店内证书）。
- **出品单去重与断网呼叫（G3，顾客 / 员工都不增加操作）**：
  - **云端出品单经网关打印**：门店登记了网关时，云端点单（顾客 4G 扫码、经网关转发的员工点单）的出品单经设备通道下发 `svc.ticket` 事件给网关自身
    （云端 `moozu-module-device` `GatewaySvcTicketPrinter`，实现包房服务扩展点 `SvcTicketPrinter`；开关 `moozu.device.svc-ticket-via-gateway`，默认开），
    网关按与离线点单相同的档口 → 打印机配置（`ops.stationPrinters` / `ops.ticketPrinter`）打印。之前云端出品单没有打印实现，只进档口待出品列表。
  - **同一点单键只出一张**：网关本地表 `printed_tickets(order_key, station)`；离线本地下单打印前、云端出品单到达打印前都先登记，**先到的打印、后到的只累加 `skipped` 不再打印**。
    两种顺序都覆盖：① 顾客在线点单超时但云端已成功、网关还没镜像 → 顾客端同一幂等键转网关下单，网关先打；恢复后云端那张（断网时在途丢失的会重发）到达被跳过；
    ② 云端那张先到并打印，之后断网、网关还没镜像这张单时顾客转网关下单 → 记账（恢复后云端按键去重），已打印的档口不再打印。
    重放到云端不会再打印：云端同键点单已存在时直接返回原单（不建出品单），新建的按 `printedRef` 标记"网关已打印"、不下发。
  - **确认与重发**（事件通道 QoS0）：云端下发后出品单仍是待出品、任务号 `svct-<出品单编号>`；网关处理后上行 `svc.ticket.done`（`PRINTED` / `DUPLICATE` → 云端标记已打印；
    `NO_PRINTER` → 停止重发、留在档口列表），上行有本地缓冲。网关每次来轮询时云端把下发超过 `moozu.device.resend-after-ms`（默认 5 秒）、还没确认、
    在事件有效期内的出品单按同一消息 ID 重发（惰性收敛，无定时任务；网关按消息 ID 与点单键双重幂等）。
  - **顾客断网呼叫**：`POST /local/guest/call`，凭与点单相同的断网凭证（会话 / 包房级 / 桌贴码换得的店内码），只能呼叫自己的包房（`roomId` 可省略），只在断网时受理（在线 409）；
    同房同类型有未完成的呼叫、或 `ops.guestCallMergeSeconds`（默认 60）秒内呼叫过 → 合并返回同一条（`DUPLICATE`，不再打印）。
    新呼叫本地登记（渠道 GUEST）并在 `ops.callPrinter`（空 = `ticketPrinter`，`"none"` = 不打印）打印呼叫单提醒员工；员工在店内把接口基址指向网关的呼叫列表
    `GET /admin-api/service/call/active` 里看到，照常 `POST /admin-api/service/call/done`。恢复后重放 `SVC_CALL`（渠道 GUEST，幂等键 = 本地编号）+ `SVC_CALL_DONE`，云端呼叫记录可见、不重复
    （云端同会话同类型已有未完成呼叫时合并为那一条）。
  - **顾客端**：在线呼叫失败且判定门店断网时自动改走网关（判定同点单）：小程序直连 `POST /local/guest/call`，H5 顶层跳到网关店内页（片段带 `call=<类型>`），
    网关页自动呼叫并提示"网络中断，已通过店内网络呼叫 / Network down, called via in-store network"；网关店内页新增"呼叫服务"按钮（加水 / 服务员 / 技师 / 结账）。
- **技师身份（断网）**：网关在线转发技师端请求时记住"登录令牌摘要 → 技师"；断网时只认见过的令牌，且只能报自己的钟。没见过的令牌请前台操作。
- **加钟顾客确认（断网）**：确认码与云端令牌同格式，技师端照常出二维码，内容是网关确认页；顾客手机连店内 Wi-Fi 扫码确认。连不上店内 Wi-Fi 的顾客无法确认，加钟不生效、不计费（与云端"未确认不计费"一致）。恢复后重放"发起 + 确认"两条命令，云端按网关记录的确认时间确认，渠道 `GATEWAY`。
- **到点提醒**：网关每秒检查本地进行中的钟，到点记事件并在 `ops.clockPrinter` 打印到点单（只提醒一次，加钟后重新计）。
- **目录缓存与镜像**：在线且没有待重放命令时每 `ops.catalogRefreshMs` 拉取服务项目、技师与技能、排钟看板、门店菜单；并镜像全部未结会话（见「断网收银」）与顾客在云端已确认的加钟。
- **命令与重放**：新命令类型 `CLOCK_DISPATCH / CLOCK_START / CLOCK_EXTEND / CLOCK_CONFIRM / CLOCK_FINISH / CLOCK_WORK / SVC_ORDER / SVC_CALL / SVC_CALL_DONE` 与收银命令写同一命令日志（同一哈希链、同一序号），恢复后一起按序上传；云端 `EdgeStoreOpsReplayer` 按网关记录的业务时间、幂等键重放（派钟按网关选定的技师与派钟类型，影响提成；点单不再打印、出品单标记 `gateway-offline`），下钟 / 点单金额与网关不一致标记 `amountMismatch` 进离线日报。重放成功后网关回填云端编号，本地明细键改为云端账单的键。
- **前端切换到网关**：技师端 / 手表 / 收银台把接口基址指向网关（`http://<网关>:8090`），路径不变；小程序技师端可在本地存储 `moozu.apiBase` 设置基址（见 `frontend/miniapp/src/api/request.ts`）。注意 https 页面不能直接请求店内 http 网关（混合内容）：手表外壳 App / 店内平板用 http 页面或给网关配店内证书。
- **不支持离线**：呼叫"接单"（`/service/call/accept`，断网时直接完成即可）、退钟（需授权）、撤回加钟、转房并房、存取酒、预订、挂账；断网前没同步到网关的会话断网时不能派钟 / 点单。

端到端：`backend/scripts/e2e/offline_clock_service_e2e.py`（见脚本头部，后端 48096 / 库 moozu_e3 / Redis 10）。

## 构建、测试、部署

```bash
cd gateway
go test ./...                 # Go ≥ 1.26.12（go.mod 要求，低版本会自动下载）；单元测试（签名向量、哈希链、继电器、打印、设备通道、离线收银与重放、离线钟房与点单、配置）
make linux-amd64 linux-arm64  # CGO_ENABLED=0 交叉编译到 bin/
# 部署：见 deploy/moozu-gateway.service 顶部注释；配置见 deploy/gateway.example.json（含设备密钥，0640）
```

上线步骤（云端注册网关、配置文件、systemd、防火墙、连云端多实例）见 `docs/DEPLOY.md` 第 3 节。云端多实例部署时 `cloud.baseUrl` 指向公网接口域名即可：设备下发事件在 Redis，网关连到任一实例都能收到。

端到端（后端 48089 实例 + 本网关二进制）：`backend/scripts/e2e/device_e2e.py` 第 5 部分（网关取租约 → 经网关开台 → 云端期望通电 → 模拟继电器执行上报 → 打印事件 → 断网 → 云端判定离线 → 离线加单结账、本地断电 → 恢复 → 重放 + 补报 → 云端会话关闭、通电区间以离线时间关闭、影子收敛、哈希链完整）。

## 与原型的区别

- 包结构拆分；配置文件代替命令行参数；systemd、交叉编译。
- 新增设备通道客户端、继电器 / 打印驱动接口与模拟实现、上报断网缓冲、事件幂等。
- 网关只有一把一机一密钥：设备通道、租约、交易 / 钟房 / 点单转发、离线重放都用它逐请求签名（含请求体与一次性 nonce）；没有员工令牌、没有共享密钥。云端见 `GatewayIdentityFilter`：网关身份只能访问白名单接口，网关新增云端调用时要同步加。员工自己发起的操作仍带员工本人令牌转发。

## 下一步（未做）

- 真实驱动：已做 Modbus TCP 继电器、网络 9100 打印机；未做 RS485 直连（Modbus RTU 串口）、USB 打印机（/dev/usb/lp0）、GB18030 转码；未在真机上验证。
- NATS MQTT 通道（Go 侧订阅 `desired` 保留消息），HTTP 长轮询保留为降级。
- 4G 下单排队转发；两级租约；命令日志链头定期上报云端。
