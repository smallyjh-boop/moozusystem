# 交接记录（每次会话结束更新，下次新会话只读这里）

## 最后更新
2026-12-10

## 当前状态
- 已完成：
  - 架构方案 v2（`docs/architecture-evaluation.md`），用户已全部确认
  - T1a–T1c：芋道 master-jdk25（SB 4.1.2）底座导入、裁剪、Flyway、启动与登录验证
  - T1d：门店层级（经营主体→门店→区域→楼层→包房→客位）、门店员工、全局身份（手机号 AES-GCM + 盲索引）、store_id 强制隔离；端到端验收 15 项通过
  - T3：交易核心 `moozu-module-trade`：开台会话 + 占用段（唯一索引防重复占用）、转房/并房、账单明细只追加 + 冲销、结账锁单、AA 并发防超付、储值条件扣减 + 流水 + 幂等、每日对账；并发验收 30 项通过
  - T7：门店迁移（平台级，`StoreMigrationService`）：停业校验、门店级表自动发现、员工关系移除、专属会员储值随店迁移、共享会员出清单、前后核对不一致整体回滚、迁移记录存档；演练 24 项通过
  - T8：房费接入规则引擎（规则版本存库、门店绑定 room_pricing_rule_id、结账生成房费/折扣/低消补足明细、账单存规则版本与计价过程）；本地调试时钟 `/trade/debug/clock/*`（仅 moozu.debug.clock-enabled=true）
  - T1e：PostgreSQL 评估报告 `docs/eval-postgresql.md`（推荐 PG，待用户决定；原型在 scratchpad/pg-eval，未入库）
  - T5：实时与设备压测（`realtime-poc/README.md`）：设备侧改为状态走保留消息+对账、事件走 QoS0+应用层确认（全 QoS1 持久会话在 NATS 上扛不住规模）
  - T4：规则引擎原型（`rules-poc/`），Java/Go 45 条用例一致
  - T2：隔离自动化防线（`.github/workflows/backend-ci.yml`）：缺上下文即报错测试、Mapper SQL 静态扫描 + 逃生口白名单、Flyway 建表规范、ArchUnit、H2 跨租户跨门店交叉测试
  - T6：门店离线演练（租约制）：`moozu-module-edge`（门店租约 + fencing token、交易写入租约守卫拦截器、网关离线命令重放、离线日报、交易表 origin 来源标记）+ Go 网关原型 `gateway-poc/`（SQLite、单调时钟锚定云端时间、UUIDv7、命令日志哈希链）；演练 `backend/scripts/e2e/offline_drill_e2e.py` 44 项通过，详见 `gateway-poc/README.md`
  - 计价约定落地 + 配置注册表 + 误开台取消：
    - 配置注册表最小可用版（架构方案 9.2）：`moozu-module-store` 的 `service/config`（`ConfigDefinition` 在代码里登记键/类型/默认值/可覆盖层级/负责人，各模块实现 `ConfigDefinitionProvider`；`MoozuConfigService` 读取顺序 门店 → 品牌 → 平台默认，门店只存差异）；表 `moozu_config_brand`（品牌级）、`moozu_config_store`（门店级）；接口 `/store/config/list|set|delete`（品牌层权限 store:config:update，门店层 store:config:update-store）。已登记 `trade.session.cancelGraceMinutes`（整数，默认 5，BRAND/STORE）、`trade.sv.splitStrategy`（PROPORTIONAL/PRINCIPAL_FIRST/BONUS_FIRST，默认 PROPORTIONAL，仅 BRAND）
    - 误开台取消 `POST /trade/session/cancel`（`SessionCancelService`）：宽限内且无有效明细（全部冲销算没有）店员直接取消；否则需 trade:session:cancel-override 且必填原因（标记越权）；会话/账单 CANCELLED、释放包房、不计费；审计表 `moozu_session_cancel_audit`，按营业日查 `GET /trade/session/cancel-audit/list`（trade:session:cancel-audit）；对账核对已取消账单无收款
    - 规则 `minChargePolicy`：MAX（默认）/ LAST，Java、Go 同步实现；共享用例加 R32–R35（共 49 条），唯一权威副本在 `backend/moozu-framework-rules/src/test/resources/rules-poc`，Go 默认读它；`rules-poc/java` 原型源码与 `rules-poc/{rules,cases}` 副本已删除
    - 储值拆分改为读品牌配置（`SvSplitStrategy`）
    - Flyway 只写了 PG 版 `postgresql/V2.5.0__moozu_config_and_cancel.sql`（菜单 900140–900144）；端到端 `backend/scripts/e2e/config_cancel_e2e.py` 42 项在本地 PG 16 上通过（见下方"已知问题"的 PG 本地跑法）
  - T10 会员档案 `moozu-module-member`（MVP 第一批之一）：
    - 表（全部品牌级、带 tenant_id、开 RLS）：`moozu_member`（account_id 关联平台全局账号，(tenant_id, account_id) 唯一；昵称、性别、生日月日、等级、来源、开卡门店 home_store_id、状态、到店次数/累计消费/最近到店营业日/常用门店）、`moozu_member_level`（编码、名称、高低、门槛、币种、折扣万分比）、`moozu_member_tag`、`moozu_member_visit`（到店记录，(tenant_id, bill_id) 唯一）、`moozu_member_store_stat`（分店统计）、`moozu_member_pii_audit`（明文查看审计）；交易表扩列 `moozu_room_session.member_id`、`moozu_bill_payment.sv_member_id / proxy_pay`。Flyway 只写 PG：`postgresql/V2.7.0__moozu_member.sql`，菜单 900400–900407
    - 个人信息：会员表不存手机号任何形式（连脱敏值也不存），只经全局账号的 AES-GCM 密文 + 盲索引；接口默认返回脱敏号（138****0000），不返回 accountId（防跨品牌关联）；明文 `POST /member/mobile/view` 需 member:mobile:view 且必填原因，每次写审计（`GET /member/mobile-audit/list`，member:mobile:audit）；全局账号存在但本品牌无档案时按"查不到"处理
    - 接口 `/member/open`（需 store-id，记开卡门店；找不到全局账号则建，再建本品牌档案并 linkIdentity；并发靠两级唯一键 + 冲突重读）、`find-by-mobile`、`page`（手机号盲索引精确查、标签、等级、状态）、`get`（脱敏 + 分店统计）、`update`、`tags`、`tag/list`、`level/list|save`、`level/discount-expression`（按等级表生成 discountBps 表达式，发布规则时用）；微信绑定只预留服务方法 `bindWechat / findByWechat`
    - 交易接入（交易依赖会员，入口 `BrandMemberTradeApi`）：开台可带 memberId，`POST /trade/session/bind-member`（消费中才可绑/解绑，先锁账单头与结账互斥；并房时会员随并入方带到主会话）；结账 `RoomPricingService` 把 `member.isMember / member.level` 传给规则引擎（引擎读的是 `in.member.*`，原来顶层 isMember=false 其实没被读），计价过程 JSON 加 `member` 段（memberId、判定、OUT_OF_SCOPE 等原因）；储值收款校验账户在本店可用、会话已绑会员时账户必须属于该会员，否则需 `proxyPay=true` 并记录
    - 到店统计：**结账同一事务内调用**（不用发件箱），账单 `markPaidIfFull` 成功（每单仅一次、持账单行锁）后 `recordMemberVisit` → 按 bill_id 查重 → 会员行原子累加（锁会员行，串行化同一会员）→ 写到店记录（唯一键兜底）→ 分店统计"先更新、无则插入" → 常用门店（次数最多，平局取最近）→ 按门槛自动升级（只升不降）
    - 配置项 `member.scope`（BRAND 默认 / HOME_STORE，仅品牌层）：HOME_STORE 时非开卡门店按散客计价、不能用/充该会员储值，但仍计到店
    - 测试：`MemberRulesTest`（脱敏、生日、标签、来源、折扣表达式用 CEL 实际编译执行）、`BrandMemberTradeApiTest`、H2 `MemberCrossTenantIsolationTest`（同手机号两品牌独立、A 查/改/删/标/看不到 B、并发开卡一条、到店按账单幂等、无租户上下文报错）；隔离扫描、建表规范、ArchUnit 全过；端到端 `member_e2e.py` 74 项 + 原有五套在 PG 16（库 moozu_i、48085）上全部通过
  - K1 统一点歌层（MVP，`backend/moozu-module-karaoke`，Flyway 只写 PG 版 `postgresql/V2.8.0__moozu_karaoke.sql`，菜单 900500–900520）：
    - 适配器 SPI `provider/spi/KaraokeProvider`（search / songDetail / playbackControl / queueOperation / reportScore / redirect，能力用 `capabilities()` 声明，未声明的抛 PROVIDER_UNSUPPORTED）、`ProviderMode` A_PLAYER_BOX / B_VENDOR_ADAPTER / C_REDIRECT；实现 `MockCatalogProvider`（资源 `karaoke/mock-catalog.json`，500 首虚构中/英/泰文，拼音首字母/歌名/歌手/泰文罗马音搜索，热度降序）、`RedirectProvider`（url 模板 + 占位符 {storeId}{roomId}{sessionId}）；全民K歌 IOT / KaraFun / 视易K米 只有骨架（不声明能力，绑定时报"未实现"），TODO 写在类注释里
    - 包房绑定 `moozu_karaoke_room_binding`（门店级，同店混用）；`/karaoke/room/capabilities` 查包房能力
    - 已点队列：`moozu_karaoke_queue`（每会话一行：seq、ackedSeq、version、镜像 state_json、播放盒回报 reported_state_json）+ `moozu_karaoke_command`（只追加，指令 ID = UUID，会话内 seq 唯一、幂等键唯一）；状态机 `queue/QueueReducer`（Python 模拟播放盒有同样实现，改一边要改另一边）
    - 点歌记录 `moozu_karaoke_play_record`（每次点唱一条，营业日索引，member_id 可空，打分只记第一次）
    - 播放盒设备接口 `/karaoke/device-api/pull|report|score`（@PermitAll + 设备签名，HTTP 长轮询）；登记 / 轮换 / 停用 `/karaoke/device/*`
    - 端到端 `backend/scripts/e2e/karaoke_e2e.py` 51 项、模拟播放盒 `karaoke_player_box.py`（可单独运行）；单元测试：适配器契约测试（`KaraokeProviderContractTest`，Mock / Redirect / 三个骨架都跑）、状态机、签名向量（与 Python 一致）
  - MVP 钟房与技师 `moozu-module-clock`（T11）：
    - 品牌级：服务项目 `moozu_clock_service_item`（时长、价格+币种、类别 FOOT/MASSAGE/EAR/SPA/OTHER、提成规则编号）；技师档案 `moozu_clock_technician`（关联芋道后台用户、工号、等级）+ 技能 `moozu_clock_technician_skill`；接口 `/clock/item/*`、`/clock/technician/*`
    - 门店级：技师在店工作状态与排队 `moozu_clock_rotation`（IDLE/BUSY/RESTING/OFF；上班须是本店有效 TECHNICIAN 岗位员工；部分唯一索引保证同一技师同一时刻只在一家店上班）；派钟锁行 `moozu_clock_queue`（每店一行，派钟先条件更新它 → 同店派钟串行）；钟单 `moozu_clock_order`；加钟请求 `moozu_clock_extension`；提成存档 `moozu_clock_commission`；防飞单审计 `moozu_clock_audit`
    - 同一技师同一时段一个钟：钟单 `slot_start_utc`（派钟时间）/`slot_end_utc`（下钟或退钟时间，进行中为空 = 无穷）上的排他约束 `EXCLUDE USING gist (tenant_id =, technician_id =, tsrange &&) WHERE status <> 'CANCELLED' AND deleted = 0` 兜底；应用层靠技师状态 IDLE → BUSY 条件更新
    - 加钟：技师/服务员发起 → PENDING + 一次性令牌（192 位随机，库里只存 SHA-256，明文只在发起时返回一次）→ 顾客免登录 `POST /admin-api/clock/customer/extension/confirm`（带 tenant-id 头 + token）确认后才计入钟数；超时 / 下钟 / 退钟时未确认的作废不计费，全部写审计
    - 下钟：项目价 ×（1 + 已确认加钟）经 `BillService.addItem` 写 SERVICE 明细（幂等键 `clock:<钟单号>`，并房后写入并入目标会话的账单）；提成走规则引擎 COMMISSION（计提基数 = 写账金额，点钟传 requested=true），存规则版本与计价过程；超时未确认 / 提前下钟写审计
    - 结账 / 误开台取消前，交易模块调用新扩展点 `SessionCloseGuard`（持有账单行锁后），钟房实现：有已派或上钟中的钟 → 1_103_002_006"有未下钟的技师（工号…）"；派钟 / 下钟先对账单头 `lockIfOpen`，与结账互斥；结账中下钟返回 1_103_002_005
    - 配置项：`clock.rotation.strategy`（FIFO_BY_LAST_END 默认 / LEAST_CLOCKS_TODAY）、`clock.rotation.requestedKeepsPosition`（默认 false）、`clock.extension.requireCustomerConfirm`（默认 true）、`clock.extension.confirmTtlMinutes`（10）、`clock.refund.graceMinutes`（10）、`clock.finish.overtimeGraceMinutes`（5）、`clock.finish.earlyToleranceMinutes`（5）、`clock.technician.levels`（JUNIOR,SENIOR,MASTER，仅品牌）
    - 看板 `GET /clock/board`；技师端 `/clock/tech/my|performance|work-status|report-start|report-finish|request-extension`（登录用户须有技师档案，只能操作自己的钟）
    - Flyway 只写 PG：`postgresql/V2.6.0__moozu_clock.sql`（菜单 900300–900341，9 张表全部开 RLS）；`init-postgres.sql` 与演练启动脚本加了 `CREATE EXTENSION IF NOT EXISTS btree_gist`
    - 测试：单元（ClockRulesTest、ClockOrderServiceTest、SessionCancelServiceTest 新增守卫用例）、H2 交叉隔离 `ClockCrossTenantIsolationTest`（模块自带建表脚本，已加进 CI 隔离测试列表）；端到端 `backend/scripts/e2e/clock_e2e.py` 72 项在 PG 16（库 moozu_h、端口 48084）连跑两次通过，原有 4 套端到端在同一实例上回归通过；已加进 CI postgres-e2e
  - T12 管理后台前端 + 楼层地图后端（2026-12-10）：
    - 后端 `moozu-module-store` 的 `service/map` + `controller/admin/map`：楼层地图表 `moozu_floor_map`（每层一份草稿 + 只追加的已发布版本，元素 jsonb，修订号乐观锁）、定位码表 `moozu_floor_map_locator`（带朝向）；接口 `/store/floor-map/*`（floor-list、draft、save-draft、generate-draft、publish、published、published-list、locator/list|save|delete|resolve）；发布校验包房存在、属于本门店本楼层、不重复，版本 +1，生成员工版 / 顾客版（顾客版去掉仅员工元素、员工备注、房型、客位数，两版都不含状态）
    - 房态聚合 `GET /store/room-status/list`：基础状态（空闲 / K歌中 / 足疗中 / K歌+足疗 / 维修停用；待清洁、预订 TODO）+ 叠加标记（SETTLING 结账中、SETTLE_STALE 结账超时、OVERTIME 超时未结、MERGED 已并房）+ 会话编号、开台时长、应收预估；阈值是配置项 `store.roomStatus.overtimeMinutes`（默认 360）、`store.roomStatus.settleStaleMinutes`（默认 15）。门店模块不依赖交易：SPI `RoomActivityProvider` 由交易模块 `TradeRoomActivityProvider` 实现；`BillService.estimateDue` 只读试算
    - Flyway 只写 PG `V2.9.0__moozu_floor_map.sql`（两表 + RLS + 菜单 900600 前台 / 900601 房态 / 900610 收银台 / 900620 楼层地图 / 900621 编辑 / 900622 发布）
    - 前端 `frontend/admin`：芋道 yudao-ui-admin-vue3 master@0993222 裁剪（见 `frontend/admin/UPSTREAM.md`）；顶栏门店切换（my-list，axios 自动带 store-id）；房态（列表 / 网格 / Konva 地图，8 秒轮询，超时标记闪烁，点包房开台 / 加单 / 转房 / 并房 / 结账 / 收款 / 取消结账 / 误开台取消）；收银台（明细含冲销、房费、低消补足，开始 / 取消结账，多笔现金 / 储值收款，写请求幂等键失败重试复用、网络错误自动重试）；地图编辑器（生成方格草稿、拖动、文字指引、保存、发布）
    - 验收：`floor_map_e2e.py` 56 项（PG 16、库 moozu_k、48087）；模块测试（FloorMapServiceTest H2、RoomStatusAndGridTest、隔离交叉测试加两张表、ArchUnit、建表规范）通过；`pnpm build` 通过；Playwright 冒烟（登录 → 选门店 → 房态 5 间 → 开台 → 加单 → 结账收款 → 地图视图 → 编辑器）通过
  - P 平台运营后台（`moozu-module-platform`，Flyway V3.0.0–V3.0.3，菜单 900700–900772）：
    - 权益：套餐 `moozu_platform_plan`（功能键 clock/karaoke/marketing/ai-report/self-service + 配额 + 价格）；有效功能 = 套餐 ∪ 订阅单开 − 单关；接口层 `@RequireFeature`（切面）+ `moozu.platform.entitlement.path-features`（按前缀，给老接口）；`EntitlementApi`（hasFeature / checkManagementQuota / consume）。门店数、账号数超配额阻断（账号配额同步 system_tenant.account_count）；包房、短信、AI 超额不阻断，记 `moozu_platform_quota_overage` 并计费。门店模块开店向导 / 新增包房经 `BrandQuotaHook`（store 模块 api/quota）接入
    - 订阅计费：`moozu_platform_subscription`（TRIAL/ACTIVE/GRACE/READONLY），提前 7 天出下一期账单（幂等），周期费按购买的门店数/包房数；中途增减按天折算进待入账；包房超额按每日快照后付；短信/AI 超额按已结束周期计；付款条件更新防重复（并发只成功一次），续费顺延并立即恢复
    - 只读：宽限期结束后每家门店在它的下一个营业日切换时刻才只读（SubscriptionStates，接口层 `SubscriptionGuardInterceptor` 实时判断）；品牌级写等最后一家门店；放行登录与 /admin-api/platform/
    - 代理商：`moozu_platform_agent_brand` 关联表（不改 system_tenant），分成比例 + 生效期，出账生成分成、付款后可结算；代理商门户只看名下品牌汇总，可为名下品牌开店
    - 代登录：申请 → 品牌管理员授权 或 平台主管审批（芋道参数配置 `moozu.platform.impersonation.approval-mode`）→ 以品牌管理员签发 scope=moozu-impersonation:<id> 的令牌，限时默认 30 分钟；`ImpersonationGuardInterceptor` 拒绝 /admin-api/trade|member|pay|platform|system/user|permission|role|tenant 的写和 `@FundOperation`；响应手机号脱敏；审计 `moozu_platform_impersonation_audit`（品牌级，品牌可查）
    - 看板：平台数据源只读聚合（品牌数、门店数、在线门店 = 租约表心跳 90 秒内、今日营业额按门店营业日、到期提醒）
    - 本地开发 `moozu.platform.entitlement.unsubscribed-policy: ALLOW`（application-local）；代码默认 DENY（未订阅品牌不能开店、功能全关），生产保持默认
  - 子任务 R（2026-12-10）：云端设备通道 + 继电器通电控制 + Go 门店网关正式版 + 播放盒核心
    - `moozu-module-device`（Flyway V3.1.0 设备 / 影子 / 通电区间，V3.1.1 升级批次 / 任务 + 菜单 900800–900808）：设备注册（网关、继电器、播放盒、打印机；网关代管下级 parent_device_id）、一机一密钥（主密钥派生不入库，`moozu.device.master-key`）、签名 + nonce 防重放（与点歌层同格式）、吊销后一切请求拒绝、轮换密钥；设备影子（期望 + 版本 / 上报 + 已应用版本，内容不变不升版本）、对账（Redis 待对账门店集合 + 定时任务重发同一版本，离线记积压，晚高峰暂缓的升级不重发）；`DeviceChannel` 接口：`PollingDeviceChannel`（默认，HTTP 长轮询，事件内存队列 = QoS0）/ `NatsDeviceChannel`（`moozu.device.channel=nats`，paho MQTT 3.1.1，期望 = 保留消息，事件 QoS0，上行签名信封）；在线检测（心跳超时）、门店 / 多门店在线看板；继电器通电控制：交易模块新增 `RoomSessionEvent`（开台 / 转房 / 结清关台 / 取消，事务内发布，设备模块 AFTER_COMMIT 监听）+ 全量修正兜底；通电区间表 + "开台时长 vs 通电时长"核对接口；升级批次（品牌级批次、门店派发、灰度按设备编号 CRC32 稳定、门店当地 18:00–04:00 禁止派发且不下发）
    - 测试：单元（签名向量、影子规则、长轮询通道）、H2 跨租户跨门店隔离（含手写 UPDATE）、NATS 集成测试（`MOOZU_NATS_IT=1` 时自动 go build realtime-poc 的嵌入式 NATS 起 11883；已在本机跑通）；隔离扫描 / 建表规范 / ArchUnit 通过
    - 端到端 `backend/scripts/e2e/device_e2e.py` 72 项通过（`start_device_server.sh`：48089、库 moozu_r、Redis 13、离线阈值 6 秒）
    - `gateway/`（Go，正式版，`gateway-poc/` 保留）：config / clock / cloud / store / cmdlog / lease / pos / relay / printer / devicechan / app；本地权威规则（开台本地合闸、结清本地分闸、有未重放离线命令时不执行云端通电期望）、上报断网缓冲（带离线时间补报）、事件按 msgId 幂等、ESC/POS 模拟打印、systemd 单元、交叉编译 Makefile；`go test ./...` 通过
    - `playerbox/`（Kotlin/JVM，Maven）：队列状态机（与点歌层 QueueReducer 一致）、按指令 ID 幂等 / seq 顺序 / 缺口等待、resync、本地操作、快照 + 单调回报序号、断网缓冲与重连补齐、打分缓冲；HTTP 客户端按 J 工作树里的 `/karaoke/device-api/pull|report|score` 实现；模拟器 `--fake`；`docs/device-protocol.md` 定义两套协议与合并对齐点
