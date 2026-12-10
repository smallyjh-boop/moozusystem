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
  - T10 管理后台前端 + 楼层地图后端（2026-12-10）：
    - 后端 `moozu-module-store` 的 `service/map` + `controller/admin/map`：楼层地图表 `moozu_floor_map`（每层一份草稿 + 只追加的已发布版本，元素 jsonb，修订号乐观锁）、定位码表 `moozu_floor_map_locator`（带朝向）；接口 `/store/floor-map/*`（floor-list、draft、save-draft、generate-draft、publish、published、published-list、locator/list|save|delete|resolve）；发布校验包房存在、属于本门店本楼层、不重复，版本 +1，生成员工版 / 顾客版（顾客版去掉仅员工元素、员工备注、房型、客位数，两版都不含状态）
    - 房态聚合 `GET /store/room-status/list`：基础状态（空闲 / K歌中 / 足疗中 / K歌+足疗 / 维修停用；待清洁、预订 TODO）+ 叠加标记（SETTLING 结账中、SETTLE_STALE 结账超时、OVERTIME 超时未结、MERGED 已并房）+ 会话编号、开台时长、应收预估；阈值是配置项 `store.roomStatus.overtimeMinutes`（默认 360）、`store.roomStatus.settleStaleMinutes`（默认 15）。门店模块不依赖交易：SPI `RoomActivityProvider` 由交易模块 `TradeRoomActivityProvider` 实现；`BillService.estimateDue` 只读试算
    - Flyway 只写 PG `V2.9.0__moozu_floor_map.sql`（两表 + RLS + 菜单 900600 前台 / 900601 房态 / 900610 收银台 / 900620 楼层地图 / 900621 编辑 / 900622 发布）
    - 前端 `frontend/admin`：芋道 yudao-ui-admin-vue3 master@0993222 裁剪（见 `frontend/admin/UPSTREAM.md`）；顶栏门店切换（my-list，axios 自动带 store-id）；房态（列表 / 网格 / Konva 地图，8 秒轮询，超时标记闪烁，点包房开台 / 加单 / 转房 / 并房 / 结账 / 收款 / 取消结账 / 误开台取消）；收银台（明细含冲销、房费、低消补足，开始 / 取消结账，多笔现金 / 储值收款，写请求幂等键失败重试复用、网络错误自动重试）；地图编辑器（生成方格草稿、拖动、文字指引、保存、发布）
    - 验收：`floor_map_e2e.py` 56 项（PG 16、库 moozu_k、48087）；模块测试（FloorMapServiceTest H2、RoomStatusAndGridTest、隔离交叉测试加两张表、ArchUnit、建表规范）通过；`pnpm build` 通过；Playwright 冒烟（登录 → 选门店 → 房态 5 间 → 开台 → 加单 → 结账收款 → 地图视图 → 编辑器）通过
- 进行中：
  - T5：实时与设备原型（`realtime-poc/`，子代理压测中，未提交）
  - T1e：PostgreSQL 评估（子代理，报告写到 `docs/eval-postgresql.md`）
- 下一步：
  1. MVP 第一批：钟房与技师端（排他约束保证同一技师同一时段一个钟）、会员档案、统一点歌层（模拟曲库）、收银台与房态地图前端（T10 已完成 MVP）
  2. 业务侧：申请全民K歌开放平台测试账号；走访 2–3 家融合店签种子门店意向
  2. T6 遗留：4G 下单改排队转发、一机一证、两级租约、epoch 校验进事务（`gateway-poc/README.md` 第 6 节）

## 已知问题 / 坑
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

- 前端：`pnpm ts:check`（vue-tsc）上游本身就有大量报错（自动导入类型等），CI 只跑 `pnpm build`；`.env.local` 的 VITE_BASE_URL 留空走 vite 代理，代理目标用 `MOOZU_PROXY_TARGET` 覆盖
- 前端菜单来自后端：V1 基线里商城、ERP、AI 等菜单在前端已无页面，控制台会提示"未找到视图组件"；V2.0–V2.5 的门店 / 包房 / 员工 / 配置等菜单 component 也还没有页面
- 子代理共用同一个 scratchpad 目录：并行任务的临时文件、jar 副本要用独占前缀，否则会互相覆盖（本次就被覆盖过一次 srv/t6-cloud.jar）
- H2 测试建表里地图 JSON 列用 text（H2 没有 jsonb），部分唯一索引省略

