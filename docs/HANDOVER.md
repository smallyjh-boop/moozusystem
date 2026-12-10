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
- S 全链路仿真（骨架，2026-12-10）：`backend/scripts/e2e/simulation_e2e.py`。2 品牌 × 2 店、每店 30–50 间房（K歌 + 足疗两层）、每店 8 名技师、每品牌 40 名会员（一半储值）；调试时钟 12:00 → 次日 02:00 按 15 分钟一档快进，各店并发开台 / 绑会员 / 加单 / 派钟上钟下钟 / 结账 / 现金与储值收款（含同键重放与并发重放）；结束后直接查库核对不变量（储值不为负且余额 = 流水、已结清账单 明细 = 应收 = 实收 = 收款、包房与技师时段不重叠、钟单入账一致、会员到店次数 = 结清单数）+ 每店对账 + 跨租户探测（接口 + 应用角色 RLS）。首跑 439 桌全部通过。
  - S2 第 3 批场景（2026-12-10）：扫码点单（员工代下单、同键重放、结账后令牌被拒）、呼叫接单完成；预订（指定包房 / 只订房型、现金 / 线上定金 + 回调重放）→ 到店转开台 / 爽约没收 / 取消；店员超阈值折扣无授权被拒 → 店长授权码通过、重用被拒；结账先次卡 / 券 / 积分抵扣（少量取消结账归还）→ 定金抵扣 → 储值 / 团购（重放、撤销）/ 企业挂账 / 模拟微信支付宝（回调重放、并发回调、掉单主动查询补单、付款码失败）/ 现金；少量已结账部分退款（同键并发、超退被拒）；19:00 交接班与打烊交班（差额说明 + 修正）；挂账月结对账单 + 部分还款；拨钟过营业日触发日报与 AI 日报（或手工重跑）。新增不变量：挂账额度 = 未还合计且 ≤ 额度、次卡剩余 = 初始 − 核销 + 归还 ≥ 0、券最多核销一次、积分余额 = 流水 ≥ 0、通道支付单最多入账一次且成功必有收款、团购券最多一条有效核销、退款 ≤ 原收款、日报营收 / 收款方式 / 钟数 / 会员单 / 授权计数与库一致、预订时段不重叠、授权码只用一次、交班汇总一致、通道对账单一致。独立实例 `start_simulation_server.sh`（48084、库 moozu_s、Redis 8）；2×2 约 80 秒、3×3 约 140 秒。发现 3 个后端问题（复现 `backend/scripts/e2e/sim_findings_repro.py`）：F1 已到店预订离店后时段不释放、F2 品牌默认子商户多店共用时门店对账单误报兄弟门店单据、F3 次卡按明细全名匹配而钟房明细名带工号；仿真里已绕开并计数。待补：通电核对（继电器）。
  - 子任务 Q（2026-12-10）：uni-app 顾客端 + 技师端 `frontend/miniapp`（未改后端）
    - 工程：uni-app vue3 `3.0.0-5030920261208003` + Vite 5.2.8 + TS（pnpm，`pnpm-workspace.yaml` 只放行 esbuild 构建脚本）；manifest H5 hash 路由；分包 `pages-customer/`、`pages-tech/`，入口 `pages/index/index` 解析扫码参数（包房码 tenant/store/room/code[/st/loc/lang]；加钟确认码 tenant/ext → 确认页）
    - 接口层 `src/api/request.ts`（uni.request，tenant-id / store-id / Bearer 头，CommonResult 解包，幂等键 newIdempotencyKey，Id = string | number 比较一律 String()）、`context.ts`（顾客 / 技师上下文存 uni 存储）、`customer.ts`、`tech.ts`；未上线接口在 `api/mock/customer.ts`，每个函数上方写了要的后端接口
    - （Q2 已替换为真实顾客令牌，以下为 Q 当时的做法）顾客令牌：后端没有，开发构建 `VITE_CUSTOMER_STAFF_BRIDGE=true`（`.env.development`）时扫码 URL 带 `st=员工令牌` 代调员工接口（房态、顾客版地图、定位码、点歌、会话账单、会员档案）；生产构建关闭，走演示数据。**上线前必须换成顾客令牌**
    - 已接真实接口：房态 `/store/room-status/list`（取包房与会话）、`/store/floor-map/published-list?audience=CUSTOMER`、`locator/resolve`、`/karaoke/room/capabilities|song/search|queue/*`（按能力显示按钮，3 秒轮询）、`/clock/customer/extension/confirm`（免登录）、`/trade/session/get`（账单）、`/member/get`（会话绑定会员时）、技师 `/system/tenant/get-id-by-name` + `/system/auth/login` + `/store/store/my-list` + `/clock/tech/my|performance|work-status|report-start|report-finish|request-extension`
    - 模拟：点单 / 呼叫 / 存取酒（L）、支付（M）、次卡 / 积分 / 券 / 储值余额（N）、未绑定会员时的会员档案
    - 地图用 view 绝对定位渲染（不依赖 canvas，小程序可用），我的包房高亮、找房高亮 + 文字指引、定位码"你在这里"带朝向；加钟确认码用 qrcode-generator 纯 JS 生成 GIF data URL（H5 内容是确认页链接；小程序 TODO 小程序码）
    - 多语言不用 vue-i18n（小程序禁 eval），`src/locale/index.ts` 自写 t() + money()；`scripts/check-i18n.mjs` 校验代码用到的键与三语结构一致
    - 验收：`pnpm install --frozen-lockfile && pnpm i18n:check && pnpm type-check && pnpm build:h5 && pnpm build:mp-weixin` 通过；冒烟 `smoke/smoke.cjs` 在 48088 / moozu_q / Redis 12（用 `start_platform_server.sh` 覆盖 PLATFORM_DB=moozu_q 启动）+ vite 48098 上 12 步全过；CI `frontend-ci.yml` 新增 `frontend-miniapp` 任务
  - 子任务 O（2026-12-10）：防飞单 + 报表 + AI 日报（`moozu-module-audit`，Flyway `postgresql/V3.5.0__moozu_audit_report.sql`，菜单 901300–901331，错误码 1_113）
    - 经理授权：交易新增扩展点 `trade/service/guard/SensitiveOperationGuard`（交易不依赖 audit）。`BillService.addItem / voidItem` 在持有账单行锁后调用 `beforeItemChange`（负数调整超 `audit.auth.discountFreeLimit` → DISCOUNT，抵掉整单 → FREE_BILL，零价商品 / 服务 → GIFT（`audit.auth.giftRequiresAuth`），冲销超 `audit.auth.voidFreeLimit` → VOID_ITEM；阈值默认 50 元）；`SessionCancelService.cancel`（误开台超时 / 有明细）和钟房 `ClockOrderService.cancel`（超时退钟）在需要越权时调用 `authorizeOverride`：操作人有原越权权限 → 本人授权；否则用请求头 `X-Moozu-Auth-Code`（授权码）/ `X-Moozu-Auth-Grant`（远程审批单号）；都没有 → 原错误码（保持原报错顺序，`hasCredential()`）。有 `audit:auth:grant` 的人自己做敏感明细操作 = 本人授权
    - 授权码 `moozu_audit_auth_grant`：8 位数字，库里只存 HMAC-SHA256(`moozu.audit.code-pepper`, 租户:门店:码) 摘要，明文只在生成时返回；绑定操作类型集合、金额上限、可选单据；默认 5 分钟（`audit.auth.codeTtlMinutes`）；使用 = 业务事务内条件更新 ACTIVE→USED（业务回滚则不消耗，并发只成功一个）；错码按用户计数（Redis，10 分钟 5 次锁定）。远程审批：店员 `/audit/auth/remote/request` → 经理 `/remote/pending`、`/remote/decide`（不能审自己的）→ 申请人本人带审批单号重试，只能用一次
    - 审计 `moozu_audit_sensitive_op`：放行与业务同事务；被拒用独立事务（REQUIRES_NEW）保留；网关离线重放 / 无登录用户不拦截记 UNVERIFIED
    - 账实核对 `AnomalyDetectionService`（`moozu_audit_anomaly`，去重键 = 类型 + 对象，重跑只刷新证据不改处理状态）：开台时长 vs 通电时长（只核对装了继电器的包房、已关台 / 已取消会话，复用 `DevicePowerService.checkSession`；会话前后仍通电 = 高、会话内未通电 = 中，阈值 `audit.recon.powerDiffMinutes`）；通电无会话（通电区间中不被任何占用段覆盖的时长 > `powerNoSessionMinutes`，> `powerNoSessionHighMinutes` 为高）；钟单未入账（已下钟但无明细 / 明细被冲销 / 金额不符，高）；有点歌无有效开台（会话已取消 / 不存在，或点歌在开台前 / 关台后超过 `songOutsideSessionMinutes`）。处理 `/audit/anomaly/handle`（CONFIRMED / DISMISSED / RESOLVED）
    - 营业日报：`moozu_report_store_daily`（每店每营业日一行）+ `moozu_report_store_daily_dim`（PAY_METHOD / CATEGORY / ROOM / TECHNICIAN / MEMBER_LEVEL / ANOMALY_TYPE）。口径见 `DailyReportCalculator`（纯函数）：营收 = 营业日内结清账单应收；品类按明细类型，冲销计入原品类，并入账单的明细计入目标账单；包房按主会话最后所在包房归属，利用率 = 营业日窗口内占用分钟 /（包房数 × 窗口分钟）；技师 = 已下钟钟单 + 提成存档；会员 = 结清账单的会话绑定会员。重跑：汇总行覆盖（generation + 1）、维度行整日物理删除重建，同一事务。查询只读汇总表
    - 日终 `DayEndService`：账实核对 → 日报 → AI 日报（`EntitlementApi.hasFeature("ai-report")`）→ 推送。`@Scheduled`（`moozu.audit.day-end-interval-ms`，默认 10 分钟）扫全部租户全部门店，营业日结束 + `report.daily.delayMinutes`（默认 60）后补生成还没有日报的营业日（最多 3 天）；手工 `/report/daily/day-end/run` 随时重跑
    - 多门店汇总 `/report/brand/summary`（品牌级，不带 store-id）：`StoreAccessChecker` 取可访问门店 → `StoreUtils.executeIgnore` 一次查询 `store_id IN (...)` → 结果再过滤一次；金额按币种分别合计（白名单已登记）
    - AI 日报 `moozu_report_ai_daily`：`AiReportGenerator`（`TemplateAiReportGenerator` 规则模板：亮点 / 异常 / 建议，数字全部取汇总表；`LlmAiReportGenerator` 预留，`moozu.audit.ai-generator=llm` 启用，没有 `LlmClient` 实现时回退模板，不调用外部）；推送 `ReportPushChannel`（本模块最小接口，`MockReportPushChannel` 记内存 + 日志），对象为门店 STORE_MANAGER 员工；正文不变时重跑不重复推送；控制器 `@RequireFeature("ai-report")`
    - 测试：单元（`AuditSensitiveOperationGuardTest` 判定与授权方式、`DailyReportCalculatorTest` 报表口径 / 账实规则 / 模板 / 营业日窗口 / 摘要）、H2 `AuthCodeOneTimeConcurrencyTest`（16 线程同一授权码只成功 1 个、业务回滚不消耗、远程审批 8 线程只成功 1 个、过期 / 类型 / 金额 / 门店 / 单据不符、错码锁定）、H2 交叉隔离 `AuditCrossTenantIsolationTest`（6 张表 CRUD + 全部手写 SQL，含物理删除只删本店、多门店查询只在本租户，已加进 CI 隔离测试列表）；隔离扫描、建表规范、ArchUnit 通过；交易 / 钟房原有单元测试通过
    - 端到端 `audit_report_e2e.py` 59 项（PG 16、库 moozu_o、48087、`start_audit_server.sh` 日终扫描 3 秒）连跑两次通过；同一实例回归 config_cancel 42、trade_concurrency 33、clock 72、member 74、karaoke 51、rule_pricing 18、store_isolation 15 全部通过。注意：芋道租户列表缓存 1 分钟，新开品牌最多约 2 分钟后才进入日终扫描（端到端最多等 180 秒）；CI 的 48080 实例用默认 10 分钟间隔，加进 CI 时需单独起实例或调小间隔
  - 子任务 M（2026-12-10）：收银补全 `moozu-module-pay`（Flyway `postgresql/V3.3.0__moozu_pay.sql`，11 张表全部开 RLS，菜单 901100–901170，错误码 1_111）
    - 支付通道：统一接口 `channel/MoozuPayChannelClient`（下单主扫 NATIVE / 被扫 MICROPAY、回调验签、主动查询、关单、退款 / 退款查询、分账 / 分账回退、对账单）；模拟实现 `MockPayChannelClient`（微信、支付宝各一个实例）+ 内存模拟平台 `MockPayPlatform`，`moozu.pay.mock-channels-enabled=true` 才加载（代码默认关，application-local 开）
    - 服务商模式：子商户配置 `moozu_pay_merchant`（品牌级，scope_store_id = 0 品牌默认 / > 0 门店专属，门店优先）；密钥 AES-256-GCM（`moozu.pay.secret-key`，附加认证数据 = 租户|通道|子商户号，挪用解不开），接口只返回末 4 位，改配置写审计；订单记下单时子商户号，回调 / 查询 / 退款都按它取凭据
    - 支付单 `moozu_pay_order`：PAYING→SUCCESS 条件更新只成功一次 → apply_status PENDING → `BillService.payExternal`（幂等键 `payorder:<单号>`）→ APPLIED。回调重复 / 乱序 / 先查询后回调都只入账一次；标记成功后崩溃停在 PENDING，任何一次回调 / 查询 / 补单重试入账。账单已不能入账（取消结账、现金已结清）→ 原路全额自动退款（退款单号 `AR<单号>` 幂等）→ REJECTED + 审计 AUTO_REFUND。下单时待付 − 支付中金额校验防超收
    - 回调 `POST /admin-api/pay/notify/{通道}/{租户}/{门店}`（@PermitAll + @TenantIgnore，进入后 TenantUtils.execute + StoreUtils.execute，已登记隔离白名单），每次写回调日志 `moozu_pay_notify_log`（只存原文摘要）
    - 调试接口 `/pay/debug/mock/pay-success|groupon/issue|groupon/redeem-external|statement`：仅 `moozu.debug.pay-mock-enabled=true` 加载、仅平台超管（租户 1 + super_admin）；pay-success 可选不送达回调（模拟掉单），返回已签名回调原文供重放
    - 团购：`MoozuGrouponClient`（券码校验、核销 requestId 幂等、撤销、日对账单）+ 模拟美团 / 抖音；核销 = 收款方式 GROUPON_MT / GROUPON_DY（幂等键 `groupon:<记录>`）；同一券码品牌内部分唯一索引（REDEEMING / REDEEMED）防并发重复核销；面值超过待付拒绝；账单无法入账立即撤销平台核销；撤销核销走退款流程（整张）
    - 退款 `moozu_pay_refund`（只追加）+ 可退余额 `moozu_pay_refundable`（每笔收款一行，条件累加 refunded ≤ paid 防并发超退，失败释放）。结账中的账单 = REVERSAL（交易新增 `BillService.reversePayment`：已收减回 + 追加同方式负数收款行，对账"支付合计 = 已收"仍成立）；已结账 = POST_SETTLE（账单不动）。现金直接记；储值按原消费流水本金 / 赠送比例退回账本（交易新增 `StoredValueService.refundInTransaction`，流水 REFUND）；微信 / 支付宝先回退分账再原路退（处理中由补单查询收尾）；团购整张撤销。整单退款按收款从新到旧分摊。必填原因、写审计 `moozu_pay_audit`（品牌级，只追加）
    - 交班 `moozu_pay_shift`：上班备用金（同一收银员同店只能一个当班，部分唯一索引）；汇总 = 时间窗内收款记录 creator = 收银员（`payExternal` 把经办人写进 creator，回调线程也能归属）+ 该收银员的成功退款，按方式（现金、储值、微信、支付宝、美团、抖音、挂账 CREDIT 扩展位，其余方式自动追加）；有差额必填说明 + 审计 CASH_DIFF；交班后店长修正 + 审计 CASH_ADJUST；营业日汇总 `/pay/shift/daily`（各班次、按方式合计、未交班收款、归属一致性、交易每日对账结果）
    - 对账：交易新增扩展点 `ReconcileCheck`，`ReconcileService.daily` 末尾调用；收银实现检查支付单已支付必须已入账且一致、团购已核销已入账、退款累计 = 可退余额记录、储值退款有 REFUND 流水、REVERSAL 有负数收款行。通道 / 平台对账单差异 `/pay/reconcile/statement`（PLATFORM_ONLY / LOCAL_ONLY / AMOUNT_MISMATCH，含退款、自动退款、撤销核销）
    - 打印：模板（品牌级 `moozu_pay_print_template`，`${变量}`、整行列表变量 `${items}/${payments}/${refunds}/${methods}`，未知变量拒绝，没有自定义用内置 SETTLE_BILL / RECEIPT / SHIFT），按 32 列半角宽度对齐（中日韩 2 列）；打印任务 `moozu_pay_print_job` 经 `DeviceUplinkService.sendEvent(printer.print)` 下发，监听 `DeviceUplinkEvent` 的 `printer.done` 完成；没有打印机只生成 PREVIEW；重打用同一消息 ID
    - 交易模块改动全部是新增：`PaymentMethodProvider`、`ReconcileCheck`、`BillService.payExternal / reversePayment / getPayment / getBill`、`BillMapper.subtractPaid`、`BillPaymentMapper.selectListByPaidAtBetween / selectListByBusinessDate`、`StoredValueService.refundInTransaction / getLedgerByIdempotencyKey`、`ReconcileService` 调用扩展检查（2 行）；已有方法未改
    - 测试：`MoozuPayUnitTest`（模板对齐、金额、储值退款拆分、密钥加密 AAD、模拟通道验签 / 幂等 / 分账后退款 / 团购撤销与对账单）、`MoozuPayConcurrencyTest`（H2 真实 Mapper：回调 + 重放 + 查询并发只入账一次、自动退款、被扫与额度、并发部分退款不超退、同幂等键只退一次、并发交班只一次、现金差额）、H2 `PayCrossStoreIsolationTest`（2 租户 × 2 门店，全部 Mapper 含手写 UPDATE；已加入 CI 隔离测试列表）；隔离扫描、建表规范、ArchUnit 通过
    - 端到端 `backend/scripts/e2e/pay_e2e.py` 87 项（`start_pay_server.sh`：48085、库 moozu_m、Redis 9；`PAY_E2E_DB=moozu_m` 时多一项用 psql 核对库里是密文）连跑两次通过；同实例回归 trade_concurrency 33、store_isolation 15、config_cancel 42、member 74、rule_pricing 18、clock 72 全过
  - 子任务 L（2026-12-10）：包房服务 + 预订 + 企业挂账 `moozu-module-service`（包 `cn.iocoder.yudao.module.roomsvc`，类名前缀 Svc / Wine / Reservation / Corp，@Resource 字段名带前缀）
    - Flyway 只写 PG `postgresql/V3.2.0__moozu_service.sql`：20 张表全部 RLS（品牌级：菜单分类 / 商品 / 规格、挂账单位 / 签单人 / 挂账记录 / 月结对账单 / 还款 / 核销明细；门店级：门店菜单设置、包房二维码、顾客令牌、点单 / 明细、出品单、呼叫、存酒 / 台账、预订 / 预订锁行），菜单 901000–901054，错误码 1_110
    - 扫码点单：包房二维码 = `v1.租户.门店.包房.版本.HMAC`（密钥 `moozu.service.qr-secret`，为空则不可用），轮换版本 +1 旧码失效；`/service/guest/scan`（免登录、带 tenant-id）包房已开台才签发 192 位会话令牌（只存 SHA-256，`service.guest.tokenTtlMinutes`），之后带 `Guest-Token` 头访问 menu / order / orders / call / calls（按摘要跨门店定位，已登记白名单；会话结账 / 进入结账即失效）；顾客端控制器 `@RequireFeature(self-service)`
    - 点单：门店可售菜单 = 品牌启用 ∩ 门店上架（门店只存差异，没记录 = 上架、品牌价），门店价优先，售罄拒绝；同一事务先插点单（幂等键唯一，顾客键加 `g:会话:` 前缀）→ 每行 `BillService.addItem(PRODUCT, 幂等键 svc:点单号:行号)`（账单头锁，与结账互斥）→ 按档口（BAR / KITCHEN / NONE）拆出品单；提交后调打印扩展点 `SvcTicketPrinter`（无实现时只进档口列表 `/service/ticket/list`）；员工代下单 `/service/order/place` 同一路径
    - 呼叫：WATER / BILL / WAITER / TECHNICIAN / OTHER；同会话同类型未完成只一条（部分唯一索引）；接单 / 完成 / 顾客撤回；超时（`service.call.timeoutMinutes` 默认 5）惰性打标记；房态叠加 CALL / CALL_TIMEOUT
    - 存取酒（门店级，存哪取哪）：按会员或手机号（全局账号，表里只有 account_id，接口返回脱敏号）；取酒条件原子扣减；过期（查询 / `/service/wine/process-expired` 收敛）→ 延期或处理（DISPOSED）；台账只追加（DEPOSIT / TAKE / EXTEND / EXPIRE / DISPOSE）
    - 预订：指定包房或只订房型；排他约束 `EXCLUDE USING gist (tenant, store, room, tsrange)` 仅 BOOKED / ARRIVED；建预订先锁门店预订锁行再做房型容量检查（重叠即占一间，保守）；`hold_until = 开始 + service.reservation.holdMinutes`（15），过后惰性释放为 NO_SHOW，按 `service.reservation.forfeitDepositOnNoShow`（默认 true）没收已收定金；房态 `service.reservation.soonMinutes`（60）内显示 RESERVATION_SOON，空闲包房基础状态变 RESERVED；到店：先 `RoomSessionService.open`（幂等键 rsv:预订编号）再条件更新 ARRIVED；定金：现金直接记已收 / 线上经 `DepositPaymentGateway`（本期 `MockDepositPaymentGateway` + 模拟回调 `/service/debug/mock-pay/callback`，仅 `moozu.debug.mock-payment-enabled=true` 加载，HMAC 签名密钥 `moozu.service.mock-pay-secret`）；结账时 `/service/reservation/deposit/apply` 以 `RSV_DEPOSIT` 方式收款（金额 = 定金，只能一次）
    - 企业挂账：`/service/corp/charge-bill`（门店级）→ `BillService.payExternal(CORPORATE_CREDIT)` → 收款事务内校验单位 / 币种 / 签单人 / 逾期（`service.corp.blockWhenOverdue`，仅品牌层）→ `used + 金额 <= 额度` 条件原子更新 → 挂账记录（按 payment_id 唯一）；月结 `/service/corp/statement/generate?period=yyyy-MM`（按营业日归月，重复生成只并入新挂账）；还款按挂账先后核销、释放额度（不能超还），对账单结清 SETTLED；额度不能调到低于已用
    - 改动其他模块（都是新增扩展点，原逻辑不变）：交易 `service/bill/ExternalPaymentMethod`（新接口）+ `BillService.payExternal`（原 `pay` 主体抽成私有 `doPay`，扩展在插入收款后、结清判断前回调）；门店 `service/map/RoomOverlayProvider`（新 SPI）+ `RoomStatusService` 叠加 CALL / CALL_TIMEOUT / RESERVATION_SOON；`application-local.yaml` 加 `moozu.debug.mock-payment-enabled`、`moozu.service.qr-secret / mock-pay-secret`（开发值）
    - 测试：`SvcRulesTest`（二维码签名验签、令牌、脱敏、出品单、排他约束翻译、模拟回调验签）、H2 `SvcCrossTenantIsolationTest`（11 张门店级表 CRUD + 全部手写 @Update + 跨门店查找仍在租户内 + 品牌级表 + 挂账额度 / 取酒并发），`RoomStatusAndGridTest` 加叠加标记用例；隔离扫描 / 建表规范 / ArchUnit 通过；CI 两条 -pl 加 moozu-module-service、隔离测试加 SvcCrossTenantIsolationTest、postgres-e2e 加 service_e2e（SERVICE_E2E_DB=moozu）
    - 端到端 `backend/scripts/e2e/service_e2e.py` 63 项在 PG 16（库 moozu_l、48084、Redis 8）连跑两次通过；同实例回归 trade_concurrency 33、clock 72、floor_map 56、config_cancel 42 通过（service_e2e 会把调试时钟拨一个多月，结束时复位）
  - 子任务 N（2026-12-10）：会员补全（次卡 / 积分 / 老系统导入）+ 营销自动化
    - 会员模块 `moozu-module-member` 新增（不依赖交易）：卡种 `moozu_member_card_type`（次数池 entries JSON：适用明细名称 + 次数，"*" 任意酒水 / 服务；有效天数；适用门店）、持卡 `moozu_member_card` + 次数池余额行 `moozu_member_card_balance`（条件原子扣减 remaining >= n）+ 只追加流水 `moozu_member_card_ledger`（PURCHASE / IMPORT / REDEEM / RELEASE / REFUND / EXPIRE，幂等键唯一）；积分账户 `moozu_member_points_account` + 批次 `moozu_member_points_lot`（按到期先后扣）+ 只追加流水 `moozu_member_points_ledger`（同一会员先锁会员行串行化，再条件扣余额）；导入批次 `moozu_member_import_batch` + 导入行 `moozu_member_import_row`（手机号只存 AES-GCM 密文 + 盲索引 + 脱敏值，完成 / 作废后清除密文）。接口 `/member/card-type/*`、`/member/card/list|get|ledger`、`/member/points/summary|ledger|adjust`、`/member/import/precheck|precheck-file|confirm|run|retry-failed|cancel|get|rows|list`。扩展点 `MemberOpeningBalanceWriter`（交易模块实现：写储值 OPENING 期初流水）
    - 配置项：`member.points.ruleId`（STRING，空为不送积分）、`member.points.expiryPolicy`（NONE / ROLLING_DAYS / ANNUAL）、`member.points.expiryDays`（365）、`member.points.cashPerPoint`（1 积分抵几分，默认 1）、`member.points.maxRedeemBps`（抵现上限占应收万分比，默认 5000）；`marketing.freq.windowDays`（7）、`marketing.freq.maxTouches`（3，0 不限）、`marketing.attributionDays`（7）、`marketing.coupon.maxPerBill`（1，品牌 / 门店）
    - 规则引擎 `moozu-framework-rules` 加 kind = POINTS（`PricingEngine.points`，变量 amount / svAmount / cashAmount / memberLevel / coefficientBps（levelTable，未列出 10000）/ birthdayMonth，表达式 points ≥ 0）。**只有 Java 实现**（积分在云端结账后算，Go 网关不需要），没进共享用例，单测 `PointsRuleTest`
    - 交易模块只加扩展点 / 新类：`BillPaidListener`（账单刚 PAID 时同一事务回调，事件含会员、应收、储值支付额）、`BillBenefitService` + `BillBenefitHandler` + `BillBenefitMapper`（结账中且未收款时写 CARD / COUPON / POINTS 负数明细：先条件更新账单头占号加锁 → 锁内算抵扣额 → 应收条件扣减 → 写明细 → 回调扣权益，同一事务；抵到 0 自动结清；撤销 = 冲销行 + 应收加回 + 归还）、`BillService.completeIfFullyPaidInTransaction`、`StoredValueService.creditInTransaction / getLedger`（OPENING、REFUND 入账）、`TradeMemberOpeningBalanceWriter`。改了已有方法两处：`BillService.cancelSettle` 冲销循环同时冲销权益明细并调用归还；`recordMemberVisit` 末尾调用 `BillPaidListener`
    - 新模块 `moozu-module-marketing`（依赖交易、会员、平台）：
      - 权益结算 `/member/benefit/*`（门店级）：售卡（`CardSalePaymentProvider` 扩展点：CASH 登记、STORED_VALUE 同事务扣储值；M 的支付通道接入后加实现）、退卡（次数清零与核销互斥 + 现金登记 / 退回储值本金）、结账核销次卡（抵扣一条酒水 / 服务明细，次数 = 数量，同一明细只能抵一次）、核销券、积分抵现、撤销、积分兑券 / 兑礼品、`options`（本单可用权益）。归还实现 `CardBenefitHandler / CouponBenefitHandler / PointsBenefitHandler`
      - 积分获得 `MemberPointsEarnListener`（BillPaidListener，幂等键 earn:bill:<账单>，流水记规则编号 / 版本 / 输入；规则缺失或计算失败只记日志不阻断结账）
      - 营销 `/marketing/*`（`@RequireFeature("marketing")`）：券模板（立减 / 折扣万分比 + 封顶、门槛、有效天数、适用门店、总量条件原子累加、每人限领在模板行锁内校验、可领取、积分兑换价）、发券 / 领券 / 作废、人群（标签任一、等级、到店次数、最近 N 天到店、N 天未到店、生日月、累计消费、开卡门店；预览前 20 人脱敏，MVP 上限 5000 人）、活动（COUPON_PUSH ONCE / DAILY、BIRTHDAY 每人每年一次、DORMANT 每段沉睡一次、RECHARGE_BONUS 档位送赠送金 / 券），执行批次 `moozu_mkt_campaign_run` 幂等 + 触达 `moozu_mkt_touch` 按（活动, 会员, 去重周期）唯一，中断重跑补齐；退订 `moozu_mkt_unsubscribe`（某通道或 ALL）与频控只拦消息不拦券；触达通道接口 `TouchChannel` + `MockTouchChannel`（默认开启 `moozu.marketing.mock-channel.enabled`，内存记录最近 2000 条，`/marketing/mock-channel/messages` 查看；内容含 `#mock-fail#` 模拟失败）；短信成功按条计 `EntitlementApi.consume(SMS)`；效果归因 `MktAttributionListener`（窗口内最近一次未转化触达记到店 + 带来消费）、统计 `/marketing/campaign/stats`；充值送 `/marketing/recharge`（储值充值、送券、记录同一事务，幂等）
      - 定时任务 `marketingDailyJob`（JobHandler + @TenantJob，建议每小时，幂等）：券过期、积分过期、次卡过期、到期活动；手动 `POST /marketing/job/run`（当前品牌）。时间用交易时钟 `TradeClock`（调试时钟可拨），品牌"今天"按第一家门店时区 + 营业日切换点（`MarketingTime`）
    - Flyway 只写 PG：`V3.4.0__moozu_member_benefit.sql`（9 表 + 菜单 901200–901211，挂在会员目录 900400 下）、`V3.4.1__moozu_marketing.sql`（8 表 + 菜单 901220–901270，"营销"目录）；全部开 RLS
    - 错误码：会员补全 `MemberBenefitErrorCodes` 1-112-000-000 ~ 1-112-049-999；营销 / 权益结算 `MarketingErrorCodes` 1-112-050-000 起
    - 测试：`PointsRuleTest`（规则）、`MemberImportCsvTest`（CSV / 金额）、H2 `MemberBenefitCrossTenantTest`（卡 / 积分 / 导入跨品牌隔离含手写条件更新；12 线程并发核销 5 次卡恰好 5 次；10 线程并发用积分恰好 6 次；归还 / 退卡 / 过期；导入预检 → 分批 → 储值故障行整体回滚标 FAILED → 重试 → 完成清密文）、H2 `MarketingCrossTenantTest`（10 线程并发发券总量 3 恰好 3 张、限领 1 并发恰好 1 张且失败的回滚配额；同一张券两单并发核销只成功一次、只归还给核销它的账单；触达 / 退订 / 活动 / 充值送跨品牌隔离）、`MarketingRulesTest`、`MemberCardSaleRulesTest`；隔离扫描 / 建表规范 / ArchUnit 通过（CI 已加两个 H2 测试和 marketing 模块）
    - 端到端 `backend/scripts/e2e/marketing_e2e.py` 74 项（`start_marketing_server.sh`：48086 / moozu_n / Redis 10）连跑两次通过；同一实例上 trade_concurrency 33、member 74、rule_pricing 18、config_cancel 42、store_isolation 15、store_migration 24、clock 72（`CLOCK_E2E_DB=moozu_n`）回归通过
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
  - 子任务 Q3（2026-12-10）：收尾整合——顾客令牌统一、小程序付款并入收银通道、订阅消息并入营销触达、前端接真实接口（Flyway `V3.6.1__moozu_app_unify.sql`，只改注释与菜单）
    - **顾客令牌统一**：唯一顾客会话令牌 = app 模块的 room-token（扫小程序码短码换取）。交易模块新增最小接口 `trade/api/CustomerRoomTokenApi`（`resolve(roomToken)` → 租户 / 门店 / 会话 / 包房 / 会员），`MiniTokenService` 实现；包房服务 `SvcGuestService.withGuest` 改用它（`ObjectProvider`，缺实现一律拒绝），`/admin-api/service/guest/*` 改收请求头 `room-token`（不带令牌仍是 1_110_001_002；无效 / 换租户是 app 的 1_114_000_001）。L 原来的包房签名二维码（`/service/guest/scan`、`/service/qr/get|rotate`、`Guest-Token`、`moozu.service.qr-secret`）删除，"轮换即失效"并入 `POST /admin-api/app/scene/room/rotate`（吊销本包房全部旧包房码 + 让扫旧码拿到的顾客令牌立即失效 + 出新码）
    - **小程序付款走收银通道**：`MoozuPayOrderService.createJsapi`（支付方式 JSAPI，与主扫 / 被扫同一张 `moozu_pay_order`，幂等键 `c<令牌>:<前端键>`），通道接口加默认方法 `MoozuPayChannelClient.createJsapi`（模拟微信通道已实现，返回 wx.requestPayment 参数，`mock=true`）；回调 / 查询补单 / 入账（`payExternal` 方法 WECHAT，幂等键 `payorder:<单号>`）/ 交班 / 退款 / 对账全由收银模块处理；同一账单被现金先结清时走 M 已有的"无法入账原路自动退款"（REJECTED + `AR…` 退款单）。金额 = 应收 − 已付 − 支付中。微信支付 v3 签名 / 验签 / 解密工具移到 `pay/channel/wechat/WechatPayV3Support`（单测 `WechatPayV3SupportTest`），**真实微信通道客户端尚未实现**（M 的 TODO，接入时实现 `MoozuPayChannelClient` 并用该工具类）。调试 `/app-api/wx-pay/mock/notify` 改为模拟平台标记已付 → 签名回调 → 同一回调入口（要求 `moozu.pay.mock-channels-enabled`）。删除：app 的 `MiniPayGateway / MockMiniPayGateway / WechatPayV3Gateway / MiniPayOrderDO / Mapper`、app 回调 `/app-api/wx-pay/notify/{租户}`（及其隔离白名单）、`/admin-api/app/pay/list`（菜单 901420 下线）、`moozu.app.wechat.pay.*` 配置、交易 `BillService.PAY_WXPAY` 特例（无他处使用）
    - **订阅消息走营销触达通道**：`MiniMessageService` 仍管额度与业务幂等，发送交给 `TouchChannel` 的 MINI_APP 通道（内容 JSON `{templateId,page,data}`）；新增 `WxSubscribeTouchChannel`（`moozu.app.wechat.mode=REAL` 时加载、排在模拟通道前，也接 N 营销活动的纯文本，用配置模板 `MARKETING_NOTICE` 的 `thing1`）；本地走营销模拟通道（`/marketing/mock-channel/messages` 可见）。模板 ID 全部在 `moozu.app.wechat.templates`
    - **顾客侧新接口**（`CustomerBenefitController`）：`GET /app-api/customer/member/assets`（member-token；带 room-token 时含本店币种储值）储值 / 次卡 / 积分 / 券；`GET /customer/wine/list`（本店本人存酒，会员编号必填，防止查出全店）；`POST /customer/room/bind-member`（开台中把自己绑到会话；已绑他人拒绝 1_114_000_008）；`POST /customer/bill/redeem-coupon`（结账中、登录会员须是本单会员，否则 1_114_000_007；调 N 的 `MemberBenefitCheckoutService.redeemCoupon`）。app 模块新依赖 pay / marketing / service（它们都不依赖 app）
    - **前端**：点单 / 呼叫（含撤回、我的呼叫）接 L 真实接口；存酒列表接 app，取酒 = 呼叫服务员（OTHER + 备注）；会员中心接真实资产 + "绑定到本次消费"；账单页可用券；支付按收银支付单状态（SUCCESS + APPLIED 成功，REJECTED 提示已原路退款）；删除 `src/api/mock/`；错误码文案补齐
    - **废弃表（保留待删，代码不再读写，已在 V3.6.1 加表注释、在 `schema-conventions.txt` 登记）**：`moozu_app_pay_order`、`moozu_svc_room_qr`、`moozu_svc_guest_token`。确认线上无数据后用新脚本删除
    - 验收（48088 / moozu_q / Redis 12）：`app_e2e.py` 59 项（含用券、JSAPI 支付单、并发模拟付款只入账一次、现金先结清后自动退款）、`service_e2e.py` 63 项（改为小程序码 + room-token，含换码即失效）、`pay_e2e.py` 87 项、`marketing_e2e.py` 74 项；单元 / 隔离：app（含新 `WxSubscribeTouchChannelTest`、换码只吊销本店的交叉测试）、pay（含 `WechatPayV3SupportTest`）、service、trade、clock 通过，隔离扫描 / 建表规范 / ArchUnit 通过；`MarketingCrossTenantTest.concurrentIssueRespectsQuotaAndPerMemberLimit` 偶发失败一次（N 的并发发券测试，未改该模块，单独重跑 3 次均通过，疑似测试本身不稳）；前端 build:h5、build:mp-weixin、type-check、i18n:check 通过，冒烟 15 步（扫码 → 会员登录 + 绑定 → 点单 → 呼叫 → 地图 → 点歌 → 加钟 → 报钟结束 → 发券 / 用券 → 小程序支付 JSAPI → 结清）
    - 上线微信资料清单（Q2 第 6、7、9 条）相应调整：商户号 / 证书 / APIv3 密钥配到收银模块的子商户（`/admin-api/pay/merchant/save`，密钥加密存库），回调地址为收银的 `/admin-api/pay/notify/WECHAT/{租户}/{门店}`（`moozu.pay.notify-base-url`），不再有 `moozu.app.wechat.pay.*`；订阅消息模板再加一个"营销通知"（`MARKETING_NOTICE`）
  - 子任务 A1（2026-12-10）：管理后台页面第一部分（门店基础 / 钟房 / 会员 / 营销，只调已有接口，后端 Java 不改）
    - 页面放在菜单已有的 component 路径（`frontend/admin/src/views/{store,clock,member,marketing}/*/index.vue`）：门店基础 `store/legalEntity`、`store/store`（开店向导：基本信息 → 每层房型 × 数量 / 客位 → 确认预览房号）、`store/room`（楼层 / 包房（批量新增、批量启停用）/ 客位 三个页签）、`store/staff`（岗位分配、可直接新建后台账号）、`store/config`（默认值 / 品牌值 / 门店值 / 生效值与来源，按层级修改或删除覆盖）；钟房 `clock/item`、`clock/technician`（技能、等级取 clock.technician.levels、可同时分配到本店为技师）、`clock/board`（看板 5 秒轮询 + 本地每秒倒计时、签到 / 休息 / 下班，钟单页签：派钟（轮钟 / 点钟）、上钟、下钟、退钟（填原因）、加钟（显示一次性令牌）、钟单详情含加钟与审计）、`clock/audit`、`clock/commission`（提成存档 + 技师业绩）；会员 `member/member`（筛选、开卡、详情：查看明文必须填原因、改资料、标签、分店统计；标签页签）、`member/level`、`member/cardType`、`member/card`（售卡现金 / 储值、退卡、次数流水）、`member/points`（汇总、流水、调整）、`member/import`（上传或粘贴 CSV → 预检报告 → 确认 → 分批执行进度 → 结果 / 失败行重试 / 历史批次）、`member/piiAudit`；营销 `marketing/coupon`（券模板、发券 / 代领、按会员看券并作废）、`marketing/segment`（条件编辑 + 预览人数与样本）、`marketing/campaign`（人群发券 / 生日 / 沉睡 / 充值送档位，启用 / 暂停 / 结束 / 立即执行、执行每日任务、充值送充值）、`marketing/touch`（按活动 / 会员的触达记录、退订、模拟通道发件箱）、`marketing/stats`
    - 接口封装 `src/api/moozu/{storeBase,clock,member,marketing}.ts`；共用 `src/views/moozu/adminHelpers.ts`（时间 / LocalDate 格式化、门店营业日、`runSafe` 吞掉已弹窗的接口错误、`money` 元转分）、会员选择 `src/views/member/components/MemberPicker.vue`、新建账号 `src/views/store/components/QuickUserDialog.vue`；写接口幂等键沿用 `IdempotentAction`（派钟、加钟、售卡、退卡、积分调整、发券、充值）
    - Flyway `V3.7.0__moozu_admin_menu_a1.sql`：会员等级菜单 900405 的 component_name 与芋道 V1 会员模块菜单 412 重名（都叫 MemberLevel），路由名冲突导致 /moozu-member/level 404，改为 MoozuMemberLevel。没有新增菜单（楼层 / 客位、标签、钟单都做成所在页面的页签）
    - 验收：`pnpm build` 通过；`pnpm ts:check` 本次新文件无报错（上游原有 1805 条）；冒烟 `frontend/admin/smoke/admin-a1-smoke.cjs` 21 步全部通过、控制台无错误（48085 / moozu_a1 / Redis 9，vite 48197）
    - 冒烟起法：后端用 `start_platform_server.sh`（PLATFORM_PORT=48085 PLATFORM_DB=moozu_a1 PLATFORM_REDIS_DB=9）；前端 `MOOZU_PROXY_TARGET=http://localhost:48085 pnpm exec vite --mode env.local --port 48197 --strictPort`，`NODE_PATH=/opt/node22/lib/node_modules FRONT_URL=http://localhost:48197 node smoke/admin-a1-smoke.cjs`
    - **`frontend/admin/.env` 被 .gitignore 忽略、仓库里没有**（UPSTREAM.md 记的"改了 .env"实际没提交）：新克隆的 dev 模式没有租户开关（登录页无租户输入框）、API 加密默认等。本地冒烟需自建 .env（VITE_APP_TENANT_ENABLE=true、VITE_APP_CAPTCHA_ENABLE=false、VITE_APP_API_ENCRYPT_ENABLE=false 等，见 HANDOVER 本条），是否改为提交一个不含密钥的 .env 待主线决定
    - 需要后端补的接口：楼层新增 / 修改 / 删除（现在只有 floor-list，加层只能靠开店向导）；客位列表 / 增删改（`RoomService.updateRoom` 忽略 seatCount，客位只在新增包房时生成）；门店列表（品牌全部门店，现在只有 my-list）；经营主体删除 / 停用；包房批量新增接口（前端逐间调 create）；钟单按营业日 / 门店列表（现在只能按会话查）；券记录按模板 / 全品牌分页（现在只能按会员查）；会员分页按昵称模糊查
