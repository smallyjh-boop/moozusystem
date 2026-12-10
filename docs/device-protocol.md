# 设备协议（网关、继电器、打印机、播放盒 ↔ 云端）

对应架构方案第 7、8 节与 `realtime-poc/README.md` 的压测结论：**状态走"期望 + 版本 + 对账"，事件走 QoS 0 + 应用层确认，设备端按消息 ID 幂等**；不用"全 QoS 1 持久会话"；MQTT 只用 3.1.1。

本文两部分：

1. **设备通道**（`backend/moozu-module-device`，本任务 R 实现）：所有门店设备共用的身份、影子、下发 / 上报。Go 网关（`gateway/`）用它代管继电器和打印机。
2. **播放盒 ↔ 点歌层**（`backend/moozu-module-karaoke`，并行任务 J 实现）：点歌队列的拉指令 / 回报快照。播放盒核心（`playerbox/`）按 J 工作树里的版本实现了客户端；**主线合并后以 J 的接口为准对齐**（见第 3 节）。

---

## 0. 设备身份（两部分共用同一签名格式）

一机一密钥：云端注册设备时返回 64 位十六进制密钥（只出现一次），密钥由主密钥派生、不入库；轮换 = 版本 +1，旧密钥立即失效；吊销不可恢复。表里已为 mTLS 一机一证预留证书指纹 / 序列号 / 到期 / 吊销列。

| 请求头 | 说明 |
|---|---|
| `tenant-id` | 租户（芋道标准头；设备接口匿名，靠它确定租户与行级安全） |
| `X-Device-Store` | 门店编号（不用 `store-id`：那个头要求员工登录） |
| `X-Device-Id` | 设备编号（门店内唯一） |
| `X-Device-Ts` | 毫秒时间戳，与云端相差不超过 5 分钟 |
| `X-Device-Nonce` | 16–64 位随机串，时间窗内不可重复（Redis 记录，防重放） |
| `X-Device-Sign` | `hex(HMAC-SHA256(设备密钥, 设备编号 \n 门店 \n ts \n nonce \n METHOD \n URI \n hex(SHA256(请求体))))` |

设备密钥派生：设备通道 `hex(HMAC-SHA256(主密钥, "moozu-device|租户|门店|设备编号|版本"))`；点歌层用前缀 `karaoke-device|`（同格式，合并后统一）。

测试向量（Java `DeviceCryptoTest`、Go `cloud_test.go`、Kotlin `DeviceSignerTest`、Python `device_e2e.py` 一致）：

```
主密钥 master-key-for-test，租户 101，门店 202，设备 relay-01，版本 1
设备密钥 = 5a34bb1836b28c505beb39be4839d44f7acbeeb4545a5645662a09d3e46fca7c
签名(ts=1700000000000, nonce=abcdefghijklmnop, POST, /admin-api/device/channel/poll, 体 {"waitMs":0})
     = 158b618b9bc7da8036fa0efd444ef4918e052f7a7ea97e60a169ad3c1061e39f
```

错误码：`1_131_000_000` 身份校验失败（签名、时间窗、重放、密钥版本）；`1_131_000_001` 设备已吊销（验签通过后才返回，不给未持有密钥的人探测状态）。

---

## 1. 设备通道（`/admin-api/device/channel/*`，全部 POST，请求体按原文签名）

### 1.1 设备影子

每台设备一个影子：**期望状态（JSON + 版本）**、**上报状态（JSON + 已应用到的期望版本）**。

- 期望内容变化才 +1 版本（同值重复设置幂等，不下发）。
- 收敛（`inSync`）= 上报版本 ≥ 期望版本，且期望里每个键与上报相等。`firmware` 键只比较 `firmware.version` 与上报的 `firmwareVersion`。以下划线开头的键是云端内部标记，不下发、不参与比较。
- 对账：不一致且距上次下发超过 `resend-after-ms` → 重发**同一版本**（`send_count` +1）；设备离线时记为积压，上线后第一次轮询就拿到。晚高峰被过滤掉的升级不算"需要重发"。
- 继电器：期望 `{"power": true|false}`；交易开台 / 转入 → 通电，结清关台 / 误开台取消 / 转出 → 断电；对账另做全量修正（期望通电 = 包房当前被占用），兜底丢失的交易事件。手动设置的通电带保持期，保持期内不修正。
- 升级：期望 `{"firmware": {"version","url","sha256","batchId"}}`；门店当地晚高峰（默认 18:00–04:00）不派发，也不下发已派发未执行的。

