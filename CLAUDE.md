# 项目说明（Claude 每次会话自动读取，保持简短）

## 项目
- 名称：moozusystem（K歌沐足融合店 SaaS）
- 一句话：给 K歌+沐足融合店用的多租户 SaaS，"一张单管全店"：房态、统一账单、钟房、收银、点歌、会员、防飞单；大陆与海外同时做
- 当前阶段：功能开发基本完成，正在补上线前缺口（真实门店、真实支付、真机还没验证），见 `docs/PLAN.md`、`docs/HANDOVER.md`
- 架构方案（必读）：`docs/architecture-evaluation.md`

## 技术栈
- 后端：芋道 ruoyi-vue-pro `master-jdk25` 一次性 fork（JDK 25 + Spring Boot 4.1），模块化单体，目录 `backend/`
- 数据库：**PostgreSQL 16**（已定，2026-12-10），Flyway 管理（表所有者 moozu_owner 执行迁移）；应用角色 moozu_app 受行级安全（RLS）约束；平台跨租户操作走 platform 数据源（moozu_platform）；Redis 7
- 规则引擎：CEL + 决策表，Java 与 Go 共用同一份规则（原型 `rules-poc/`）
- 实时与设备：NATS（MQTT）+ 设备影子，WebSocket 网关（原型 `realtime-poc/`）
- 门店网关：Go；播放盒：Android（Kotlin）；前端：管理后台 `frontend/admin`（芋道 yudao-ui-admin-vue3：Vue 3 + Element Plus + Vite + TS，地图用 Konva.js）；顾客端 / 技师端 `frontend/miniapp`（uni-app + Vue 3 + TS，H5 为主、可编译微信小程序）