## 重要决定（以及原因）
- StoreContextHolder 关闭"随新线程继承"（只经 TtlRunnable/TtlExecutors 显式传递），防止线程池工作线程永久带上某门店或 ignore=true；StoreDatabaseInterceptor 不缓存"表未注册"的结论
- 自有模块 artifactId 用 `moozu-` 前缀、包名沿用 `cn.iocoder.yudao.*`：芋道按 base-package 扫描
- store_id 用第二个 TenantLineInnerInterceptor 实现，只作用于继承 StoreBaseDO 的表；缺上下文报错不跳过；实体 storeId 不参与写入
- 门店本身（moozu_store）是品牌级表；门店访问 = 门店属于当前租户 且（有 store:store:all 或是有效门店员工）
- 全局身份表是平台级（@TenantIgnore），关联表列名用 link_tenant_id 避免被租户拦截器改写
- 门店租约：epoch 即 fencing token，每次易主（获取 / 交还 / 收回）+1，到期一律用数据库时间判断；过期后不能续约只能重新获取；收回为惰性（读时条件更新）；离线重放用网关估算的业务时间（TradeClock.callAt），网关会话引用 = 开台幂等键

## 本次改动的文件
- T10：`moozu-module-store`（service/map、controller/admin/map、FloorMap*DO/Mapper、错误码、H2 建表、隔离交叉测试、FloorMapServiceTest、RoomStatusAndGridTest）、`moozu-module-trade`（TradeRoomActivityProvider、BillService.estimateDue）、Flyway `postgresql/V2.9.0`、`scripts/e2e/floor_map_e2e.py`、`frontend/admin/`、`.github/workflows/frontend-ci.yml`、CLAUDE.md、PLAN.md
- 配置/取消：`moozu-module-store`（service/config、BrandConfigDO/StoreConfigDO 及 Mapper、StoreConfigController、H2 建表、隔离交叉测试）、`moozu-module-trade`（TradeConfigKeys、SvSplitStrategy、cancel/SessionCancelService、SessionCancelAuditDO/Mapper、TradeController、ReconcileService）、`moozu-framework-rules`（minChargePolicy、共享用例）、`rules-poc/`、Flyway `postgresql/V2.5.0`、`yudao-server/pom.xml`（PG 驱动）、`scripts/e2e/config_cancel_e2e.py`、CI（rules-poc 任务只跑 Go）
- `backend/`：底座、Flyway 脚本（V1 基线、V2 门店）、moozu-framework-store、moozu-module-store、`scripts/e2e/`
- `backend/moozu-module-trade/`、Flyway V2.1.0、`backend/scripts/e2e/trade_concurrency_e2e.py`
- `rules-poc/`、`CLAUDE.md`、`docs/PLAN.md`、`.claude/`
- 芋道租户隔离修复：biz-tenant（TenantContextHolder、TenantWriteGuardInnerInterceptor、YudaoTenantAutoConfiguration）、security（TransmittableThreadLocalSecurityContextHolderStrategy）、infra 文件（FileController、FileServiceImpl、FileTenantPathUtils、FileMapper、上传 VO）、system（TenantController、OAuth2TokenServiceImpl、pom 加 protection），补丁清单见 `backend/UPSTREAM.md`
- T6：`backend/moozu-module-edge/`、Flyway V2.3.0、`moozu-module-trade`（TradeClock.callAt、TradeOrigin、origin 字段）、`application-local.yaml`（moozu.edge）、`backend/scripts/e2e/offline_drill_e2e.py`、`start_offline_drill_server.sh`、`gateway-poc/`