- S 全链路仿真（骨架，2026-12-10）：`backend/scripts/e2e/simulation_e2e.py`。2 品牌 × 2 店、每店 30–50 间房（K歌 + 足疗两层）、每店 8 名技师、每品牌 40 名会员（一半储值）；调试时钟 12:00 → 次日 02:00 按 15 分钟一档快进，各店并发开台 / 绑会员 / 加单 / 派钟上钟下钟 / 结账 / 现金与储值收款（含同键重放与并发重放）；结束后直接查库核对不变量（储值不为负且余额 = 流水、已结清账单 明细 = 应收 = 实收 = 收款、包房与技师时段不重叠、钟单入账一致、会员到店次数 = 结清单数）+ 每店对账 + 跨租户探测（接口 + 应用角色 RLS）。首跑 439 桌全部通过。第 3、4 批合入后补：扫码点单、预订、挂账、支付通道回调、团购、次卡积分券、授权码、报表与 AI 日报、通电核对
  - 子任务 Q（2026-12-10）：uni-app 顾客端 + 技师端 `frontend/miniapp`（未改后端）
    - 工程：uni-app vue3 `3.0.0-5030920261208003` + Vite 5.2.8 + TS（pnpm，`pnpm-workspace.yaml` 只放行 esbuild 构建脚本）；manifest H5 hash 路由；分包 `pages-customer/`、`pages-tech/`，入口 `pages/index/index` 解析扫码参数（包房码 tenant/store/room/code[/st/loc/lang]；加钟确认码 tenant/ext → 确认页）
    - 接口层 `src/api/request.ts`（uni.request，tenant-id / store-id / Bearer 头，CommonResult 解包，幂等键 newIdempotencyKey，Id = string | number 比较一律 String()）、`context.ts`（顾客 / 技师上下文存 uni 存储）、`customer.ts`、`tech.ts`；未上线接口在 `api/mock/customer.ts`，每个函数上方写了要的后端接口
    - （Q2 已替换为真实顾客令牌，以下为 Q 当时的做法）顾客令牌：后端没有，开发构建 `VITE_CUSTOMER_STAFF_BRIDGE=true`（`.env.development`）时扫码 URL 带 `st=员工令牌` 代调员工接口（房态、顾客版地图、定位码、点歌、会话账单、会员档案）；生产构建关闭，走演示数据。**上线前必须换成顾客令牌**
    - 已接真实接口：房态 `/store/room-status/list`（取包房与会话）、`/store/floor-map/published-list?audience=CUSTOMER`、`locator/resolve`、`/karaoke/room/capabilities|song/search|queue/*`（按能力显示按钮，3 秒轮询）、`/clock/customer/extension/confirm`（免登录）、`/trade/session/get`（账单）、`/member/get`（会话绑定会员时）、技师 `/system/tenant/get-id-by-name` + `/system/auth/login` + `/store/store/my-list` + `/clock/tech/my|performance|work-status|report-start|report-finish|request-extension`
    - 模拟：点单 / 呼叫 / 存取酒（L）、支付（M）、次卡 / 积分 / 券 / 储值余额（N）、未绑定会员时的会员档案
    - 地图用 view 绝对定位渲染（不依赖 canvas，小程序可用），我的包房高亮、找房高亮 + 文字指引、定位码"你在这里"带朝向；加钟确认码用 qrcode-generator 纯 JS 生成 GIF data URL（H5 内容是确认页链接；小程序 TODO 小程序码）
    - 多语言不用 vue-i18n（小程序禁 eval），`src/locale/index.ts` 自写 t() + money()；`scripts/check-i18n.mjs` 校验代码用到的键与三语结构一致
    - 验收：`pnpm install --frozen-lockfile && pnpm i18n:check && pnpm type-check && pnpm build:h5 && pnpm build:mp-weixin` 通过；冒烟 `smoke/smoke.cjs` 在 48088 / moozu_q / Redis 12（用 `start_platform_server.sh` 覆盖 PLATFORM_DB=moozu_q 启动）+ vite 48098 上 12 步全过；CI `frontend-ci.yml` 新增 `frontend-miniapp` 任务
  - 子任务 Q2（2026-12-10）：微信小程序接入 + 顾客侧 app-api（`backend/moozu-module-app`，Flyway `V3.6.0__moozu_app.sql`，菜单 901400–901420，错误码 1_114）
    - 表（全部开 RLS）：`moozu_app_member_token`（品牌级，登录令牌）、`moozu_app_room_token`（门店级，顾客会话令牌）、`moozu_app_scene`（门店级，小程序码短码）、`moozu_app_pay_order`（门店级，小程序支付单）、`moozu_app_wx_subscribe`（品牌级，订阅额度）、`moozu_app_wx_message`（品牌级，发送记录，按业务键幂等）。令牌 / 短码一律只存 SHA-256
    - 顾客会话令牌（请求头 room-token）：`r.<门店 base62>.<32 位随机>`，校验时切到令牌里的门店上下文按摘要查（无需跨门店查询）；只能操作签发时的会话（会话编号、包房一律取自令牌，接口不收）；会话不再是 OPEN / SETTLING（结清、误开台取消、并房）即失效并吊销；最长 12 小时。登录令牌（member-token）：`m.<40 位随机>`，7 天
    - 小程序码 scene：`<租户 base62>.<门店 base62>.<随机>`，固定 32 字符（微信上限）；租户、门店都从 scene 取（扫码时没有租户头）；可过期、可吊销；加钟确认码把加钟一次性令牌用 scene 派生的密钥 AES-GCM 封进库里（库泄露也解不开）。H5 用同一 scene 的链接 `?scene=`
    - 微信统一接口 `wechat/WxMiniClient`（code2Session、getPhoneNumber、getwxacodeunlimit、订阅消息）：`MockWxMiniClient`（默认；code "u:xxx" 当同一个人，"phone:138..." 当手机号）/ `HttpWxMiniClient`（mode=REAL，stable_token）。支付 `wechat/MiniPayGateway`：`MockMiniPayGateway`（默认，mock 调起参数，回调走调试接口 `/app-api/wx-pay/mock/notify`，仅 `moozu.debug.app-pay-enabled=true` 加载）/ `WechatPayV3Gateway`（JSAPI 下单 + RSA 签名、回调验签 + AEAD 解密，单测用本地密钥对验证）
    - 登录：code → openid / unionid → 全局账号（先 appId+openid，再按 unionid）→ 本品牌会员（配置 `app.member.autoRegister` 默认 true 自动建档，来源 MINI_APP）；新用户先发只带 openid 的令牌（needPhone），手机号授权后找 / 建全局账号（仍是密文 + 盲索引）并绑定微信身份。直接用了 member 的 `BrandMemberService.open / findByMobile / findByWechat / detail`，member 模块未改
    - 支付：账单 SETTLING 后才能下单，金额后端算（应收 − 已付）；回调 CREATED→PAID 条件更新 → `BillService.pay(方法 WXPAY，幂等键 wxpay:<商户单号>)`；写收款失败（如店员同时收了现金导致超付）记 apply_error 待人工退款。**改了交易模块一处**：`BillService` 加常量 `PAY_WXPAY` 并放行该方法（合并时并入 M 的支付通道）
    - 订阅消息：`MiniMessageService`（最小接口，合并时与 N 的触达统一）：授权额度 +1 / 发送扣 1、无额度记 NO_QUOTA；加钟确认码生成时自动发"加钟待确认"，店员 `POST /admin-api/app/notify/bill-due` 发"账单待付"，预订提醒留给 L 调 `send`
    - **改了钟房模块两处（只追加）**：`ClockOrderService.previewByToken`（凭令牌只读预览，已登记隔离白名单）；`ClockBoardService.CurrentClock` 加 `roomNo / roomName`
    - 接口：`/app-api/wx/config|login|phone|logout|member/me|subscribe/accept`、`/app-api/customer/room/enter|room/info|floor-map/list|floor-map/locator/resolve|scene/resolve|clock/extension/preview|clock/extension/confirm`、`/app-api/karaoke/*`、`/app-api/trade/bill/my`、`/app-api/wx-pay/prepay|order|notify/{租户}`；后台 `/admin-api/app/scene/room|clock-extension|list|revoke`、`/app/notify/bill-due`、`/app/message/list`、`/app/pay/list`
    - 前端 `frontend/miniapp`：去掉员工令牌桥接；入口按 scene 解析（小程序 query.scene / H5 ?scene=）→ 包房码换会话令牌 / 加钟码进确认页（先预览再确认）；`src/api/wx.ts` 条件编译：小程序 uni.login / getPhoneNumber 按钮 / requestSubscribeMessage / requestPayment，H5 在后端模拟时用模拟 code；技师端加钟后换确认码（小程序显示后端小程序码图片，H5 显示链接二维码），当前钟显示包房号；manifest 小程序 appid 为占位符 `wxMOOZU_APPID_PLACEHOLDER`（注释写了去哪里填）
    - 验收：`app_e2e.py` 53 项（48088 / moozu_q / Redis 12，连跑两次）+ 同实例 `clock_e2e.py` 72 项、`karaoke_e2e.py` 51 项回归；单元 `MiniCodesTest`、`WechatPayV3GatewayTest`、`MockWxMiniClientTest`、`MiniTokenServiceTest`（越权：伪造门店 / 换租户 / 过期 / 吊销 / 会话结账·并房后失效 / 结账中仍有效）、H2 `MiniAppCrossTenantIsolationTest`（已加进 CI 隔离测试列表）；隔离扫描、建表规范、ArchUnit 通过；trade / clock 模块测试回归通过；前端 build:h5、build:mp-weixin、type-check、i18n:check 通过，冒烟 12 步（扫码 → 会员登录 + 手机号 → 地图 → 点歌 → 加钟预览确认 → 报钟结束 → 在线支付结清）
    - **上线需要用户提供的微信资料**：
      1. 小程序 AppID（公众平台 → 开发管理 → 开发设置）→ 后端 `MOOZU_WX_APP_ID`、前端 manifest `mp-weixin.appid`
      2. 小程序 AppSecret → 只给后端，环境变量 / 密钥管理 `MOOZU_WX_APP_SECRET`，并在同页配置"IP 白名单"（后端出口 IP）
      3. 服务器域名：request 合法域名填后端 https 域名（ICP 备案、TLS 证书）；前端 `.env.production` 的 `VITE_API_BASE` 同域名
      4. 小程序"用户隐私保护指引"里声明手机号、位置等用途；手机号快速验证组件为付费能力，需开通并充值
      5. 订阅消息：在小程序后台"订阅消息"里选用 3 个一次性模板（加钟待确认、账单待付、预订提醒），把模板 ID 与字段名给我们（`moozu.app.wechat.templates` 与发送代码里的 data 键要对上）
      6. 微信支付商户号（服务商模式时还要子商户号 / 服务商 AppID，届时由 M 的通道统一）、商户 API 证书序列号、商户 API 私钥（PKCS#8 PEM 文件，密钥管理挂载路径 `MOOZU_WXPAY_PRIVATE_KEY_PATH`）、APIv3 密钥（`MOOZU_WXPAY_API_V3_KEY`）、微信支付公钥 ID 与公钥文件（`MOOZU_WXPAY_PUBLIC_KEY_ID / _PATH`）；商户号与小程序 AppID 完成关联（商户平台 → 产品中心 → AppID 账号管理）
      7. 支付回调公网 https 地址前缀（`MOOZU_WXPAY_NOTIFY_BASE_URL`，实际回调 `/app-api/wx-pay/notify/{租户编号}`）
      8. 开放平台账号（可选，要 unionid 打通公众号 / 多个小程序时）；生成小程序码所需的已发布版本（`env-version` release / trial）与入口页 `pages/index/index`
      9. 生产配置：`moozu.app.wechat.mode=REAL`、`pay.mode=WXPAY_V3`、`moozu.debug.app-pay-enabled` 不得开启、`moozu.app.h5-entry-url` 填 H5 正式地址