## 常用命令（构建前必须 UTF-8 环境，芋道测试资源里有中文文件名）
- 环境：`export LC_ALL=C.UTF-8 LANG=C.UTF-8 JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64`
- 起依赖：`service postgresql start && redis-server --daemonize yes`；首次建角色和库：`su postgres -c "psql -v ON_ERROR_STOP=1 -f backend/scripts/db/init-postgres.sql"`（本地库 `moozu`，口令仅开发用）
- 构建：`cd backend && mvn -q -B install -DskipTests`
- 启动：`cd backend/yudao-server && java -jar target/yudao-server.jar`（端口 48080，启动时 Flyway 自动建表）
- 测试：`cd backend && mvn -q -B test`；行级安全测试需要真实 PG：设置 `MOOZU_PG_URL=jdbc:postgresql://127.0.0.1:5432/moozu MOOZU_PG_USER=moozu_app MOOZU_PG_PASSWORD=app123 MOOZU_PG_PLATFORM_USER=moozu_platform MOOZU_PG_PLATFORM_PASSWORD=platform123` 后跑 `TenantRlsConnectionsPgTest`
- 一次跑完平台 / 设备 / 防飞单 / 安全 / 断网三套：`backend/scripts/e2e/run_extra_suites.sh`（root，自建自停实例）；GitHub Actions 在 `main` / `claude/**` 推送后自动跑全部套件
- 端到端验收（服务启动后）：`python3 -I backend/scripts/e2e/store_isolation_e2e.py`、`python3 -I backend/scripts/e2e/trade_concurrency_e2e.py`、`python3 -I backend/scripts/e2e/store_migration_e2e.py`、`python3 -I backend/scripts/e2e/rule_pricing_e2e.py`、`python3 -I backend/scripts/e2e/karaoke_e2e.py`（模拟播放盒 `karaoke_player_box.py`）、`python3 -I backend/scripts/e2e/config_cancel_e2e.py`、`python3 -I backend/scripts/e2e/member_e2e.py`、`python3 -I backend/scripts/e2e/pay_e2e.py`、`python3 -I backend/scripts/e2e/service_e2e.py`、`python3 -I backend/scripts/e2e/marketing_e2e.py`、`python3 -I backend/scripts/e2e/app_e2e.py`（小程序顾客侧）、`python3 -I backend/scripts/e2e/app_reservation_e2e.py`（顾客自助预订，起实例加 `--moozu.app.reservation-scan-ms=1000`，设 RSV_E2E_DB）、`python3 -I backend/scripts/e2e/rule_confirm_e2e.py`（规则确认单与配置生效）、`python3 -I backend/scripts/e2e/api_gaps_b1_e2e.py`、`python3 -I backend/scripts/e2e/api_gaps_b2_e2e.py`（B2：按营业日列账单 / 支付单 / 退款 / 团购（楼层 / 客位 / 批量包房 / 品牌门店列表 / 主体停用 / 钟单分页 / 券记录 / 会员昵称查）（包房服务，可设 SERVICE_E2E_DB）（收银，可设 PAY_E2E_DB 核对密文）、`python3 -I backend/scripts/e2e/clock_e2e.py`、`python3 -I backend/scripts/e2e/floor_map_e2e.py`、`python3 -I backend/scripts/e2e/platform_e2e.py`、`python3 -I backend/scripts/e2e/device_e2e.py`、`python3 -I backend/scripts/e2e/audit_report_e2e.py`、`python3 -I backend/scripts/e2e/security_e2e.py`（安全回归：编码路径越权、代登录黑名单、日志脱敏；需本机 su postgres）（平台运营、设备通道、防飞单报表分别用 `start_platform_server.sh` / `start_device_server.sh` / `start_audit_server.sh` 单独起实例，见 HANDOVER）；全链路仿真 `PG_DB=moozu python3 -I backend/scripts/e2e/simulation_e2e.py`（多品牌、每店 30–50 间房、快进一个营业日后核对全局不变量，需本机 su postgres）；离线演练见 `gateway-poc/README.md`（`backend/scripts/e2e/offline_drill_e2e.py`，单独起 48082 实例）；钟房与点单离线 `backend/scripts/e2e/offline_clock_service_e2e.py`（正式网关，实例要 `DRILL_STAFF_FRESH_MS=0`，见 `gateway/README.md`「钟房与点单离线」）；断网员工页 `backend/scripts/e2e/offline_staff_e2e.py`（`DRILL_STAFF_FRESH_MS=5000`，`STAFF_UI_SMOKE=1` 加跑浏览器冒烟）；包房二维码 `backend/scripts/e2e/room_code_e2e.py`（正式网关，可设 ROOM_CODE_E2E_DB / ROOM_CODE_E2E_LOG 核对日志）；断网收银 `backend/scripts/e2e/offline_cashier_e2e.py`（起实例需加 `DRILL_STAFF_FRESH_MS=5000`，需本机 su postgres）；多实例验证 `backend/scripts/e2e/start_multi_instance_servers.sh`（48089 + 48093 同库）后跑端到端再 `multi_instance_check.py <WORK>`
- 安全：审查报告 `docs/security-review.md`；生产必须 `SPRING_PROFILES_ACTIVE=prod`（启动安全闸拒绝调试 / 模拟 / 开发密钥配置，local 只能连本机库）；生产首次启动后执行 `backend/scripts/db/prod-harden.sql` 加固芋道种子账号
- 容量压测：`backend/scripts/perf/`（`start_perf_server.sh` 起 48094 实例 → `peak_load.py setup / run` → `pg_sql_stats.py` / `compare_runs.py`），报告与复现步骤见 `docs/perf-report.md`
- 规则引擎：Java 正式实现在 `backend/moozu-framework-rules`（共享用例 `src/test/resources/rules-poc/` 为唯一权威）；Go 网关版 `cd gateway && go test ./internal/rules/...`（读同一份用例）