### 1.2 `poll`：长轮询（同时是心跳）

请求：
```json
{"waitMs": 20000, "known": {"gw-001": 0, "relay-v301": 12}, "childrenOnline": ["relay-v301", "printer-front"]}
```
- `known`：设备编号 → **已收到**（不是已执行）的最高期望版本。版本比它新的才返回；执行失败的不必回退 known，云端会按对账重发。
- `childrenOnline`：网关代管的下级里当前可达的（云端据此判断它们在线）。

响应：
```json
{"serverTimeMs": 1796905204839, "upgradeBlackout": false,
 "shadows": [{"deviceCode": "relay-v301", "deviceType": "RELAY", "roomId": "190…", "version": 13, "desired": {"power": true}}],
 "events": [{"deviceCode": "printer-front", "msgId": "print-…", "type": "printer.print", "payload": {"title": "结账单", "lines": ["…"]}, "ts": 1796905204000}],
 "children": ["relay-v301", "printer-front"]}
```
有待下发的期望或事件立即返回，否则最多等 `waitMs`（云端上限 `long-poll-max-ms`，默认 25 秒）。`serverTimeMs` 可用来锚定设备时钟。

### 1.3 `report`：上报实际状态

```json
{"reports": [{"deviceCode": "relay-v301", "reported": {"power": false}, "appliedVersion": 13, "changedAtMs": 1796905190000}]}
```
- `deviceCode` 为空表示设备本身；网关只能代报自己的下级（否则该条返回 `1_131_001_005`）。
- `changedAtMs`：状态变化的真实时间（网关断网期间的变化补报时用它）；超出 [云端 − 24 小时, 云端 + 5 秒] 改用云端时间。比已记录的上报更早的视为乱序旧上报，丢弃。
- 继电器的 `power` 变化写**通电区间**（通电开区间、断电关区间，记会话、营业日、是否云端期望），供防飞单"开台时长 vs 通电时长"核对（`GET /admin-api/device/power/session-check?sessionId=`）。
- 带 `firmwareVersion` 时更新设备版本、完成对应升级任务。

响应：每条 `accepted / inSync / desiredVersion / reportedVersion / errorCode`。

### 1.4 `heartbeat`、`uplink`

- `heartbeat`：`{"firmwareVersion": "1.0.0", "childrenOnline": [...]}`；只用 MQTT 或长时间不轮询的设备需要单独发。离线判定：超过 `offline-after-ms`（默认 30 秒）没有任何请求。
- `uplink`：设备上行业务事件 `{"events": [{"deviceCode", "msgId", "type", "payload"}]}`，按 `msgId` 去重（30 分钟），云端发布 `DeviceUplinkEvent` 给业务模块。打印机完成：`type = printer.done`。

### 1.5 事件（云端 → 设备）

QoS 0 语义：长轮询通道放在内存队列（有界 200 条，满了丢最旧），NATS 通道直接发 QoS 0。**送达由业务层保证**：未确认就带同一 `msgId` 重发，设备按 `msgId` 幂等（网关本地 `seen_events` 表）。已定义：

| type | 设备 | payload |
|---|---|---|
| `printer.print` | 打印机（经网关） | `{"title", "lines": [..], "noCut"}` → ESC/POS；完成后上行 `printer.done {"msgId","status"}` |

### 1.6 MQTT（`moozu.device.channel=nats`，NATS 内置 MQTT 3.1.1）