- 进行中：
  - T5：实时与设备原型（`realtime-poc/`，子代理压测中，未提交）
  - T1e：PostgreSQL 评估（子代理，报告写到 `docs/eval-postgresql.md`）
- 下一步：
  1. MVP 第一批已全部合入（会员 T10、点歌层 K1、钟房 T11、管理后台前端 + 楼层地图 T12）；第 2 批平台运营、网关/设备通道进行中；钟房小程序确认加钟页已由 Q 完成（H5）
  2. 业务侧：申请全民K歌开放平台测试账号（对接资料清单见 `QmkgIotProvider` 类注释）；KaraFun / 视易K米 资料；走访 2–3 家融合店签种子门店意向
  2. T6 遗留：4G 下单改排队转发、一机一证、两级租约、epoch 校验进事务（`gateway-poc/README.md` 第 6 节）

## 已知问题 / 坑
- 并行任务共用 `~/.m2`：别的工作树 `mvn install` 会覆盖本地仓库里的 moozu 模块 jar；构建自己的服务包用 `mvn package -pl yudao-server -am`（从本工作树源码构建依赖）
- `@Resource StringRedisTemplate redisTemplate` 会按名称注入芋道的 `RedisTemplate` 而启动失败，字段名用 `stringRedisTemplate`；`@Resource` 字段名不要和别的模块 Bean 撞名（如 `reconcileService` 撞 trade 的 ReconcileService）
- 建表脚本里列名不要以 `key` 开头（隔离扫描器 SchemaModel 会当成索引定义），设备表用 `secret_version`
- **数据库已切 PostgreSQL 16**（2026-12-10）：本地 `service postgresql start`，角色/库用 `backend/scripts/db/init-postgres.sql` 初始化；MySQL 不再使用
- RLS：应用连接经 `TenantRlsConnections` 把 TenantContextHolder 写入 `app.tenant_id`（事务内 SET LOCAL，非事务会话级并在归还时重置）；没有租户上下文时 moozu 租户表返回 0 行；`@TenantIgnore` 不放开 RLS，跨租户必须走 platform 数据源（见 StoreMigrationService）
- PG 坑：未加引号的列别名会被转小写；`deleted` 是 smallint；jsonb 列靠 URL `stringtype=unspecified`
- 构建必须 UTF-8 环境（芋道测试资源有中文文件名）：`export LC_ALL=C.UTF-8 LANG=C.UTF-8`
- 芋道种子数据含示例云密钥，已清除；以后合入上游 SQL 要先扫密钥（GitHub 推送保护会拦）
- Flyway 关闭了占位符替换（种子数据里有 `${...}`）
- 改过 V1 基线后本地库要重建（校验和变化）
- 唯一键带 `deleted`（bit）：同一键逻辑删除两次会冲突，芋道同样的问题，后续统一改为删除时间戳
- 雪花 ID 的 workerId 目前用 MyBatis Plus 默认算法，多节点部署前要显式配置
- 原型压测会占满临时端口，可能抢到 48080：已用 `sysctl -w net.ipv4.ip_local_reserved_ports=48080` 规避（容器重启需重设）
- "0 时长不收低消"、"赠送从最后一段扣"、"转房低消取各段最大"是规则原型自定的业务约定，待产品确认
- PG 的 V2 脚本还没写，等用户对 T1e 结论拍板
- 计价约定已确认：赠送从最后一段扣（不配置）；转房低消默认各段最大，规则版本可设 `minChargePolicy: LAST`；误开台走取消接口（引擎仍保留"0 时长段不触发低消"）；储值拆分默认按比例，品牌可配
- MySQL 目录没有 V2.5.0（按要求只写 PG 版）：在 MySQL 上启动的实例没有配置表和取消审计表，调用新接口会报表不存在；`MigrationConventionTest` 读 mysql 目录，会因 StoreConfigDO / SessionCancelAuditDO 找不到表而失败，主线把它改读 postgresql 目录后应通过（需支持 `CREATE [UNIQUE] INDEX` 独立语句和 `COMMENT ON`）
- PG 本地跑端到端的做法（主线 PG 版 V2.0–V2.4.1 就绪前）：把 mysql V2 脚本粗转成 PG 放到文件目录，`spring.flyway.locations` 追加 `filesystem:` 该目录；芋道 PG 种子要 `setval('system_tenant_seq', …)`（见 eval-postgresql.md）；`StoreLeaseMapper` 用了 MySQL 专有的 `UTC_TIMESTAMP(3)`/`TIMESTAMPDIFF`/`DIV`，PG 上租约守卫会报错，本地用 `--moozu.edge.guarded-path-prefixes=/__none__/` 关掉守卫跑
- `SvLedgerMapper.sumByAccount` 的别名已加双引号（PG 会把未加引号的别名折成小写，对账取不到值）
- Flyway 版本：V2.2.0 由主线占用，T6 用 V2.3.0（`V2.3.0__moozu_edge.sql`）；已跑过 V2.3.0 但没有 V2.2.0 的库（如演练库 moozu_t6）合入主线后会报乱序，直接删库重建
- 交易写接口（`/admin-api/trade/**` 的 POST）现在经过租约守卫：门店租约在网关且未过期时，非网关来源返回 1_102_000_000；网关来源必须带签名与当前 fencing token
- 演练后端要单独起实例（48082、库 moozu_t6、主从数据源都要改、Redis 库 6），用 `backend/scripts/e2e/start_offline_drill_server.sh`；jar 复制改名后启动，避免别人 `pkill -f yudao-server.jar` 误杀
- application-local.yaml 的 slave 数据源也指向 ruoyi-vue-pro，单独起实例时必须一起覆盖
- 芋道 LocalDateTime 序列化按 JVM 默认时区转毫秒，`*_utc` 列在非 UTC 时区的 JVM 上会偏移；演练用 `-Duser.timezone=UTC`
- 【已修复】冷启动并发撞唯一键时连接池耗尽：MyBatisExceptionTranslator 首次翻译异常时在锁内借新连接读元数据，持事务连接的线程都在等锁 → 互等 60 秒。`moozu-framework-store` 的 MybatisExceptionTranslatorWarmup 在应用就绪时预热；3 轮冷启动复测通过