## 目录结构
- `backend/`：芋道 fork（只保留 system、infra 模块），上游信息见 `backend/UPSTREAM.md`
- `backend/moozu-*`：我们自己的模块（artifactId 以 moozu- 开头，Java 包仍用 `cn.iocoder.yudao.*` 以便芋道扫描）
  - `moozu-framework-store`：门店上下文、store_id 拦截器、`@StoreRequired`、`@StoreIgnore`、`StoreUtils`；定时任务多实例锁 `core/lock/MoozuJobLock`（新定时任务 / 后台循环必须用它，不写裸 `@Scheduled`）
  - `moozu-module-store`：经营主体、门店、楼层、包房、客位、门店员工、全局身份
  - `moozu-framework-rules`：计价与提成规则引擎（CEL + 决策表，与 Go 网关共用共享用例）
  - `moozu-module-trade`：开台会话、占用段、账单（只追加）、支付、储值账本、每日对账；只读查询 `BillQueryService`（`/trade/bill/page` 按营业日列账单）
  - `moozu-module-edge`：门店租约（fencing token）、写入租约守卫（交易 + 钟房营业 + 点单 / 呼叫，前缀可配；顾客直连写入经交易扩展点 `StoreLeaseWriteGuard`）、网关离线命令重放（收银 + 钟房 / 点单 `EdgeStoreOpsReplayer`）、离线日报；网关会话快照 `/edge/sync/snapshot`（`EdgeSnapshotService`，断网收银依据）；重放差异按店内实收入账（交易 `OfflineBillService`）并进每日对账与异常事件
  - `moozu-module-service`（包 `cn.iocoder.yudao.module.roomsvc`）：包房服务（扫码点单：顾客会话令牌 room-token（app 模块签发，经交易 `CustomerRoomTokenApi` 解析）→ 写入当前账单 + 出品单；呼叫；存取酒）、预订（排他约束、定金、到店转开台、超时爽约、手动 / 经理强制标记爽约 + 审计）、企业挂账（额度条件扣减、月结、还款核销）；对交易只用扩展点（收款方式 `ExternalPaymentMethod`），对门店只用房态叠加 SPI `RoomOverlayProvider`；线上预订规则与容量 `OnlineReservationService`（配置 `service.reservation.online.*`，默认关）、到店前自动分房、结账自动抵扣定金（交易扩展点 `BillSettleHook`）
  - `moozu-module-marketing`：会员权益结算（售卡退卡、结账用次卡 / 券 / 积分抵扣与归还、积分获得与兑换）+ 营销自动化（优惠券、人群、活动、触达通道与模拟通道、频控退订、效果归因、充值送、定时任务 marketingDailyJob）
  - `moozu-module-member`：品牌会员档案（经全局账号存手机号密文 + 盲索引，界面脱敏、明文查看审计）、等级表、标签、到店统计（结账同事务、按账单幂等）、会员通用范围 `member.scope`；次卡 / 积分 / 老系统导入（`/member/card*`、`/member/points/*`、`/member/import/*`）；交易依赖会员（`BrandMemberTradeApi`），会员不依赖交易；次卡适用项可按编号登记（卡种 entries.refs：SVC_PRODUCT 商品 / CLOCK_ITEM 服务项目，对应账单明细 ref_type / ref_id，优先编号、名称兼容）
  - `moozu-module-karaoke`：统一点歌层：曲库/点歌机适配器 SPI（A 播放盒 / B 原厂 / C 跳转）、包房点歌源绑定、已点队列镜像（播放盒为准）、播放盒设备接口、点歌记录；曲目带可空 mediaUrl / durationSec（SPI 可选 `mediaUrl`）；播放盒登记 / 轮换返回登记二维码 `bindUri`（后台页 `src/views/karaoke/device/`）；停用 1_108_003_004 / 身份无效 1_108_003_005 为终止类拒绝（播放盒停止同步、提示重新绑定）
  - `moozu-module-clock`：钟房与技师（服务项目、技师档案与技能、轮钟队列、钟单派钟/上钟/加钟顾客确认/下钟/退钟、超时转加钟邀请 `clock.overtime.offerExtension`、提成存档、防飞单审计、看板与技师端）
  - `moozu-module-app`：顾客侧 app-api 聚合层（`/app-api/*`，依赖 store/trade/member/karaoke/clock/pay/marketing/service，它们都不依赖它）：微信小程序登录 / 手机号 / 小程序码短码（含换码）/ 订阅消息（经营销触达通道 MINI_APP，真实实现 `WxSubscribeTouchChannel`）/ 小程序支付（经收银统一支付通道 JSAPI 支付单）、唯一顾客会话令牌（请求头 room-token，实现交易 `CustomerRoomTokenApi`，包房服务顾客接口也用它）、顾客登录令牌（member-token）、顾客版地图、点歌、只读账单、自助结账（`trade.selfCheckout.enabled`）、我的资产 / 存酒 / 绑定会员 / 用券、加钟预览 / 确认、超时加钟邀请确认；包房二维码贴纸 `RoomStickerService`（`/app/room-code/*`，包房码可重打同一个、换码、店内 Wi-Fi、自动判断要不要重打，I2）；自助预订 `/reservation/*`（I1：定金支付、`ReservationAutoJob` 自动释放 / 补单 / 退款 / 分房 / 通知）
  - `moozu-module-store` 的 `service/config`：配置注册表（`ConfigDefinition` 带分类 / 中文名 / 条目编号，`RuleCategories`）+ 规则确认单（`RuleSheetService`，`/store/rule-sheet/*`，确认快照只追加）；业务规则默认值与可调层级见 `docs/PRODUCT-DECISIONS.md`
  - `moozu-module-store` 的 `service/room`：楼层 / 包房 / 客位（楼层增删改、包房批量新增、客位增删改与修改包房增减客位；删客位前问 SPI `api/room/RoomSeatUsageChecker`，由钟房 `ClockSeatUsageChecker` 实现；删包房前问 `api/room/RoomUsageChecker`，由交易 `TradeRoomUsageChecker` / 钟房 `ClockRoomUsageChecker` 实现；删楼层同时清地图草稿、已发布版标记失效）；品牌门店列表 `/store/store/list`、经营主体停用 / 删除
  - `moozu-module-store` 的 `service/map`：楼层地图（草稿 / 发布、员工版与顾客版、定位码）、房态聚合（`RoomActivityProvider` SPI 由交易模块实现）