- 全量验收（2026-12-10，主线 dab0310）：全部单元测试；端到端 store_isolation 15 / trade_concurrency 33 / store_migration 24 / rule_pricing 18 / config_cancel 42 / member 74 / karaoke 51 / clock 72 / floor_map 56 / pay 87 / service 63 / marketing 74 / app 59 / platform 73 / device 72 / audit 59；全链路仿真（start_simulation_server.sh，48084 / moozu_s）种子 1、7、20261210 各 84 项、3×3 种子 99 共 136 项，全部通过；小程序 h5 / mp-weixin / type-check / i18n:check 通过。待产品确认规则汇总见 docs/PRODUCT-DECISIONS.md
- 进行中：
  - T5：实时与设备原型（`realtime-poc/`，子代理压测中，未提交）
  - T1e：PostgreSQL 评估（子代理，报告写到 `docs/eval-postgresql.md`）
- 下一步：
  1. MVP 第一批已全部合入（会员 T10、点歌层 K1、钟房 T11、管理后台前端 + 楼层地图 T12）；第 2 批平台运营、网关/设备通道进行中；钟房小程序确认加钟页已由 Q 完成（H5）
  2. 业务侧：申请全民K歌开放平台测试账号（对接资料清单见 `QmkgIotProvider` 类注释）；KaraFun / 视易K米 资料；走访 2–3 家融合店签种子门店意向
  2. T6 遗留：4G 下单改排队转发、一机一证、两级租约、epoch 校验进事务（`gateway-poc/README.md` 第 6 节）