- 交易模块的加单/转房/并房先对账单头做 `status='OPEN'` 条件更新（同一行锁），与结账互斥；这是唯一会锁单头的高频操作，晚高峰单张账单并发很低，可接受
- 储值消费用 `SELECT ... FOR UPDATE` 加锁读后再条件扣减（REPEATABLE READ 下普通读会读到快照，不能用于重试计算）
- 时间列 `*_utc` 用 UTC 的 LocalDateTime（避免 JDBC serverTimezone 换算）

- 门店迁移用 JDBC 直接执行（平台级、跨租户），每条 SQL 显式带 tenant_id/store_id；这是隔离白名单里需要登记的用法

- 新增 @TenantIgnore / @StoreIgnore / @InterceptorIgnore / executeIgnore / setIgnore(true)、手写 SQL 缺 tenant_id/store_id 条件、动态拼接 SQL，必须登记 `backend/moozu-framework-store/src/test/resources/isolation-allowlist.txt`（类#方法 理由），否则 CI 失败；删代码要同步删条目
- 新表规范由 `MigrationConventionTest` 检查（V2+）；平台级表登记 `schema-conventions.txt` 或表注释写"平台级"
- 新增 moozu-module-* 要加进 CI 的 `-pl` 列表（ArchUnit 只扫已编译的 moozu 模块）
- 芋道原有风险（T2 发现）：
  - 【已修复】TenantContextHolder（及 Security 上下文）随新线程继承：改为不继承，跨线程只经 TtlRunnable/TtlExecutors（@Async 已包装）；CacheUtils 异步刷新线程里没有租户上下文（现有加载器都是平台级数据）
  - 【已修复】实体显式 tenantId 进 INSERT/UPDATE：新增 `TenantWriteGuardInnerInterceptor`，有租户上下文且未 ignore 时，显式写入的 tenant_id（实体、update(wrapper) 的 SET、手写 SQL、批量写）必须等于上下文，否则抛"禁止跨租户写入"；平台跨租户写用 TenantUtils.execute(目标租户) 或 executeIgnore
  - 【已修复（最小修复）】FileDO 不分租户且匿名可读：上传路径加 `tenant-<租户>/` 前缀，显式公开的文件为 `public/tenant-<租户>/`；下载非公开文件需登录且只能读本租户；文件记录的查/删按当前租户过滤。剩余：infra_file / infra_file_content 补 tenant_id（主线 Flyway）后去掉 @TenantIgnore；S3 类存储需私有桶 + 预签名读；会员端（app-api）没有私有文件下载接口；修补前上传的无前缀文件租户用户读不到
  - 【已修复】登录前枚举租户：simple-list 改为需登录 + system:tenant:query；get-id-by-name 登录页依赖，保留匿名但按 IP 限流 10 次/分钟，生产建议用 get-by-website
  - 未修：SmsCodeDO 表有 tenant_id 却 @TenantIgnore；@TenantIgnore 接口未带租户头时整请求忽略租户；@InterceptorIgnore(tenantLine) 会同时关掉门店拦截器（写入守卫也随之放行）

