# 容量压测与性能优化报告（E1，2026-12-10 / 11）

## 1. 结论摘要

- **单实例（本机约 2 核给应用 + 0.7 核给 PG）优化后能稳定扛 75 家门店（每店 40 间房、3,000 间包房）的晚高峰**：
  290 req/s，全部接口 P50 15ms / P95 72ms / P99 183ms，0 错误；100 家门店时到顶（371 req/s，P95 763ms / P99 1.26s）。
- **优化前同一环境只能扛约 25 家**：50 家门店起房态轮询排队到秒级，整体 P95 2.9s；吞吐到顶约 125 req/s。
- **容量提升约 3 倍**，来自三处修复：房态 N+1（一次轮询 ~180 条 SQL → ~30 条）、两个缺失索引（随历史数据线性变慢）、计价引擎每次重新编译 CEL。
- **剩下的主要瓶颈都在框架层**：MyBatis-Plus SQL 解析缓存用 Java 反序列化深拷贝（占应用 CPU 约 34%）、行级安全每条 SQL 前后各一次 `set_config`（占全部语句数 59%）、每请求的门店校验 / 配置 / 套餐查询不走缓存、COMMIT 刷盘。都给了建议，本次未改（属于芋道核心 / 安全设计，需主线决定）。
- 推算：生产 8 vCPU 应用机单实例约 **200 家门店**，两实例约 **400 家**（托管 PG 8 vCPU 有余量）；要达到方案阶段 A 的 1,000 店 / 区域（2–3 台应用机），还需把每请求 CPU 再降一半以上并把轮询改推送，见第 7 节。

## 2. 测试环境（与生产的差异）

| 项 | 本次 | 生产（阶段 A 设想） |
|---|---|---|
| 机器 | 本机 4 核 / 15 GB，**应用、PG、Redis、压测脚本同机**；前三轮还有其他并行任务抢 CPU（见各轮"其他进程 CPU"） | 应用机 2–3 台，托管 RDS（一主一备），托管 Redis |
| 后端 | 单实例，JDK 25，`-Xms768m -Xmx1536m`，Tomcat 默认线程池，Druid 默认（max-active 20） | 同（建议 -Xmx4g，连接池按 PG 规格调） |
| PG | 16，本机默认参数（shared_buffers 128MB、max_connections 100），本地盘 | 托管 PG，内存和 IOPS 大得多；但多一跳网络 RTT（同可用区约 0.2–0.5ms），**每条 SQL 前后的 set_config 往返在生产会更贵** |
| 日志 | 两种口径：A 轮用本地默认（芋道 local 配置把交易 / 会员 / 收银 / 系统模块的每条 SQL 以 debug 打到日志，且每个请求打印入参 / 出参 / Controller 位置）；其余各轮 `PERF_PROD_LIKE=1`（激活 prod 名 + Mapper 日志降到 INFO），接近生产 | 生产口径 |
| 数据量 | 100 店；在一轮预热数据上按天复制出 **180 天历史**：会话 / 账单 18 万、明细 42 万、收款 21 万、钟单 7.4 万、点歌记录 6 万（每店约 3,400 个历史会话，约真实门店 1.5 个月的量） | 真实门店每天约 80 单，开业一年每店约 2.9 万个会话 —— **与历史量相关的慢查询在生产会更明显** |
| 统计 | 没有用 pg_stat_statements（要改 shared_preload_libraries 并重启共用的 PG）；改为只对压测库开语句抽样日志（2%）+ 慢语句全记 + auto_explain，再用 `pg_stat_user_tables` 看顺序扫描；应用侧用 JFR 采样 | — |

## 3. 负载模型（`backend/scripts/perf/peak_load.py`）

造数：20 品牌 × 5 店 × 40 间（K歌 24 / 足疗 16），每店 4 名技师（登录技师端）、每品牌 30 名会员（一半有储值）、点单菜单、模拟微信 / 支付宝子商户、K歌包房全部绑定模拟曲库。