## 已知问题 / 坑
- 收银（M）：
  - 本地跑：`PAY_WORK_DIR=<目录> backend/scripts/e2e/start_pay_server.sh`（48085 / moozu_m / Redis 9），`BASE_URL=http://127.0.0.1:48085 python3 -I backend/scripts/e2e/pay_e2e.py`；需要 `moozu.pay.secret-key`（application-local 有开发值，环境变量 MOOZU_PAY_SECRET_KEY），为空则不能保存 / 使用商户密钥
  - 模拟平台状态在内存：重启后之前的模拟订单 / 券码没了（查询返回 NOT_FOUND，本地单保持支付中）；多节点下调试接口与通道不在同一进程会对不上，只用于单机演练
  - 芋道 `DefaultController` 仍把 `/admin-api/pay/**` 映射到"支付模块已禁用"，具体路径优先匹配所以不影响；未改芋道代码
  - 补单目前靠收银台调用 `/pay/order/sync`、`/pay/order/sync-pending`（含退款、团购），还没有定时任务（芋道定时任务要登记；跨租户扫描需走平台数据源）
  - 收款方式编码不超过 16 字符（moozu_bill_payment.method），挂账模块登记 `CREDIT` 时交班汇总自动带上
  - 结账中有支付中的通道单时，取消结账不拦（交易模块没有这个守卫）；顾客随后付款会走"无法入账自动退款"
  - `/admin-api/pay/` 不在门店租约守卫（edge 只守 `/admin-api/trade/`）；平台代登录守卫已拒绝 `/admin-api/pay/` 的写
  - 资金类接口未标 `@FundOperation`（在平台模块，收银不依赖平台模块）；代登录守卫按路径已覆盖