- 有 store_id 列的表必须是门店级实体（隔离规范）；品牌级/平台级表里表示"某门店"的列不能叫 store_id（如 occurred_store_id、migrated_store_id）
- 隔离扫描器的建表模型支持 RENAME COLUMN；H2 测试建表脚本 `moozu-module-store/src/test/resources/sql/create_tables.sql` 要跟 Flyway 同步维护

- 我们的类名避开芋道已有 bean 名（如 ConfigController/ConfigService → StoreConfigController/MoozuConfigService）

- 会员（T10）：
  - 门店迁移（StoreMigrationService）还不搬会员档案：迁走门店的 `moozu_room_session.member_id`、专属会员储值账户的 member_id 在新品牌里没有对应档案（储值收款对"没有档案的 member_id"不做范围校验，保持可用）；迁移管线要补"按在该店有消费/储值切分会员 + 新品牌建档（复用全局账号）"
  - 同一幂等键的并发收款重放：已修复，`BillService.pay` 撞到超付/不在结账中时按幂等键重读并返回原收款（trade_concurrency_e2e 6b）
  - 会员表唯一键 (tenant_id, account_id) 是部分索引 `WHERE deleted = 0`；标签、分店统计、到店记录的唯一键不含 deleted（去标签物理删除）
  - 错误码区间 1-106-xxx-xxx 归会员模块（`MemberErrorCodes`，交易里会员相关的报错也用它）
  - H2 建表 `moozu-module-member/src/test/resources/sql/create_tables.sql` 要跟 V2.7.0 同步维护
  - 会员模块类名统一 `BrandMember*` 前缀，避开芋道 member 模块的 bean 名（MemberUserService、MemberLevelService、MemberTagService 等）