每家活跃门店两个线程：

| 类别 | 内容 | 频率（每店） |
|---|---|---|
| 前台操作（闭环，平均思考 2.5s） | 开台（K歌房 70% 顾客扫码进房、30% 绑定会员；足疗房查客位 + 派钟 + 上钟）、加单、顾客扫码点单、员工代点单、到时结账：下钟 → 开始结账 → 储值 / 模拟微信主扫（下单 + 回调入账）/ 支付宝付款码 / 现金多方式收款 → 核对已结清 | 约 0.4 次操作/秒（≈ 1–1.5 req/s）；占用率目标 55%，每单停留压缩为 4–8 分钟（真实 3 小时），**写入强度约为方案估算峰值的 5 倍** |
| 前台房态轮询 | `/store/room-status/list`，2 台前台 × 每 8 秒 | 0.25 req/s |
| 钟房看板 | `/clock/board` 每 10 秒 | 0.1 req/s |
| 技师手表 | `/clock/tech/my` 每人每 5 秒 | 0.8 req/s |
| 顾客点歌页 | `/app-api/karaoke/queue/get` 每 3 秒（开台 K歌房中约 40% 的手机在点歌页） | ≈ 2 req/s |
| 顾客其他 | 包房首页 / 我的账单每人每 30 秒、点歌每人每 45 秒 | ≈ 0.5 req/s |

合计每店约 3.8 req/s，其中约 85% 是轮询。按阶段放开门店：25 → 50 → 75 → 100 家，各 3 分钟，共 12 分钟，结束后把未结的单全部结掉（drain，单独统计）。延迟是单次请求耗时；"轮询调度延迟"是压测端排队（服务变慢时轮询跟不上）。

## 4. 结果

### 4.1 各轮概况

| 轮次 | 版本 | 日志口径 | 其他进程平均 CPU | 后端 CPU | PG CPU | 全程吞吐 | 全程 P95 / P99 |
|---|---|---|---|---|---|---|---|
| A | 优化前 | 本地默认（debug SQL） | 195%（机器很忙） | 112% | 31% | 28 req/s | 13.7s / 39.4s |
| B | 优化前 | 接近生产 | 52% | 202% | 102% | 93 req/s | 4.0s / 10.3s |
| **B2（基线）** | 优化前 | 接近生产 | 3% | 230% | 118% | 114 req/s | 3.6s / 7.6s |
| C | 优化（索引初版） | 接近生产 | 3% | 204% | 71% | 210 req/s | 870ms / 1.6s |
| **C2（最终）** | 优化后 | 接近生产 | 3% | 184% | 66% | 235 req/s | 498ms / 977ms |

（CPU 是 top 采样平均，400% = 4 核满；压测脚本自身 2–8%。A 轮受其他任务干扰太大，只用来看日志口径的影响。）

### 4.2 基线 B2 与最终 C2 分阶段（延迟 ms）

| 阶段 | 活跃门店 | B2 吞吐 | B2 P50 | B2 P95 | B2 P99 | C2 吞吐 | C2 P50 | C2 P95 | C2 P99 |
|---|---|---|---|---|---|---|---|---|---|
| S1 | 25 | 88 | 15 | 270 | 415 | 90 | 10 | 38 | 210 |
| S2 | 50 | 122（到顶） | 102 | 2,935 | 4,271 | 189 | 10 | 39 | 61 |
| S3 | 75 | 118 | 258 | 4,875 | 6,971 | 290 | 15 | 72 | 183 |
| S4 | 100 | 127 | 325 | 6,510 | 9,427 | 371（到顶） | 125 | 763 | 1,263 |

错误率两轮都是 0（顾客端轮询恰好碰上结账返回的"会话不在消费中 / 本次消费已结束"算正常应答）。

### 4.3 75 家门店（S3）按接口（ms）