- `@Resource` 注入 `ObjectProvider<X>` 时同样先按字段名找 bean：字段名若恰好是某个 bean 的名字（如 `mockTouchChannel`）会报类型不匹配启动失败；ObjectProvider 字段统一用 `xxxProvider` 命名
- 隔离扫描器把任何 `.apply(...)` 调用当成 Wrapper SQL 片段检查字符串拼接：业务方法别叫 `apply`（交易扩展点因此叫 `BillBenefitService.applyBenefit`）
- 会员补全 / 营销 H2 建表：`moozu-module-member/src/test/resources/sql/create_tables.sql` 末尾跟 V3.4.0 同步；`moozu-module-marketing` 的建表是"会员整份 + V3.4.1"的拷贝，改会员表时两处都要改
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
- 前端菜单来自后端：V1 基线里商城、ERP、AI 等菜单在前端已无页面，控制台会提示"未找到视图组件"；门店 / 钟房 / 会员 / 营销菜单的页面已由 A1 补齐（技师端 `clock/tech` 除外）
- 前端路由名取菜单 component_name：与 V1 基线菜单重名会互相覆盖（A1 遇到 MemberLevel），新菜单的 component_name 加 Moozu 前缀
- 子代理共用同一个 scratchpad 目录：并行任务的临时文件、jar 副本要用独占前缀，否则会互相覆盖（本次就被覆盖过一次 srv/t6-cloud.jar）
- H2 测试建表里地图 JSON 列用 text（H2 没有 jsonb），部分唯一索引省略
- P 平台模块注意：@Resource 按字段名先匹配 bean，平台模块字段曾因 `billMapper` 撞上交易模块 BillMapper 启动失败，已改名 platformBillMapper / platformClock / platformProperties；以后新模块注意字段名
- 代登录签发令牌要包 `DataPermissionUtils.executeIgnore`：芋道签发时读被代登录账号，会套用平台客服在品牌租户里的数据权限（查不到）
- 芋道自带"切换租户"（system:tenant:visit）可绕开代登录审批，品牌套餐不要给这个权限，平台侧应收紧（未改）