- `frontend/admin`：管理后台（芋道 vue3 前端裁剪版，上游与改动见 `frontend/admin/UPSTREAM.md`）；页面路径 = 后端菜单 component（`src/views/<component>.vue`）：前台 `src/views/moozu/`（房态、收银台、地图编辑器），门店基础 / 钟房 / 会员 / 营销在 `src/views/{store,clock,member,marketing}/`（接口 `src/api/moozu/{storeBase,clock,member,marketing}.ts`，共用 `src/views/moozu/adminHelpers.ts`）；冒烟 `smoke/smoke.cjs`、`smoke/admin-a1-smoke.cjs`（品牌老板全流程，起法见 HANDOVER A1）；业务规则确认单 `src/views/moozu/rules/`（后端 `/store/rule-sheet/*`）；A2 页面：收银 `src/views/pay/`、包房服务 `service/`、报表防飞单 `audit/`、`report/`、设备 `device/`、平台运营 `platform/`（接口 `src/api/moozu/{pay,service,audit,device,platform,benefit}.ts`）
  - 包房二维码打印 `src/views/store/roomCode/`（冒烟 `smoke/room-code-smoke.cjs`，可解码打印 PDF 里的码）
  - 断网自动切换（H2）：后台 `src/utils/offline/` + `public/offline-sw.js`，技师端 / 手表 `frontend/miniapp/src/api/staffOffline.ts`；断网转网关 `/staff/`，恢复后自动返回