| 主题 | 方向 | QoS / 保留 | 内容 |
|---|---|---|---|
| `moozu/{租户}/{门店}/{设备}/desired` | 云 → 设备 | QoS 1 发布、**保留** | `{"deviceCode","version","desired","ts"}`；吊销时清空保留消息 |
| `moozu/…/event` | 云 → 设备 | QoS 0 | `{"msgId","type","payload","ts"}` |
| `moozu/…/reported` | 设备 → 云 | QoS 0、保留 | 签名信封，body 同 1.3 |
| `moozu/…/hb` | 设备 → 云 | QoS 0 | 签名信封，body 同 1.4 |
| `moozu/…/uplink` | 设备 → 云 | QoS 0 | 签名信封，body 同 1.4 |
| `moozu/…/status` | 遗嘱 | 保留 | `offline`（无法签名，只记日志；在线以心跳超时为准） |

签名信封：`{"ts": 毫秒, "nonce": "…", "sign": "…", "body": "<JSON 原文字符串>"}`，签名同第 0 节，METHOD 固定 `MQTT`、URI 为主题（防止把 A 的消息转发到 B 的主题）。设备用 clean session 订阅自己的 `desired`、`event`（网关订阅下级的）。云端也以 MQTT 客户端身份连接（不能用 NATS 核心协议直接发给 MQTT 设备）。HTTP 长轮询在 NATS 模式下仍可用（降级）。

---

## 2. 播放盒 ↔ 点歌层（`/admin-api/karaoke/device-api/*`，以 J 的实现为准）

身份：同第 0 节（播放盒的设备注册在点歌层 `moozu_karaoke_device`）。点歌队列**以播放盒本地为准**，云端只中继指令、镜像状态。

### 2.1 `pull`：拉指令（长轮询）

请求 `{"sessionId": 当前持有的会话或 null, "appliedSeq": 已执行到的 seq, "waitMs": 20000}`

响应 `{"sessionId", "roomId", "seq", "resync", "state", "commands": [...]}`：
- 包房空闲：`sessionId = null` → 播放盒清空队列。
- `resync = true`（换会话、转房、换机）：丢弃本地队列，以 `state` 为基线，`appliedSeq = seq`，随后回报一次确认基线。
- 否则 `commands` = seq 大于 `appliedSeq` 的全部指令（此前下发但未确认的带**同一 commandId** 重发）。

队列条目（`state.nowPlaying` / `state.items[]` / 指令的 `entry`）：
`{"entryId", "provider", "songId", "title", "artist", "requestedBy", "memberId", "mediaUrl", "durationSec"}`。
`mediaUrl`（可空，http/https）与 `durationSec`（可空，秒）是 D1 新增，由曲库适配器提供（SPI 可选方法 `KaraokeProvider.mediaUrl`，
默认 null；时长取 `SongInfo.durationSec`，≤0 视为没有）；模拟曲库给出时长、`mediaUrl` 为空。
兼容：老播放盒忽略新字段（回报不带也照常接受，镜像里这两个字段随之为空）；新播放盒遇到老云端字段缺失按"没有"处理；
回报时原样带回（不丢字段）。外壳取媒体：曲目 `mediaUrl` → 本机地址模板 `{provider}/{songId}` → 占位画面（按 `durationSec` 计时，
没有则用设置里的占位时长）；媒体打不开同样退回占位计时。

指令 `{"commandId", "seq", "type", "entry", "entryId"}`，type：`ADD / TOP / REMOVE / PLAY / PAUSE / NEXT / REPLAY / VOCAL_ORIGINAL / VOCAL_ACCOMPANIMENT / PITCH_UP / PITCH_DOWN`。播放盒按 seq 顺序执行，`seq <= appliedSeq` 忽略，同一 `commandId` 只执行一次，出现跳号停下等下次拉取补齐。状态机与云端 `QueueReducer` 逐条一致（`playerbox/…/queue/Queue.kt`）。

### 2.2 `report`：回报快照（即确认）