- 钟房：调试时钟前拨后再复位（时钟倒退）可能让新钟与旧钟时段"重叠"而被排他约束拒绝，演练库删库重建即可；clock_e2e.py 开头会把调试时钟拨到下一个 06:05（营业日切换后）
- 钟房：`/admin-api/clock/` 还没进门店租约守卫（edge 的 guarded-path-prefixes 只有 /admin-api/trade/），网关持有租约时云端仍可下钟写账，离线方案定了再纳入
- 钟房：转房不迁移进行中的钟（钟单 room_id/seat_id 停在原包房，下钟仍写同一会话账单）；看板显示的是派钟时的包房
- 钟房待产品确认：①未上钟退钟恢复原排队位置、上钟后退钟排队尾；②休息回来排队尾；③提前下钟仍收整钟（只写审计）；④超时不收费（没有顾客确认就不收）；⑤加钟按整钟加、同一钟同时只能有一个待确认加钟；⑥上钟 10 分钟内退钟免授权不计费；⑦提成计提基数 = 写账金额（含加钟），点钟奖励每钟一次；⑧业绩与提成按派钟时的营业日、按门店统计（借调技师提成归属店未区分）；⑨一个客位允许同时多个钟（四手按摩），未限制

- 点歌层（K1）：
  - 本地跑：库 `moozu_j`、端口 48086、Redis 库 10（`DRILL_PORT=48086 DRILL_DB=moozu_j DRILL_REDIS_DB=10 start_offline_drill_server.sh`），`BASE_URL=http://127.0.0.1:48086 python3 -I backend/scripts/e2e/karaoke_e2e.py`
  - 需要配置 `moozu.karaoke.device-master-key`（application-local.yaml 有开发值，环境变量 MOOZU_KARAOKE_DEVICE_KEY）；为空则所有播放盒请求被拒
  - 错误码用 1-108（1-103~1-107 留给并行的钟房、会员等模块）
  - 隔离扫描的建表解析器把以 KEY / INDEX / UNIQUE / CHECK 开头的列名当成索引（列名 key_version 会让 MigrationConventionTest 崩），新列名避开这些前缀
  - 点歌接口不在 edge 租约守卫范围（守卫只管 `/admin-api/trade/` 的 POST）：门店断网时队列在播放盒本地照常工作，云端只是镜像
  - 待做：扫码会话级顾客令牌（本期顾客点歌先用员工接口）；接 NATS/MQTT（指令走 QoS0 主题 + 应用层确认，快照走保留消息，长轮询保留为降级）；B 模式原厂队列回报；点歌记录按营业日分区 / 迁分析存储；播放盒一机一证 mTLS；主密钥轮换过渡（双主密钥）；长轮询占 Servlet 线程（接 MQTT 前设备量大时要改虚拟线程或异步）