- 包房服务（L）：
  - 本地跑：`DRILL_PORT=48084 DRILL_DB=moozu_l DRILL_REDIS_DB=8 start_offline_drill_server.sh`，`BASE_URL=http://127.0.0.1:48084 SERVICE_E2E_DB=moozu_l python3 -I backend/scripts/e2e/service_e2e.py`
  - `moozu_bill_payment.method` 是 varchar(16)：扩展收款方式编码不能超过 16 个字符（所以定金抵扣叫 RSV_DEPOSIT）
  - `/admin-api/service/` 不在门店租约守卫范围（守卫只管 `/admin-api/trade/` 的 POST），点单 / 挂账 / 定金抵扣经 BillService 写账，网关持有租约时云端仍可写；离线方案定了再纳入（同钟房）
  - 预订超时释放、呼叫超时、存酒过期都是惰性收敛（房态轮询、列表查询、建预订时执行条件更新），没有定时任务；没人打开房态 / 列表时状态会滞后，但任何读到它的地方都会先收敛
  - 顾客端幂等键服务端加 `g:会话编号:` 前缀（别的包房撞不到也猜不到）；员工端不能用 `g:` 前缀
  - 预订"预订将至"只对指定了包房的预订生效（只订房型的不知道是哪间）
  - 待产品确认：①门店菜单默认"没设置 = 上架"（新品牌商品自动在所有门店上架）；②房型容量按"时段重叠即占一间"保守计算；③爽约默认没收定金、取消默认退定金；④定金抵扣必须整额（不支持部分抵扣 / 差额退款）；⑤挂账逾期暂停按"有过了到期日未结清的对账单"判断，到期日 = 月末 + 账期天数；⑥还款按挂账先后核销（不支持指定核销某张对账单）；⑦存酒到期日含当天，过期后可延期；⑧呼叫超时只打标记不升级通知；⑨爽约次数按门店统计