`{"sessionId", "appliedSeq", "reportNo", "state"}`：`reportNo` 单调递增（重启后从云端时间毫秒继续），旧的被云端丢弃；云端镜像 = 回报快照 + 重放 seq > appliedSeq 的指令。播放盒本地的切歌、暂停（遥控器、唱完自动切歌）直接改本地状态，下次回报带上。

### 2.3 `score`：打分 `{"sessionId", "entryId", "score"}`；断网时本地缓冲，联网后补发。

### 2.4 播放盒断网与重连

本地照常唱；指数退避（0.5 秒起，封顶 30 秒）+ 0–50% 随机抖动重连；重连后带 `sessionId + appliedSeq` 拉取补齐断网期间的指令，再回报最新快照（含断网期间的本地切歌）。

### 2.5 拒绝分类（D1）

| 错误码 | 含义 | 播放盒行为 |
|---|---|---|
| `1_108_003_000` | 认证失败（请求头格式、时间戳超窗、nonce 重放、云端未配置主密钥） | 可恢复：照常指数退避重试 |
| `1_108_003_004` | 设备已停用（**验签通过后**才返回，不给没有密钥的人探测状态） | 终止：停止同步、停止播放，大屏提示"设备已停用，请联系管理员重新绑定"，不再重试 |
| `1_108_003_005` | 身份无效：设备不存在（含冒充别的门店）或签名不正确（密钥已轮换 / 填错） | 终止：同上 |

设备通道的 `1_131_000_001`（已吊销）在播放盒核心里也按终止处理。恢复：管理员在后台"点歌 → 播放盒"轮换密钥（停用的同时重新启用）生成新登记二维码，
播放盒设置页扫码保存 → 服务重建同步引擎。核心 `SyncLoop.rejected` 暴露被拒原因，`CloudException.credentialRejected` 判断是否终止类。

### 2.6 登记二维码（D1）

`POST /admin-api/karaoke/device/register`、`/rotate-key` 返回 `secret` 与 `bindUri`（**只返回这一次**，含密钥）：

```
moozubox://bind?base=<云端地址>&tenant=<租户>&store=<门店>&device=<设备编号>&secret=<64 位密钥>&room=<包房号>
```

参数值 URL 编码（空格编码为 `%20`），空值省略；`base` 取配置 `moozu.karaoke.device-base-url`，为空用本次请求地址（管理后台页面可改后重算二维码）。
外壳 `BoxConfig.parseBindCode` 解析（也接受 JSON 形式）。`GET /admin-api/karaoke/device/list` 列出本店播放盒（不含密钥）。

### 2.7 外壳停止 / 重启同步（D1）

设置保存后重启服务：旧引擎先关闭核心（之后旧同步线程迟到的拉取结果、遥控器操作都不再改状态、不再写状态文件）并断开进行中的长轮询，
引擎换代线程（`EngineRunner`）等旧同步线程退出（最多 35 秒）后才读状态文件、建新引擎——不会有两个核心同时写状态文件。

---

## 3. 合并时要对齐的点（主线）

1. **设备身份统一**：点歌层 `moozu_karaoke_device`（播放盒）与设备通道 `moozu_device`（PLAYER_BOX 类型）是两套注册表，签名格式相同、派生前缀不同。建议点歌层改为引用 `moozu_device`（吊销、在线状态、升级统一），`KaraokeDeviceApiController` 继续保留点歌专用的 pull/report。
2. **点歌指令走 NATS**：接 NATS 后，点歌层用 `DeviceUplinkService.sendEvent(设备, commandId, "karaoke.command", 指令)` 下发（QoS 0），播放盒回报仍走 `report`（或 MQTT `uplink`）；HTTP 长轮询保留为降级。
3. 两个模块的 `DeviceAuthenticator` / `DeviceSignatureVerifier` Bean 名不同，不冲突；J 的 `DeviceAuthenticator` 用 `@Resource StringRedisTemplate redisTemplate` 会按名称注入到芋道的 `RedisTemplate` 而启动失败（本模块踩过，改名为 `stringRedisTemplate` 解决），合并时请核对。