- 前端：`pnpm ts:check`（vue-tsc）上游本身就有大量报错（自动导入类型等），CI 只跑 `pnpm build`；`.env.local` 的 VITE_BASE_URL 留空走 vite 代理，代理目标用 `MOOZU_PROXY_TARGET` 覆盖
- 前端菜单来自后端：V1 基线里商城、ERP、AI 等菜单在前端已无页面，控制台会提示"未找到视图组件"；V2.0–V2.5 的门店 / 包房 / 员工 / 配置等菜单 component 也还没有页面
- 子代理共用同一个 scratchpad 目录：并行任务的临时文件、jar 副本要用独占前缀，否则会互相覆盖（本次就被覆盖过一次 srv/t6-cloud.jar）
- H2 测试建表里地图 JSON 列用 text（H2 没有 jsonb），部分唯一索引省略
- P 平台模块注意：@Resource 按字段名先匹配 bean，平台模块字段曾因 `billMapper` 撞上交易模块 BillMapper 启动失败，已改名 platformBillMapper / platformClock / platformProperties；以后新模块注意字段名
- 代登录签发令牌要包 `DataPermissionUtils.executeIgnore`：芋道签发时读被代登录账号，会套用平台客服在品牌租户里的数据权限（查不到）
- 芋道自带"切换租户"（system:tenant:visit）可绕开代登录审批，品牌套餐不要给这个权限，平台侧应收紧（未改）

## 重要决定（以及原因）
- 交易依赖会员、会员不依赖交易（`BrandMemberTradeApi` 是唯一入口）：计价、储值、到店统计都在交易流程里发生，会员模块只提供身份与统计；避免循环依赖
- 到店统计选"结账同一事务"而不是发件箱：目前没有发件箱投递基础设施，统计与账单状态强一致更简单；幂等由"账单 PAID 只成功一次 + bill_id 查重 + 唯一键"三层保证；代价是收款事务多锁一行会员行（同一会员并发结账很少）
- 会员等级折扣不在会员模块直接算：计价唯一依据是规则（可回放、Java/Go 一致），等级表的折扣万分比通过 `/member/level/discount-expression` 生成规则表达式再发布；改等级折扣需要发布新规则版本
- 点歌队列串行化用"队列行 SELECT ... FOR UPDATE"，不用 Redis 原子操作：seq、指令、镜像、点歌记录同库同事务落盘，没有双写补偿；一个包房并发只有十几人，行锁足够，不同包房互不影响
- 点歌镜像 = 播放盒最近回报的快照 + 重放 seq 大于回报 seq 的指令；回报带单调 reportNo，旧回报丢弃；播放盒回报的 appliedSeq 小于已确认值（重启丢状态）也照收，之后的指令会再次下发；镜像变化（含播放盒自己唱完切歌）version +1，客户端按 sinceVersion 轮询、sinceSeq 取指令增量
- 播放盒换会话（开台 / 转房 / 换机）时拉取返回 resync + 完整镜像，队列跟着会话走不跟包房
- 播放盒身份独立于 edge 网关：一机一密钥，密钥 = HMAC(主密钥, 租户|门店|设备编号|版本) 不入库，轮换版本即吊销；签名覆盖请求体 + nonce（Redis 防重放）；不要求员工登录，门店上下文只取自已验签的设备记录（不用 store-id 头，那个头要求登录）
- C 模式不接管队列，A/B 包房调跳转、C 包房调点歌都返回 PROVIDER_UNSUPPORTED；B 模式指令由适配器同步转原厂，转发成功即视为确认（Delivery.VENDOR）
- 交易 → 设备用 Spring 应用事件（事务提交后）而不是发件箱：同进程模块化单体只需要"提交后通知"；丢事件由设备对账的"包房占用 vs 期望通电"全量修正兜底（见 `RoomPowerService`）。需要跨进程时再改发件箱
- 设备密钥由主密钥派生不入库（数据库泄露拿不到设备密钥）；吊销判断放在验签之后（不给未持有密钥的人探测设备状态）
- 设备时间：通电区间、升级、晚高峰用交易时钟（调试时钟可拨）；在线判断、签名时间窗用系统时间
- 网关是店内通电的本地权威：断网结账必须能立即断电；有未重放离线命令时忽略云端旧期望，重放后云端期望自然收敛
- StoreContextHolder 关闭"随新线程继承"（只经 TtlRunnable/TtlExecutors 显式传递），防止线程池工作线程永久带上某门店或 ignore=true；StoreDatabaseInterceptor 不缓存"表未注册"的结论
- 自有模块 artifactId 用 `moozu-` 前缀、包名沿用 `cn.iocoder.yudao.*`：芋道按 base-package 扫描
- store_id 用第二个 TenantLineInnerInterceptor 实现，只作用于继承 StoreBaseDO 的表；缺上下文报错不跳过；实体 storeId 不参与写入
- 门店本身（moozu_store）是品牌级表；门店访问 = 门店属于当前租户 且（有 store:store:all 或是有效门店员工）
- 全局身份表是平台级（@TenantIgnore），关联表列名用 link_tenant_id 避免被租户拦截器改写
- 门店租约：epoch 即 fencing token，每次易主（获取 / 交还 / 收回）+1，到期一律用数据库时间判断；过期后不能续约只能重新获取；收回为惰性（读时条件更新）；离线重放用网关估算的业务时间（TradeClock.callAt），网关会话引用 = 开台幂等键