## 重要决定（以及原因）
- 收银（M）：通道收款"标记成功"与"入账"分两步、都幂等，而不是放在一个事务里：`BillService.payExternal` 撞幂等键要重读，在外层事务里 PG 事务已中止无法重读；分两步后崩溃也只会停在 PENDING，由任何一次回调 / 查询重试
- 收银（M）：退款不改原收款行。结账中退款用"负数收款行 + 已收减回"（交易对账公式不变，顾客可改用别的方式付）；已结账退款账单不动，退款单本身是冲销记录，可退额度靠 `moozu_pay_refundable` 条件累加。待产品确认：已结账退款是否要同时追加账单冲销明细 / 调整营业额口径
- 收银（M）：交班归属用收款记录的 creator（经办人），不新增交易表列；通道回调入账时由 `payExternal` 写入下单收银员
- 收银（M）：回调地址带租户 / 门店（`/pay/notify/{通道}/{租户}/{门店}`），不用跨租户 / 跨门店按单号查订单（不需要 executeIgnore）
- 会员权益在账单上统一成"结账中、未收款时追加负数明细"（CARD / COUPON / POINTS）：沿用账单只追加 + 对账（明细 = 应收 = 收款）不变；在账单头行锁内计算抵扣额并与扣次数 / 核销券 / 扣积分同一事务，取消结账统一冲销归还，避免"券已核销但账单没折扣"之类的不一致。代价是开始结账后才能用权益（消费中不能先抵）
- 次卡按"明细名称"匹配适用项目：账单明细没有商品编码（钟房写 SERVICE 也只有名称），先按名称（"*" 为任意酒水 / 服务）；商品 / 服务项目有统一编码后改为按编码
- 积分获得放在结账同一事务（BillPaidListener），与到店统计一致：账单 PAID 只发生一次 + 幂等键 earn:bill:<账单> + 唯一索引三层幂等；规则计算失败只记日志不阻断收款
- 营销模块依赖交易、会员、平台，交易只暴露扩展点（BillPaidListener、BillBenefitService / BillBenefitHandler），会员模块仍不依赖交易（导入期初经 MemberOpeningBalanceWriter）
- 频控与退订只拦消息不拦券（券照发到会员账户）；导入时本品牌已有的会员一律跳过不合并余额（防止重复入账），待产品确认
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
- 防飞单授权走交易扩展点 `SensitiveOperationGuard` 而不是改交易接口参数：交易只上报"发生了什么"，判定、授权、审计全在 audit 模块；授权凭证放请求头，前端 / 网关不必改各业务请求体；授权码与业务同一事务消费（业务失败不浪费授权码，并发只成功一个）
- 报表只读汇总表（日终生成、幂等重跑），不实时扫交易大表；AI 日报的数字只能来自汇总表，生成器只拼文字（为以后接大模型留"不许改数字"的边界）