- `frontend/miniapp`：顾客端（扫包房码：包房首页、顾客版楼层地图与自助找房、点歌、点单/呼叫/存酒、确认加钟、会员中心、账单）+ 技师端（登录、我的钟、排队、报钟、上下班、加钟确认码、业绩）；自助预订 `pages-customer/{reserve,my-reservations}.vue`（入口参数 brand + to=reserve，冒烟 `node smoke/reservation-smoke.cjs`）；接口层 `src/api/`（顾客端全部真实接口：`/app-api` + 包房服务 `/admin-api/service/guest/*`，同一个 room-token；微信能力 `src/api/wx.ts` 条件编译；无模拟数据）；多语言 `src/locale/{zh,en,th}.ts`（只维护中英；th 为历史文案、不再补全，缺键回退英文；`pnpm i18n:check` 检查中英）；命令 `pnpm install && pnpm build:h5`（`build:mp-weixin`、`type-check`）；冒烟 `MOOZU_PROXY_TARGET=http://localhost:48088 pnpm dev:h5` 后 `node smoke/smoke.cjs`；门店断网自动改走店内网关点单（`placeOrderAuto`：小程序直连、H5 跳网关点单页，冒烟 `node smoke/offline-order-smoke.cjs`，先 build:h5，不需后端）；技师手表版页面 `src/pages-tech/watch.vue`（`pnpm test:watch` 事件去重单测，冒烟 `node smoke/watch-smoke.cjs` 需后端开调试时钟）
  - `moozu-module-platform`：平台运营（套餐权益 `@RequireFeature`/`EntitlementApi`、品牌订阅计费与只读状态机、代理商与分成、代登录排障与审计、平台看板）；门店模块经 `BrandQuotaHook` 回调配额，不反向依赖
  - `moozu-module-pay`：收银补全：支付通道统一接口（服务商子商户、下单主扫/被扫、回调验签、掉单查询、退款、分账；模拟微信/支付宝；真实微信 v3 服务商通道 `channel/wechat/WechatPayV3ChannelClient`，`moozu.pay.wechat.enabled` + 子商户密钥 `{"mode":"REAL"}` 才启用，配置见 HANDOVER C2）、团购核销（模拟美团/抖音：券码、核销、撤销、对账单）、退款（原路、只追加、可退余额防超退）、交班对账、小票打印（经设备通道）；没有账单的收款（预订定金）经 `api/PayBizHandler`（支付单 biz_type / biz_id）；交易只加扩展点（`PaymentMethodProvider`、`ReconcileCheck`、`BillService.payExternal/reversePayment`），交易不依赖它；真实支付宝服务商通道 `channel/alipay/`（`moozu.pay.alipay.mode` 默认 MOCK）；通道对账单按"营业日 = 自然日区间"合并相邻两天
  - `moozu-module-device`：云端设备通道：设备注册（一机一密钥 HMAC，预留证书列）、吊销、设备影子 + 对账重发、下发通道（HTTP 长轮询 / NATS MQTT）、在线检测、继电器通电控制（监听交易 `RoomSessionEvent`）+ 通电区间、升级批次（晚高峰禁止）、代理商门户登记设备 `/platform/agent-portal/device/*`（依赖平台模块校验名下品牌）、网关身份 `GatewayIdentityFilter`（设备密钥逐请求签名访问白名单接口，无员工令牌 / 共享密钥；网关新增云端调用要加白名单）、断网点单凭证签发 `GatewayGuestPassService`（本店网关设备密钥派生子密钥，app 扫码进包房返回 `offlinePass` + 网关店内地址 `offlineGatewayUrl`（网关轮询上报 `guestBaseUrl`、只存私网，G2；网关离线且无云端会话时发包房级凭证 `offlineOnly`）；Java / Go 共享向量 `src/test/resources/guest-offline-pass/`）；包房服务出品单经网关打印 `GatewaySvcTicketPrinter`（`svc.ticket` 下发、网关确认 / 轮询重发，网关按点单幂等键 + 档口只打一张，G3）；断网码（包房桌贴码）`GatewayStickerService`（I2）；员工断网凭证 `GatewayStaffPassService`（`/device/staff-offline-pass/issue`，H2）
  - `moozu-module-audit`：防飞单与经营分析：经理授权（一次性授权码只存摘要 / 远程审批，交易扩展点 `SensitiveOperationGuard`，请求头 `X-Moozu-Auth-Code` / `X-Moozu-Auth-Grant`）、敏感操作审计、账实核对异常事件（通电 vs 开台、钟单 vs 账单、点歌 vs 开台）、营业日报汇总表（日终定时生成、幂等重跑）、多门店汇总、AI 日报（`AiReportGenerator` 规则模板（默认）/ `ClaudeAiReportGenerator`（`moozu.audit.ai-generator=claude` + 环境变量 `MOOZU_ANTHROPIC_API_KEY`，数字校验不过 / 失败回退模板），模拟触达通道，`@RequireFeature("ai-report")`）；AI 日报生成方式 / 回退原因 / token 用量落库（存档列 + `moozu_report_ai_usage`，品牌级 `/report/ai-usage/summary`）
- `backend/yudao-server/src/main/resources/db/migration/postgresql/`：Flyway 脚本（只写 PostgreSQL；MySQL 版已删除）
- `gateway/`：Go 门店网关正式版（租约与离线收银、离线钟房与点单（与云端同路径的接口子集）、顾客店内点单页 `/guest/` 与包房桌贴码（G2）、出品单去重与顾客断网呼叫 `/local/guest/call`（G3）、员工断网页 `/staff/` + `/local/staff/*`（H2，逐请求签名）、设备通道代管继电器 / 打印机、SQLite、命令日志哈希链；断网收银 H1：镜像全部未结会话 `internal/pos/mirror.go`、断网按已发布规则计价 `internal/rules` + `internal/pos/pricing.go`、预估 `EstimateDue`；`go test ./...`、`make linux-amd64 linux-arm64`）
- `watch-shell/`：技师手表外壳 App（Android / Kotlin，全屏打开技师端手表版页面 `/#/pages-tech/watch`，JS 桥 `MoozuWatch.vibrate/keepScreenOn`、开机自启、前台服务保活）；编译 `cd watch-shell && ANDROID_HOME=<SDK> JAVA_HOME=<JDK17+> ./gradlew testDebugUnitTest assembleDebug`，批量装机 `scripts/provision.sh <地址>`，见 `watch-shell/README.md`
- `playerbox/`：播放盒核心（Kotlin/JVM，Maven，`mvn test`）+ 命令行模拟器
- `playerbox-shell/`：播放盒 Android 外壳 App（Kotlin，minSdk 26，核心以源码 srcDir 编入；前台服务跑核心同步循环、MediaPlayer / 占位画面播放、大屏界面、遥控器、设置页 + 扫登记码、密钥 Keystore 加密）；编译 `cd playerbox-shell && ANDROID_HOME=<SDK> JAVA_HOME=<JDK17+> ./gradlew testDebugUnitTest assembleDebug`，连后端端到端 `MOOZU_BOX_E2E_BASE=http://127.0.0.1:48088 ./gradlew testDebugUnitTest --tests '*BackendE2eTest*'`，批量装机 `scripts/provision.sh <清单.csv>`，见 `playerbox-shell/README.md`
- `rules-poc/`（只剩说明，Go 引擎已移到 `gateway/internal/rules`）、`realtime-poc/`、`gateway-poc/`（Go 门店网关）：验证原型，不是正式代码
- `deploy/`：部署套件（后端 / Web Dockerfile、Nginx 模板、docker-compose 两实例、`.env.example`、`db/` 角色初始化与备份恢复）；生产配置 `backend/yudao-server/src/main/resources/application-prod.yaml`；上线清单与外部资料见 `docs/DEPLOY.md`
- `docs/`：架构方案、PLAN.md、HANDOVER.md、DEPLOY.md