- 钟房派钟串行用"每店一行的锁行"而不是锁全部技师行：锁粒度清楚、不会与下钟（只锁自己的技师行）死锁；所有涉及同一会话的写操作都先锁账单头，锁顺序固定 账单头 → 队列锁行 / 钟单 → 技师状态
- 钟房对交易模块只加了扩展点（SessionCloseGuard、BillMapper.lockIfOpen、BillService.getSessionGroup），交易模块不依赖钟房模块
- 加钟确认令牌只存摘要，顾客端按摘要跨门店定位（StoreUtils.executeIgnore，已登记隔离白名单），仍受租户隔离和 RLS 约束

## 本次改动的文件
- Q2 微信小程序 + 顾客 app-api：`backend/moozu-module-app/`（新模块）、`backend/pom.xml`、`yudao-server/pom.xml`、Flyway `postgresql/V3.6.0__moozu_app.sql`、`application-local.yaml`（moozu.app、moozu.debug.app-pay-enabled）、`moozu-module-trade` BillService（PAY_WXPAY）、`moozu-module-clock`（previewByToken、CurrentClock 包房号）、隔离白名单 2 条、`scripts/e2e/app_e2e.py`、`.github/workflows/backend-ci.yml`、`frontend/miniapp/`、CLAUDE.md、PLAN.md、BUILD-ROADMAP.md
- Q 顾客端/技师端：`frontend/miniapp/`（新工程）、`.github/workflows/frontend-ci.yml`（frontend-miniapp 任务）、CLAUDE.md、PLAN.md、HANDOVER.md
- T10 会员：`backend/moozu-module-member/`（新模块）、`moozu-module-trade`（pom、RoomSessionDO/BillPaymentDO 新字段、RoomSessionMapper.updateMember、RoomSessionService 开台带会员/bindMember/并房带会员、RoomPricingService 会员入参、BillService 计价会员 + 储值归属/代付 + 到店统计、StoredValueService 充值范围校验、TradeController）、Flyway `postgresql/V2.7.0__moozu_member.sql`、`backend/pom.xml`、`yudao-server/pom.xml`、CI（-pl 加 moozu-module-member，端到端加 member_e2e）、`backend/scripts/e2e/member_e2e.py`、`CLAUDE.md`、`docs/PLAN.md`
- K1 点歌层：`backend/moozu-module-karaoke/`（新模块）、`backend/pom.xml`、`yudao-server/pom.xml`（及 .flattened-pom.xml）、`application-local.yaml`（moozu.karaoke）、Flyway `postgresql/V2.8.0__moozu_karaoke.sql`、`backend/scripts/e2e/karaoke_e2e.py`、`karaoke_player_box.py`、CI（-pl 加 moozu-module-karaoke、端到端加 karaoke_e2e）、`CLAUDE.md`、`docs/PLAN.md`
- 钟房（T11）：新模块 `backend/moozu-module-clock/`、Flyway `postgresql/V2.6.0__moozu_clock.sql`、`moozu-module-trade`（SessionCloseGuard 扩展点、BillMapper.lockIfOpen、BillService/SessionCancelService 调用守卫）、`backend/pom.xml`、`yudao-server/pom.xml`、CI（-pl、隔离测试列表、clock_e2e）、隔离白名单（ClockOrderService#confirmByToken）、`scripts/db/init-postgres.sql`、`scripts/e2e/start_offline_drill_server.sh`、`scripts/e2e/clock_e2e.py`、CLAUDE.md、PLAN.md
- T12 前端+地图：`moozu-module-store`（service/map、controller/admin/map、FloorMap*DO/Mapper、错误码、H2 建表、隔离交叉测试、FloorMapServiceTest、RoomStatusAndGridTest）、`moozu-module-trade`（TradeRoomActivityProvider、BillService.estimateDue）、Flyway `postgresql/V2.9.0`、`scripts/e2e/floor_map_e2e.py`、`frontend/admin/`、`.github/workflows/frontend-ci.yml`、CLAUDE.md、PLAN.md
- 配置/取消：`moozu-module-store`（service/config、BrandConfigDO/StoreConfigDO 及 Mapper、StoreConfigController、H2 建表、隔离交叉测试）、`moozu-module-trade`（TradeConfigKeys、SvSplitStrategy、cancel/SessionCancelService、SessionCancelAuditDO/Mapper、TradeController、ReconcileService）、`moozu-framework-rules`（minChargePolicy、共享用例）、`rules-poc/`、Flyway `postgresql/V2.5.0`、`yudao-server/pom.xml`（PG 驱动）、`scripts/e2e/config_cancel_e2e.py`、CI（rules-poc 任务只跑 Go）
- `backend/`：底座、Flyway 脚本（V1 基线、V2 门店）、moozu-framework-store、moozu-module-store、`scripts/e2e/`
- `backend/moozu-module-trade/`、Flyway V2.1.0、`backend/scripts/e2e/trade_concurrency_e2e.py`
- `rules-poc/`、`CLAUDE.md`、`docs/PLAN.md`、`.claude/`
- 芋道租户隔离修复：biz-tenant（TenantContextHolder、TenantWriteGuardInnerInterceptor、YudaoTenantAutoConfiguration）、security（TransmittableThreadLocalSecurityContextHolderStrategy）、infra 文件（FileController、FileServiceImpl、FileTenantPathUtils、FileMapper、上传 VO）、system（TenantController、OAuth2TokenServiceImpl、pom 加 protection），补丁清单见 `backend/UPSTREAM.md`
- T6：`backend/moozu-module-edge/`、Flyway V2.3.0、`moozu-module-trade`（TradeClock.callAt、TradeOrigin、origin 字段）、`application-local.yaml`（moozu.edge）、`backend/scripts/e2e/offline_drill_e2e.py`、`start_offline_drill_server.sh`、`gateway-poc/`