| 接口 | 基线 P50 | 基线 P95 | 基线 P99 | 优化后 P50 | 优化后 P95 | 优化后 P99 |
|---|---|---|---|---|---|---|
| 房态轮询 room-status/list | 4,971 | 7,503 | 8,487 | 54 | 159 | 463 |
| 技师端我的钟 clock/tech/my | 295 | 937 | 1,360 | 21 | 60 | 200 |
| 钟房看板 clock/board | 396 | 1,167 | 1,656 | 26 | 82 | 381 |
| 顾客点歌队列 karaoke/queue/get | 51 | 488 | 807 | 8 | 24 | 45 |
| 开台 session/open | 244 | 780 | 1,038 | 23 | 72 | 260 |
| 加单 bill/add-item | 192 | 662 | 1,057 | 22 | 69 | 164 |
| 扫码点单 service/guest/order | 749 | 1,562 | 2,024 | 56 | 162 | 353 |
| 开始结账 bill/start-settle | 254 | 800 | 1,137 | 38 | 111 | 267 |
| 现金收款 bill/pay | 251 | 870 | 1,338 | 36 | 110 | 154 |
| 储值收款 bill/pay | 381 | 1,141 | 1,675 | 47 | 114 | 414 |
| 微信主扫下单 pay/order/create | 352 | 1,060 | 1,415 | 32 | 78 | 474 |
| 下钟 clock/order/finish | 767 | 1,566 | 1,953 | 56 | 154 | 218 |
| 顾客点歌 karaoke/queue/add | 249 | 804 | 1,194 | 22 | 70 | 218 |
| **合计** | 258 | 4,875 | 6,971 | 15 | 72 | 183 |

基线时房态轮询每次 5 秒，占满连接池和 CPU，拖慢所有其他接口；修掉之后其余接口也一起恢复。

### 4.4 每请求成本

| | B2 基线 | C2 优化后 |
|---|---|---|
| 后端 CPU / 请求 | ≈ 20 ms | ≈ 7.8 ms |
| PG CPU / 请求 | ≈ 10 ms | ≈ 2.8 ms |
| SQL 语句 / 请求（含 set_config） | ≈ 66 | ≈ 26 |
| 其中 set_config 占比 | 63% | 59% |

## 5. 瓶颈分析

### 5.1 房态轮询的 N+1（已修）

`TradeRoomActivityProvider.activeRooms()` 对每间在用包房各调一次账单查询和 `BillService.estimateDue`，后者又查并入会话、账单（再一次）、明细、占用段、门店、计价规则、商品明细 —— 每间 7–8 条 SQL，20 间在用就是一次房态约 180 条。JFR：房态在 A 轮占应用 CPU 19%；SQL 抽样：其中"并入会话"一条就占数据库执行时间 75%（见 5.2）。

修复：新类 `BillDueEstimator`（交易模块）批量查并入会话、账单、明细、占用段、门店各一次，逐会话计算的逻辑与 `estimateDue` 完全相同（单测逐项比对：并房、冲销商品、非消费中、无账单、计价失败、无规则门店；并断言 SQL 次数与包房数无关）；`activeRooms()` 放进只读事务，十几条 SQL 共用一个连接，行级安全变量只设一次（SET LOCAL）。房态 P50 4,971ms → 54ms。

### 5.2 缺失索引（已修，Flyway `V4.5.0__moozu_perf_index.sql`）