## 本次改动的文件
- Q3 收尾整合：`moozu-module-trade`（新增 `api/CustomerRoomTokenApi`；BillService 去掉 PAY_WXPAY）、`moozu-module-service`（SvcGuestService / SvcGuestController / SvcGuestFacade / SvcStoreController / SvcContext / SvcConfigKeys / SvcErrorCodes，删 SvcRoomQr*、SvcGuestToken*，测试）、`moozu-module-pay`（JSAPI：MoozuChannelModels、MoozuPayChannelClient、MockPayChannelClient、MoozuPayOrderService；新 `channel/wechat/WechatPayV3Support` + 测试）、`moozu-module-app`（pom 加 pay / marketing / service；MiniPayService、CustomerPay*Controller、MiniMessageService、MiniSceneService.rotateRoomScene、新 CustomerBenefitService / Controller、WxSubscribeTouchChannel + 测试；删支付网关与支付单）、Flyway `V3.6.1__moozu_app_unify.sql`、`application-local.yaml`、`isolation-allowlist.txt`、`schema-conventions.txt`、`scripts/e2e/app_e2e.py`、`service_e2e.py`、`.github/workflows/backend-ci.yml`（隔离测试列表修正）、`frontend/miniapp/`（api、service / member / bill / home 页、locale、errors、smoke，删 `src/api/mock/`）、CLAUDE.md、PLAN.md、BUILD-ROADMAP.md
- Q2 微信小程序 + 顾客 app-api：`backend/moozu-module-app/`（新模块）、`backend/pom.xml`、`yudao-server/pom.xml`、Flyway `postgresql/V3.6.0__moozu_app.sql`、`application-local.yaml`（moozu.app、moozu.debug.app-pay-enabled）、`moozu-module-trade` BillService（PAY_WXPAY）、`moozu-module-clock`（previewByToken、CurrentClock 包房号）、隔离白名单 2 条、`scripts/e2e/app_e2e.py`、`.github/workflows/backend-ci.yml`、`frontend/miniapp/`、CLAUDE.md、PLAN.md、BUILD-ROADMAP.md
- Q 顾客端/技师端：`frontend/miniapp/`（新工程）、`.github/workflows/frontend-ci.yml`（frontend-miniapp 任务）、CLAUDE.md、PLAN.md、HANDOVER.md
- M 收银：新模块 `backend/moozu-module-pay/`；Flyway `postgresql/V3.3.0__moozu_pay.sql`；`moozu-module-trade`（新增 `PaymentMethodProvider`、`ReconcileCheck`，BillService / BillMapper / BillPaymentMapper / StoredValueService / ReconcileService 只加方法或扩展点调用）；`backend/pom.xml`、`yudao-server/pom.xml`、`application-local.yaml`（moozu.pay.*、moozu.debug.pay-mock-enabled）；隔离白名单（MoozuPayNotifyController#notify）；CI（-pl、PayCrossStoreIsolationTest、pay_e2e）；`scripts/e2e/pay_e2e.py`、`start_pay_server.sh`；CLAUDE.md、PLAN.md
- L 包房服务：新模块 `backend/moozu-module-service/`、Flyway `postgresql/V3.2.0__moozu_service.sql`、`moozu-module-trade`（ExternalPaymentMethod、BillService.payExternal）、`moozu-module-store`（RoomOverlayProvider、RoomStatusService、RoomStatusAndGridTest）、`backend/pom.xml`、`yudao-server/pom.xml`、`application-local.yaml`、隔离白名单（SvcGuestService#withGuest、ReservationService#onDepositPaid）、CI、`scripts/e2e/service_e2e.py`、CLAUDE.md、PLAN.md
- 子任务 N：新模块 `backend/moozu-module-marketing/`；`moozu-module-member`（次卡 / 积分 / 导入的 DO、Mapper、Service、`BrandMemberBenefitController`、`MemberBenefitErrorCodes`、`MemberBenefitConfigKeys`、`api/MemberOpeningBalanceWriter`、H2 建表与测试）；`moozu-module-trade`（`BillPaidListener`、`BillBenefitService`、`BillBenefitHandler`、`BillBenefitMapper`、`BillService` 两处、`StoredValueService.creditInTransaction / getLedger`、`TradeMemberOpeningBalanceWriter`）；`moozu-framework-rules`（POINTS：CelSandbox / RuleBook / PricingEngine + `PointsRuleTest`）；Flyway `postgresql/V3.4.0__moozu_member_benefit.sql`、`V3.4.1__moozu_marketing.sql`；`backend/pom.xml`、`yudao-server/pom.xml`；CI；`scripts/e2e/marketing_e2e.py`、`start_marketing_server.sh`；`CLAUDE.md`、`docs/PLAN.md`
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
- 子任务 O：新模块 `backend/moozu-module-audit/`、Flyway `postgresql/V3.5.0__moozu_audit_report.sql`、`moozu-module-trade`（新增 `service/guard/SensitiveOperationGuard`；`BillService.addItem/voidItem`、`SessionCancelService.cancel` 各加一处扩展点调用）、`moozu-module-clock`（`ClockOrderService.cancel` 超时退钟接扩展点）、`backend/pom.xml`、`yudao-server/pom.xml`、`application-local.yaml`（`moozu.audit.*`）、`isolation-allowlist.txt`、`.github/workflows/backend-ci.yml`（-pl 加模块、隔离测试加 `AuditCrossTenantIsolationTest`）、`scripts/e2e/start_audit_server.sh`、`scripts/e2e/audit_report_e2e.py`、`CLAUDE.md`、`docs/PLAN.md`