## 规范（详见架构方案第 3、6、9、12 节）
- 界面语言：所有界面只做中文，需要时加英文，不做泰语（已有泰语保留、不再补全）
- 业务代码放我们自己的 `moozu-module-*` 模块；改芋道核心代码要记入 `backend/UPSTREAM.md` 补丁清单
- 门店级实体继承 `StoreBaseDO`（store_id 由上下文自动填充，禁止手写）；门店级接口类加 `@StoreRequired`；跨店查询只能用 `StoreUtils.executeIgnore` / `@StoreIgnore` 并按可访问门店过滤
- 门店级表必须带 `tenant_id` + `store_id`；主键用雪花（`IdType.ASSIGN_ID`）；索引和唯一键以 `tenant_id` 开头；不写跨租户联表和跨租户事务
- 金额：最小货币单位 long + 币种，绝不用浮点；时间存 UTC，门店带时区；营业日写入时算好存列
- 账单明细只追加；储值用条件原子扣减 + 流水 + 幂等键；领域事件走发件箱表
- 表结构变更只能新增 Flyway 脚本（`V<版本>__<说明>.sql`，PostgreSQL 语法），先扩后缩，不改已发布脚本
- 新建带 tenant_id 的 moozu 表，必须在迁移里 `SELECT moozu_enable_tenant_rls('表名');`（CI 检查）；唯一索引用部分索引 `WHERE deleted = 0`
- 手写 SQL 的列别名用小写下划线（PG 会把未加引号的别名转小写）；`deleted` 是 smallint，写 `deleted = 0` 不写 `false`
- 跨租户（平台级）读写只能走 platform 数据源，并在隔离白名单登记
- 不做进程内租户插件；定制走配置、规则、开放 API、Webhook
- 新功能必须附带测试；资金类功能必须有并发测试
- 提交信息：`feat: / fix: / refactor: / docs:` + 中文说明

## 禁止
- 不要修改已发布的 Flyway 脚本
- 不要提交 `.env`、密钥、`target/`、`bin/`、压测结果大文件
- 不要自行引入新的重量级中间件（K8s、Doris、Kafka 等），阶段 A 只用托管库 + Redis + 应用机
- 不要一次性大范围重构，除非我明确要求

## 工作方式（省 token）
- 开始新任务前先读 `docs/HANDOVER.md` 和 `docs/PLAN.md`
- 大范围查找交给 `code-searcher`；跑测试交给 `test-runner`；翻译交给 `translator`；审查交给 `reviewer`
- 只读完成任务所需的文件；不读 target、node_modules、日志、大 SQL
- 回复简洁：说改了什么、为什么
- 任务做完后更新 `docs/HANDOVER.md`

## Compact instructions（自动压缩上下文时保留什么）
- 保留：当前任务和进度、改过的文件路径、未解决的报错、已做的决定和原因、下一步
- 丢弃：已读文件的全文、命令完整日志、已解决问题的排查过程
- 压缩前如有重要进展，先更新 `docs/HANDOVER.md`