| 查询 | 原计划 | 新索引 | 效果 |
|---|---|---|---|
| `moozu_room_session WHERE merged_into_session_id = ?`（房态 / 结账估算），以及结账关闭会话 `UPDATE ... WHERE (id = ? OR merged_into_session_id = ?)` | 按 (tenant_id, store_id) 前缀扫全店历史会话再过滤，1.8ms；UPDATE 1.5–2.7ms | `idx_moozu_room_session_merged_into (tenant_id, store_id, merged_into_session_id) WHERE merged_into_session_id IS NOT NULL` | 0.015ms；UPDATE 走 BitmapOr（主键 + 新索引）。条件里刻意不带 `deleted = 0`，手写 UPDATE 也能用 |
| `moozu_clock_order WHERE technician_id = ? AND status IN ('DISPATCHED','IN_SERVICE')`（技师手表每 5 秒、派钟） | 用 (tenant, store, technician, business_date) 扫该技师全部历史钟单，0.3–0.4ms | `idx_moozu_clock_order_tech_active (tenant_id, store_id, technician_id) WHERE deleted = 0 AND status IN ('DISPATCHED','IN_SERVICE')` | 0.03ms，不随历史增长 |

两条都是"随营业天数线性变慢"的：压测库每店只有约 3,400 个历史会话，真实门店一年约 2.9 万，基线写法到时每次 15ms 以上、每次房态 × 在用包房数。
索引试验记录：把 status 加进普通索引列（含放在第三列）PG 16 都不拿它当索引条件（关联列 tenant/store/technician 行数被低估，优化器宁可回表过滤），所以用部分索引；部分索引在通用计划（generic plan）下用不上，但通用计划代价远高于自定义计划，PG 不会切过去（已验证）。状态集合与 `ClockOrderDO.ACTIVE` 的一致性由 `ClockActiveIndexConsistencyTest` 守护。

### 5.3 计价引擎每次重新编译 CEL（已修）

`RuleService.engine()` 每次都把已发布规则 JSON 解析一遍、新建 `RuleBook`，CEL 表达式随之重新编译（JFR 约 6% 应用 CPU，房态估算和每次结账都会触发）。已发布版本只追加不可改，所以按"已发布行编号列表"缓存引擎：每次仍查一遍已发布行（新版本立即生效），命中时省掉解析和编译；不同品牌行编号不同、不会串；上限 4,096 个、超过整体清空。

### 5.4 MyBatis-Plus SQL 解析缓存（未改，建议）

芋道 `YudaoMybatisAutoConfiguration` 用 `JdkSerialCaffeineJsqlParseCache`（5 秒过期）：租户拦截器、门店拦截器、数据权限拦截器每条 SQL 都要拿一份可修改的 AST，缓存命中时用 **Java 序列化反序列化做深拷贝**。JFR：优化后仍占应用 CPU **约 34%**（租户拦截器 27%、数据权限拦截器 12%），是现在最大的单项。微基准（本机）：解析一条 17 列 SELECT 约 435µs，反序列化约 88µs —— 缓存比不缓存好，但每条 SQL 2–3 次反序列化仍然很贵。建议（按收益 / 风险）：
1. 数据权限拦截器先判断当前语句涉及的表有没有规则（moozu 表都没有），没有就不解析；
2. 换成更快的拷贝（MyBatis-Plus 自带 `FurySerialCaffeineJsqlParseCache`，需引入 Fury 库，要在 JDK 25 上验证）；
3. 同时把过期时间从 5 秒放长（语句文本只随租户 / 门店字面量变化，量有限）。
预计可降应用 CPU 20–30%。改的是芋道核心，需记 UPSTREAM.md。

### 5.5 行级安全的 set_config 往返（未改，建议）

`TenantRlsConnections`：非事务语句每次借连接先 `set_config(..., false)`、归还时再重置一次 —— 一条业务 SQL 变成 3 次往返。实测 set_config 占全部语句数 59–63%（C2：461 万条里 273 万），在本机只占数据库执行时间 14%，但**生产多一跳网络 RTT，这是最直接的延迟放大器**。建议：轮询类 GET 接口（房态已做）、`/clock/tech/my`、看板、顾客点歌队列等放进只读事务（一个请求一次 SET LOCAL）；或在 web 层对只读请求统一开只读事务。归还时重置那一步是安全设计的一部分，改它要经安全评审（E2 已合入，见 docs/security-review.md）。

### 5.6 每请求的重复查询（未改，建议）

每个带 store-id 的请求：门店校验 `moozu_store` 按 id 查一次 + 员工查一次（`StoreAccessCheckerImpl`）；配置项 `MoozuConfigService` 每个键查门店层 + 品牌层两次；套餐权益查 `moozu_platform_subscription`；技师端每次按 user_id 查技师档案。C2 中门店 + 配置 + 订阅类查询约占语句数 10%。建议加短 TTL（5–30 秒）的本地 / Redis 缓存，写入时按租户失效（员工停用、配置修改要能即时生效的，改为写入时广播失效）。

### 5.7 其他观察

- **日志口径影响很大**：local 配置的 debug SQL 日志 + 每请求入参出参打印（A 轮）在 JFR 中占约 12%（logback 4%、`ApiAccessLogInterceptor` 8%），12 分钟写了 19MB 日志。生产必须用 prod 配置（主线 E2 已加启动安全闸）。
- **COMMIT**：C2 中 COMMIT 平均 0.55ms，占数据库执行时间 27%（本机盘 fsync）。托管 PG 的盘更快；写入峰值上来后可考虑把非资金类写（点歌指令、令牌 last_seen 等）合批或异步。
- 房态接口里的叠加标记提供方（包房服务）每次轮询都执行一次"超时未到店预订释放"的 UPDATE，是读接口里夹带写，建议挪到定时任务（`MoozuJobLock`）。
- 顾客点歌队列 `queue/get` 每次还数一遍未确认指令（`COUNT(*) FROM moozu_karaoke_command`），轮询量最大的接口，可以和队列行一起缓存。
- 没有出现 >200ms 的慢 SQL（auto_explain 没有记录）；瓶颈是"语句太多"和应用侧 CPU，不是单条慢查询。

## 6. 容量推算

前提：上面的负载模型（每店 40 间房、约 3.8 req/s、85% 是轮询），以 P95 ≤ 200ms 为可接受。

| | 应用 CPU | 每请求应用 CPU | 可承载（70% 水位） | 折合门店 |
|---|---|---|---|---|
| 本机单实例（实测） | ≈ 2 核 | 7.8ms | — | **75 店稳定，100 店到顶** |
| 生产单实例，8 vCPU 应用机 | ≈ 7 核 | 7.8ms（托管 PG 下 RTT 增加，延迟会高一些，CPU 相近） | ≈ 630 req/s | **约 170–200 店** |
| 生产双实例 + 托管 PG（8 vCPU） | ≈ 14 核 | 同上 | ≈ 1,250 req/s | **约 330–400 店**；PG 侧 2.8ms/请求 → 8 vCPU × 70% ≈ 2,000 req/s，有余量 |
| 生产双实例，做完 5.4–5.6 和轮询改推送 | — | 估 ≤ 4ms，轮询请求减半以上 | — | **约 800–1,000 店** |

每店 30 间房按 0.75 倍负载、50 间按 1.25 倍折算。连接数：每实例 Druid 20，双实例 40，托管 PG 默认上限足够；四实例以上要上 PgBouncer（注意 TenantRlsConnections 第 5 条：transaction 模式要求只在事务内注入租户变量）。

## 7. 达到方案目标还需要什么（建议，未实施）

方案阶段 A：每区域 1 个单元、1,000 家店、2–3 台应用机。按上面的推算，现在的代码需要 5–6 台 8 vCPU 应用机才能扛 1,000 店的晚高峰。按收益排序：

1. **框架层每请求成本**（第 5.4–5.6 节）：SQL 解析深拷贝、set_config 往返、门店 / 配置 / 套餐缓存。预计每请求应用 CPU 降一半、语句数降 60%。
2. **轮询改推送**：房态、看板、技师手表、顾客点歌队列占请求量 85%。方案里的 WebSocket 网关（`realtime-poc/`）上线后，这些改为"变更推送 + 低频兜底轮询"（例如 60 秒），应用请求量可降到现在的 1/4 左右。在此之前，可先给轮询接口加 ETag / 版本号短路（数据没变返回 304，不走 SQL）。
3. **读写分离**：报表、对账、日报、营销人群圈选、后台列表走只读副本（`@DS("slave")` 已有数据源，按接口标注）；交易写和房态读留主库。
4. **分区与冷热**：`moozu_bill_item`、`moozu_bill_payment`、`moozu_room_session`、`moozu_clock_order`、`moozu_karaoke_play_record` 按营业日（business_date）月分区，主键带分区键需要先扩后缩迁移；超过 13 个月的分区归档到对象存储 / 分析库。点歌记录按方案直接进日志 / 分析存储，不进主库。
5. **连接池与实例**：应用 -Xmx 4g、Tomcat 线程 200 保持，Druid max-active 按"PG 核数 × 2 / 实例数"设置；多实例后上 PgBouncer（须先完成第 5.5 节的只在事务内注入）。
6. **定期回归**：本脚本可在预发环境定期跑（数据量用 `seed_history.py` 灌到 1 年），关注 P95 和每请求 CPU 两个数，防止 N+1 和缺索引回归。

## 8. 复现

```bash
# 1. 起压测实例（48094 / moozu_e1 / Redis 8），PERF_PROD_LIKE=1 为接近生产的日志口径
PERF_RESET_DB=1 PERF_WORK_DIR=/tmp/e1 PERF_JAVA_OPTS="-Xms768m -Xmx1536m" backend/scripts/perf/start_perf_server.sh
# 2. 造数（约 2–5 分钟）
python3 -I backend/scripts/perf/peak_load.py setup --state /tmp/e1/state.json
# 3. 预热一轮产生原始交易链，再灌 180 天历史
PERF_HOLD_MIN=60 PERF_HOLD_MAX=150 python3 -I backend/scripts/perf/peak_load.py run --state /tmp/e1/state.json --minutes 5 --stages 1
python3 -I backend/scripts/perf/seed_history.py moozu_e1 --days 180
# 4. 打开 SQL 统计、重启后端，正式压测（另开终端采 CPU：backend/scripts/perf/cpu_sampler.sh /tmp/e1/cpu.txt）
PG_STATS_MARK_DIR=/tmp/e1 python3 -I backend/scripts/perf/pg_sql_stats.py enable moozu_e1
python3 -I backend/scripts/perf/peak_load.py run --state /tmp/e1/state.json --minutes 12 --stages 0.25,0.5,0.75,1 --out /tmp/e1/run.json
PG_STATS_MARK_DIR=/tmp/e1 python3 -I backend/scripts/perf/pg_sql_stats.py report moozu_e1 --out /tmp/e1/sql.md
python3 -I backend/scripts/perf/pg_sql_stats.py disable moozu_e1
# 5. 对比
python3 -I backend/scripts/perf/compare_runs.py 基线=/tmp/e1/a.json 优化后=/tmp/e1/b.json --stage S3
```

## 9. 本次代码改动

- Flyway `V4.5.0__moozu_perf_index.sql`：两个索引（只加索引）。
- 交易模块：新类 `service/bill/BillDueEstimator`（批量应收预估）；`TradeRoomActivityProvider` 改为批量 + 只读事务；`BillService` 只把商品金额计算抽成包内静态方法 `goodsAmountOf`（原 `goodsAmount` 委托它，语义不变）；`RuleService.engine()` 加引擎缓存。
- 测试：`BillDueEstimatorTest`（与逐个估算逐项一致 + SQL 次数固定）、`RuleServiceEngineCacheTest`、钟房 `ClockActiveIndexConsistencyTest`。
- 脚本 `backend/scripts/perf/`：`peak_load.py`、`seed_history.py`、`pg_sql_stats.py`、`compare_runs.py`、`cpu_sampler.sh`、`start_perf_server.sh`。
