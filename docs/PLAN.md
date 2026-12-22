# 开发计划（由 /plan 生成，/go 逐条执行）

## 目标
完成架构方案第 17 节的"动手前验证"，任何一项不通过就回到方案调整。

## 任务清单
- [x] T1a：导入芋道 `master-jdk25`（Spring Boot 4.1.2）并裁剪到 system + infra｜`backend/`｜验收：编译通过
- [x] T1b：接入 Flyway，芋道建表脚本作为 V1 基线｜`backend/yudao-server`｜验收：空库启动自动建表
- [x] T1c：启动服务，管理员登录接口可用｜验收：`/admin-api/system/auth/login` 返回 token
- [x] T1d：新建 `moozu-framework-store` + `moozu-module-store`：经营主体、门店、区域、楼层、包房、客位；`store_id` 强制上下文；全局身份表｜验收："平台开通品牌 → 品牌建门店 → 店长只看本店"跑通
  - 剩余：全局身份的登录接入（小程序登录时查目录 → 找到全局账号 → 进入品牌）；PG 版 V2 脚本（等 T1e 结论）
- [x] T1e：评估 PostgreSQL（行级安全做租户隔离第二道防线）｜结论见 `docs/eval-postgresql.md`；**用户已定 PG**，已切换并对 moozu 业务表开启 RLS（V2.4.2），五套端到端在 PG 上全部通过
  - 剩余：芋道系统表逐个盘点 @TenantIgnore 后再扩大 RLS 范围；门店级（app.store_id）RLS；云上（阿里云 RDS PG / Aurora PG）验证角色、策略与 set_config 往返开销；上 PgBouncer 前把非事务路径改为只在事务内注入
- [x] T2：租户、门店隔离测试框架 + Mapper SQL 静态扫描，接入 CI｜验收：故意漏租户条件的用例被拦下
  - 上游风险已修（2026-12-10）：租户/登录上下文不随新线程继承、写入守卫禁止跨租户写、文件按路径前缀归属租户且非公开文件需登录、登录前不能枚举租户
  - 剩余：infra_file / infra_file_content 加 tenant_id 列并去掉 @TenantIgnore（要连同匿名读公开文件一起改，做前端上传时完成）；SmsCodeDO 跨租户共用；@TenantIgnore 接口不带租户头时整请求忽略租户
- [x] T3：交易核心：开台会话、转房并房、追加明细账单、储值条件扣减、幂等重放、每日对账｜验收：并发测试通过（`backend/scripts/e2e/trade_concurrency_e2e.py` 30 项）
  - 剩余：房费改用规则引擎（当前是按房型每小时单价的占位实现）；储值消费拆分规则（当前按余额比例）待产品确认；微信/支付宝支付与回调；技师钟"同一时段一个钟"约束（钟房模块）；对账改为定时任务
- [x] T4：规则引擎原型（CEL + 决策表，Java/Go 一致）｜`rules-poc/`｜验收：45 条共享用例两边一致
- [x] T8：房费接入规则引擎｜`moozu-framework-rules`（自 rules-poc 产品化，Jackson 3 下 45 条共享用例仍一致）、规则版本存库、门店绑定、结账按规则计价并存计价过程｜验收：`backend/scripts/e2e/rule_pricing_e2e.py` 18 项
- [x] T5：实时与设备原型（NATS + 设备影子 + WebSocket 压测）｜`realtime-poc/`｜验收：压测报告（README）
  - 结论：设备侧改为"状态走保留消息+对账、事件走 QoS0+应用层确认"，已改架构方案第 7 节；NATS 集群、TLS、真实网络、长稳未测
- [x] T6：离线演练：网关断网 + 顾客 4G 下单，验证租约制｜`backend/moozu-module-edge`、`gateway-poc/`｜验收：`backend/scripts/e2e/offline_drill_e2e.py` 44 项通过
  - 剩余：4G 下单改"排队转发"而非拒绝；一机一证 mTLS；两级租约（心跳 / 离线营业租约）；epoch 校验进业务事务；计价接 CEL 规则；PG 版 V2.3.0（详见 `gateway-poc/README.md` 第 5、6 节）
- [x] T7：门店迁移演练：一家门店迁到另一租户，出余额核对报告（`backend/scripts/e2e/store_migration_e2e.py` 24 项）
  - 剩余：跨单元迁移（导出 → 改写 → 导入）；共享会员储值的划转流程（目前只出清单，线下按协议处理）；会员档案模块建好后一起迁移

- [x] T9：计价约定配置化 + 误开台取消｜配置注册表（门店 → 品牌 → 默认）、trade.session.cancelGraceMinutes（默认 5）、trade.sv.splitStrategy（默认按比例）、规则 minChargePolicy（MAX/LAST，Java/Go 共享用例 49 条一致）、取消接口与防飞单审计｜验收：`backend/scripts/e2e/config_cancel_e2e.py`
  - 剩余："店员端输入店长授权码"流程；0 时长结账是否收低消待产品确认
- [x] T10：会员档案（MVP）｜`moozu-module-member`：品牌会员（同一手机号在各品牌独立，手机号只在全局账号里存密文 + 盲索引，界面脱敏，明文需 member:mobile:view 且写审计）、等级表（门槛自动升级、折扣经规则表达式 discountBps 生效）、标签、到店统计（结账 PAID 同一事务内记录，按账单幂等）、会话绑定会员、储值归属校验与代付记录、会员通用范围 member.scope（BRAND / HOME_STORE）｜Flyway `postgresql/V2.7.0`（菜单 900400–900407）｜验收：`backend/scripts/e2e/member_e2e.py` 74 项
  - 剩余：门店组（指定门店集合）通用范围；小程序登录与微信绑定接口（服务方法已预留）；换手机号；会员注销（销毁个人信息）；门店迁移带会员档案；标签人群大时改联表分页；储值"散客持卡消费"与"跨店消费是否计到店"等规则待产品确认

- [x] K1：统一点歌层（MVP，云端部分 + 模拟曲库 + 模拟播放盒）｜`backend/moozu-module-karaoke`、Flyway `postgresql/V2.8.0__moozu_karaoke.sql`、`backend/scripts/e2e/karaoke_player_box.py`｜验收：`backend/scripts/e2e/karaoke_e2e.py` 51 项 + 适配器契约测试
  - 剩余：扫码会话级顾客令牌；接 NATS/MQTT（指令 QoS0 + 快照保留消息，长轮询降级）；全民K歌 IOT / KaraFun / 视易K米 适配器（等文档与测试 appid）；B 模式原厂队列回报；点歌记录按营业日分区 / 迁到分析存储；会话 member_id（会员模块 V2.7.x 合入后接）；播放盒一机一证
- [x] T11：MVP 钟房与技师｜`backend/moozu-module-clock`：服务项目、技师档案（关联后台用户 + 门店员工 TECHNICIAN）与技能、轮钟队列（门店锁行串行，策略 `clock.rotation.strategy`、`clock.rotation.requestedKeepsPosition`）、钟单（轮钟/点钟/上钟/加钟/退钟/下钟）、同一技师同一时段一个钟（PG 排他约束 btree_gist + 应用层）、加钟顾客扫码确认（一次性令牌，超时作废，防飞单审计）、下钟写账单 SERVICE + 规则引擎提成存档、有未下钟技师不能结账（交易模块 SessionCloseGuard 扩展点）、钟房看板、技师端｜Flyway `postgresql/V2.6.0`（菜单 900300–900341）｜验收：`backend/scripts/e2e/clock_e2e.py` 72 项
  - 剩余：小程序端确认加钟页面；转房时迁移进行中的钟（目前钟单留在原包房，下钟仍写同一会话账单）；借调技师提成归属店与排钟店分开记；技师跨门店业绩汇总；到钟提醒（延迟消息）；待产品确认的业务规则见 HANDOVER

- [x] T12：管理后台前端 + 楼层地图后端｜`moozu-module-store/service/map`（地图草稿 / 发布、员工版与顾客版、定位码、方格草稿生成、房态聚合）、Flyway `V2.9.0`（菜单 900600–900622）、`frontend/admin`（芋道 vue3 前端裁剪；门店切换、房态 列表/网格/地图、收银台、地图编辑器）｜验收：`backend/scripts/e2e/floor_map_e2e.py` 56 项、`pnpm build`、Playwright 冒烟 `frontend/admin/smoke/smoke.cjs`
  - 剩余：待清洁 / 预订状态与呼叫、即将到钟、设备离线等叠加标记（等钟房、预订、设备模块）；房态实时推送（WebSocket）替代轮询；顾客小程序 app-api（顾客版地图、定位码"你在这里"）；地图 JSON 进对象存储 + 签名地址 + 网关缓存；编辑器底图上传、多边形编辑、按位置自动重算指引、定位码画布摆放；门店 / 包房 / 员工 / 配置等管理页面（V2.0–V2.5 菜单的 component 还没有对应页面）；后端 V1 基线里商城、ERP 等菜单在前端无页面（菜单数据待清理）
- [x] P：平台运营后台｜`backend/moozu-module-platform`、Flyway V3.0.0–V3.0.3、菜单 900700–900772｜验收：`backend/scripts/e2e/platform_e2e.py` 73 项（48088 / moozu_p）
  - 剩余：钟房、点歌、营销、自助等模块加 `@RequireFeature`（或配 path-features）；资金类新接口标 `@FundOperation`；定时任务 platformBillingJob 在"定时任务"里登记；品牌自助在线续费（模拟支付通道接 M）；代理商"登记设备"（等 R 的设备注册）；看板改读控制面汇总表（拆单元时）

- [x] R：云端设备通道 + 继电器通电控制 + Go 门店网关正式版 + 播放盒核心｜`backend/moozu-module-device`（V3.1.0–V3.1.1，菜单 900800–900808）、交易 `RoomSessionEvent`、`gateway/`、`playerbox/`、`docs/device-protocol.md`｜验收：`backend/scripts/e2e/device_e2e.py` 72 项（48089 / moozu_r / Redis 13）
  - 剩余：mTLS 一机一证与 NATS auth callout（Broker 侧按设备认证与主题 ACL）；~~租约接口改用设备身份（去掉共享密钥与下发到网关的员工令牌）~~（2026-12-22 已做）；Go 网关 MQTT 通道；真实继电器 / 打印驱动；点歌层设备注册并入 `moozu_device`、点歌指令走设备通道（见 device-protocol.md 第 3 节）；~~Android App 外壳~~（C4 已做 `playerbox-shell/`，待样机验证）；多节点下长轮询事件队列改 Redis；全量修正按租户扫全部门店，门店多了要改成只扫有继电器的门店
- [x] C4：播放盒 Android 外壳｜`playerbox-shell/`（复用 `playerbox/` 核心源码）｜验收：`./gradlew testDebugUnitTest assembleDebug` 11 项单元测试（含内存云端全链路）+ `BackendE2eTest` 连真实后端（48088 / moozu_c4 / Redis 12）点两首、云端切歌、重唱、本地唱完切歌回报
- [x] D1：播放盒收尾｜曲目 mediaUrl / durationSec（适配器可选方法）、停用 / 密钥失效终止类错误码与外壳停止同步提示重新绑定、登记二维码（后台“点歌 → 播放盒”页）、外壳重启同步竞态｜验收：karaoke 单测 + 隔离 / ArchUnit、karaoke_e2e 63 项、playerbox mvn test、playerbox-shell testDebugUnitTest assembleDebug + BackendE2eTest、后台 pnpm build
  - 剩余：样机验证（见 HANDOVER）；点歌协议加媒体地址 / 时长（目前靠本机"媒体地址模板"，模拟曲库用占位画面）；真实点歌源 SDK 播放；打分（麦克风）；OTA 升级；吊销后停止同步并提示重新绑定（目前只显示云端拒绝原因并退避重试）；登记二维码由后台生成（目前手工拼）
- [x] L：包房服务 + 预订 + 企业挂账｜`backend/moozu-module-service`（包 `cn.iocoder.yudao.module.roomsvc`）：扫码点单（包房二维码 = HMAC 签名令牌可轮换 → 顾客会话令牌 → 品牌菜单 + 门店上下架 / 售罄 / 门店价 → 经 `BillService.addItem` 写入当前账单 → 按档口出品单 + 打印扩展点）、员工代下单、呼叫服务（去重、接单 / 完成、超时标记）、存取酒（手机号 / 会员、条件扣减、过期 / 延期 / 处理、台账）、预订（排他约束 + 门店锁行容量检查、定金现金 / 模拟线上通道、到店转开台、定金抵扣、超时释放记爽约）、企业挂账（额度条件原子扣减、签单人、月结对账单、还款核销、逾期暂停）；交易模块加收款扩展点 `ExternalPaymentMethod` + `BillService.payExternal`；门店模块加房态叠加 SPI `RoomOverlayProvider`（CALL / CALL_TIMEOUT / RESERVATION_SOON）｜Flyway `postgresql/V3.2.0`（20 张表全部 RLS，菜单 901000–901054）｜验收：`backend/scripts/e2e/service_e2e.py` 63 项（48084 / moozu_l / Redis 8）、H2 交叉隔离 + 并发、隔离扫描 / 建表规范 / ArchUnit
  - 剩余：顾客端页面（Q 任务，接口已就绪）；打印扩展点的真实实现（M / 设备通道 `printer.print`）；线上定金接 M 的支付通道（实现 `DepositPaymentGateway`，回调验签后调 `ReservationService.onDepositPaid`）；定金按金额部分抵扣 / 差额退款；点单退菜（目前走交易冲销，点单表不联动）；签单人验证码；预订 / 呼叫的定时收敛（目前惰性：房态轮询、列表查询时收敛）；`/admin-api/service/` 纳入门店租约守卫；跨门店爽约统计（目前按门店）

- [x] Q：uni-app 顾客端 + 技师端｜`frontend/miniapp`（uni-app + Vue 3 + TS，pnpm；H5 主验收、可编译微信小程序；顾客端/技师端两个分包；接口层 + 模拟数据；zh/en/th）、CI `frontend-ci.yml` 新增 frontend-miniapp 任务｜验收：`pnpm build:h5`、`build:mp-weixin`、`type-check`、`i18n:check` 通过；Playwright 冒烟 `frontend/miniapp/smoke/smoke.cjs`（48088 / moozu_q）走通"扫码进包房 → 地图找房 → 点歌 → 确认加钟；技师登录 → 上班 → 报钟开始 → 发起加钟 → 报钟结束 → 账单 2 个钟"
  - 剩余（需要后端）：顾客扫码会话令牌与 /app-api（目前开发构建用员工令牌桥接 st 参数，生产构建关闭）；加钟令牌预览接口；CurrentClock 带包房号；小程序码短码解析；点单/呼叫/存酒接 L、支付接 M、次卡/积分/券接 N；点歌队列推送；微信登录与会员 /app-api/member/me
- [x] O：防飞单 + 报表 + AI 日报｜`backend/moozu-module-audit`、Flyway `postgresql/V3.5.0`（6 张门店级表 + 菜单 901300–901331）、交易扩展点 `SensitiveOperationGuard`（加单 / 冲销 / 误开台取消接入，钟房退钟接入）｜验收：`backend/scripts/e2e/audit_report_e2e.py` 59 项（48087 / moozu_o / Redis 11，`start_audit_server.sh`）+ 单元 / H2 交叉隔离 / 授权码一次性并发测试
  - 剩余：改价（PRICE_CHANGE）等点单 / 商品目录（L / M）接入时调 `SensitiveOperationGuard.authorizeOverride`；网关离线时的授权码本地校验（离线放行现记 UNVERIFIED 进日报）；AI 日报接真实大模型（`LlmAiReportGenerator.LlmClient`）与 N 的统一触达通道；日终任务多实例部署改分布式锁 / 芋道定时任务；报表前端页面；跨营业日未结会话的核对；营业中的会话不做通电核对
- [x] M：收银补全｜`backend/moozu-module-pay`：支付通道统一接口 + 模拟微信 / 支付宝（服务商子商户配置、密钥加密存、主扫 / 被扫、回调验签、重复 / 乱序 / 先查后回调只入账一次、掉单补单、无法入账自动原路退款、分账）、团购核销 + 模拟美团 / 抖音（券码校验、核销、撤销、日对账单、差异报表）、退款（原路、部分 / 全额、结账中撤销收款 / 已结账退款、储值退回账本、只追加、防并发超退）、交班对账（按方式汇总、现金差额与审计、营业日汇总衔接每日对账）、小票打印（文本模板、经设备通道下发、无打印机预览）；交易只加扩展点｜Flyway `V3.3.0`（菜单 901100–901170）｜验收：`backend/scripts/e2e/pay_e2e.py` 87 项（48085 / moozu_m）
- [x] C2：真实微信支付 APIv3 服务商通道（默认不启用）｜`moozu-module-pay/channel/wechat/`：JSAPI / Native / 付款码（轮询 + 超时撤销）/ 查询 / 关单 / 退款 / 退款查询 / 支付与退款回调验签解密 / 交易账单解析 / 分账与回退；微信支付公钥与平台证书两种验签；子商户密钥 JSON `mode=REAL` 才走真实通道（`moozu.pay.wechat.enabled`），默认模拟｜验收：`WechatPayV3ChannelClientTest` 19 项（本地假微信服务契约测试）；模拟模式 pay_e2e 86 / app_e2e 59（48087 / moozu_c2）；上线配置与切换步骤见 HANDOVER｜未完成：分账接收方添加、分账查询解冻、真实联调
  - 剩余：真实微信支付 v3 服务商 / 支付宝 ISV 实现（同一接口）；美团 / 抖音开放平台实现；补单与退款查询定时任务；收银台前端页面；已结账退款对营业额 / 账单明细的口径（待产品确认）；结账中有支付中单时取消结账的守卫；电子发票；`/admin-api/pay/` 纳入门店租约守卫与离线方案

- [x] N：会员补全（次卡 / 套餐卡、积分、老系统导入）+ 营销自动化｜`moozu-module-member`（次卡、积分、导入）、新模块 `backend/moozu-module-marketing`（权益结算、优惠券、人群、活动、触达通道 + 模拟通道、频控退订、效果归因、充值送、定时任务）、交易扩展点 `BillPaidListener` / `BillBenefitService`、规则 kind = POINTS、Flyway V3.4.0–V3.4.1、菜单 901200–901270｜验收：`backend/scripts/e2e/marketing_e2e.py` 74 项（48086 / moozu_n / Redis 10）
  - 剩余：真实短信 / 企业微信 / 小程序订阅消息通道；会员端（小程序）领券、查券、查卡、退订入口；人群超过 5000 人分页游标执行与异步批量发送；商品 / 服务项目统一编码后次卡按编码匹配；套餐卡导入；导入"已存在会员"的合并策略；营销 A/B 与成本核算；POINTS 规则如需网关离线计算再补 Go 实现与共享用例

- [x] Q2：微信小程序接入 + 顾客侧 app-api｜`backend/moozu-module-app`（Flyway `V3.6.0`，菜单 901400–901420，错误码 1_114）：小程序登录 / 手机号授权 / 小程序码短码 / 订阅消息 / 小程序支付调起（统一接口 + 模拟实现，真实实现按微信官方接口写好默认不启用）、扫码进包房的顾客会话令牌、顾客版地图 / 点歌 / 只读账单 / 加钟预览；`frontend/miniapp` 去掉员工令牌桥接改走真实顾客令牌，mp-weixin 下微信登录、scene 解析、订阅授权、requestPayment｜验收：`app_e2e.py` 53 项、`MiniTokenServiceTest`（越权）+ H2 交叉隔离 + 隔离扫描 / 建表规范 / ArchUnit、`pnpm build:h5` / `build:mp-weixin`、冒烟 12 步（真实顾客令牌 + 模拟支付结清）
  - 剩余：小程序码真实图片需正式 AppID；订阅消息模板字段按实际选用的模板调整；顾客令牌刷新与"同一包房多人"权限（谁能切歌）待产品确认
- [x] Q3：收尾整合｜顾客令牌统一为 room-token（交易 `CustomerRoomTokenApi`，包房服务顾客接口改用它，L 的签名二维码并入小程序码换码 `/app/scene/room/rotate`）；小程序付款走收银统一支付通道（JSAPI 支付单，回调 / 入账 / 交班 / 退款 / 对账 / 无法入账自动退款都在收银模块，去掉 `BillService.PAY_WXPAY`）；订阅消息走营销触达通道 MINI_APP（`WxSubscribeTouchChannel`）；顾客侧资产 / 存酒 / 绑定会员 / 用券接口；前端接 L / N 真实接口、删 mock；Flyway `V3.6.1`（注释 + 菜单）；废弃表 `moozu_app_pay_order`、`moozu_svc_room_qr`、`moozu_svc_guest_token` 保留待删｜验收：app_e2e 59、service_e2e 63、pay_e2e 87、marketing_e2e 74；冒烟 15 步（扫码 → 点单 → 呼叫 → 用券 → 小程序支付 → 结清）
  - 剩余：收银模块的真实微信支付通道客户端（`WechatPayV3Support` 已就绪）；确认无数据后删除三张废弃表；取酒目前是"呼叫服务员"，如需顾客自助发起取酒申请再加接口
- [x] R1：业务规则配置化 + 规则确认单｜PRODUCT-DECISIONS 55 条逐条定行业默认值：门店 / 品牌可能不同的做成配置项（新增 13 个键、全部键补中文名与分类），第 54 条按门店时区显示（缺陷修复），平台计费类不进确认单；`moozu-module-store` 规则确认单（查看 / 改值 / 确认整单快照只追加 / 确认记录 / 打印 HTML）、Flyway `V3.8.0`（菜单 901600–901602）、管理后台 `src/views/moozu/rules/`｜验收：`rule_confirm_e2e.py` 45 项（48089 / moozu_r1 / Redis 13），受影响端到端与全部单元测试通过，前端 build + 冒烟通过
  - 剩余：顾客端点歌页按 `/app-api/karaoke/control-permission` 隐藏切歌 / 删歌按钮；品牌级爽约次数统计（第 45 条）；超时部分顾客确认后自动转加钟（第 4 条）；`frontend/admin/.env` 被忽略的问题（见 HANDOVER 已知问题）

- [x] W：技师手表（简化方案 `docs/watch-app-plan.md`，后端不改）｜`frontend/miniapp` 技师分包新增手表版页面 `pages-tech/watch`（一屏、长按开始 / 结束、加钟二维码、轮询 + 振动去重、圆屏安全区、只显示钟数）、技师令牌自动续期；新目录 `watch-shell/`（Android 外壳：全屏 WebView、JS 桥振动 / 常亮、开机自启、前台服务保活、断网重连、批量装机脚本）｜验收：miniapp type-check / i18n:check / test:watch / build:h5 / build:mp-weixin，Playwright `smoke/watch-smoke.cjs` 四个手表视口全过；`watch-shell` `./gradlew testDebugUnitTest assembleDebug` 出 debug APK｜待样机：熄屏振动、续航、湿手操作、开机自启（清单见 HANDOVER）
- [x] A1：管理后台页面（门店基础 / 钟房 / 会员 / 营销）｜`frontend/admin/src/views/{store,clock,member,marketing}`、`src/api/moozu/{storeBase,clock,member,marketing}.ts`、Flyway `V3.7.0`（只改菜单 900405 的 component_name）｜验收：`pnpm build`、冒烟 `frontend/admin/smoke/admin-a1-smoke.cjs` 21 步（开店向导 → 员工 → 配置 → 项目 / 技师 → 看板 → 派钟下钟 → 开卡 → 等级 → 售次卡 → 导入 3 行 → 券 → 人群预览 → 活动执行），控制台无错误
  - 剩余：~~技师端页面 `clock/tech`~~（D4 已补）
- [x] B1：补 A1 缺的后端接口并接到管理后台｜门店：楼层增删改（有包房不能删）、客位列表与增删改 + 修改包房增减客位（有进行中的钟 / 包房开台中的客位不能删，SPI `RoomSeatUsageChecker` 由钟房实现，派钟锁客位行）、包房批量新增（一次事务、冲突整体失败）、品牌门店列表（按可访问门店过滤、executeIgnore 统计包房 / 客位并登记白名单）、经营主体停用 / 删除（在用不能删、停用不能开新店）；钟房：钟单按营业日 / 技师 / 状态分页；营销：券记录全品牌分页（实际状态）；会员：昵称模糊查（通配符转义、只给脱敏手机号）；Flyway `V3.9.0`（菜单 901650–901660、钟单营业日索引）；前端 A1 页面换成新接口 + 新券记录页｜验收：H2 `ApiGapsB1StoreTest` 等隔离测试、相关模块全部单元测试、`api_gaps_b1_e2e.py` 63 项 + 回归 store_isolation / clock / member / marketing / floor_map，`pnpm build`、冒烟 `admin-a1-smoke.cjs` 29 步（48085 / moozu_b1 / Redis 9）
  - 剩余：已开通品牌的套餐需在平台补勾新按钮 901650–901660；会员昵称模糊查是 `LIKE '%x%'`（无索引），会员量很大时再上 pg_trgm；删除包房（`/store/room/delete`）本身仍不检查开台 / 钟单（不在本次范围）；删除楼层不清理该楼层的地图草稿 / 已发布地图

- [x] A2：管理后台页面第二部分｜收银（支付单、团购、退款、交班、打印、对账、子商户、审计；收银台加微信支付宝扫码 / 团购券 / 企业挂账 / 次卡券积分抵扣）、包房服务（菜单、点单出品、呼叫、存取酒、预订时间轴、企业挂账月结还款）、报表与防飞单（授权码 / 远程审批 / 敏感操作审计、异常、日报、多店汇总、AI 日报）、设备（列表注册吊销轮换、通电核对、升级批次）、平台运营（套餐、订阅、账单、代理商、代登录、看板、代理商门户、品牌订阅）｜验收：`pnpm build`、`frontend/admin/smoke/admin-a2-smoke.cjs` 21 步（48087 / moozu_a2）
  - 剩余（需要后端）：按营业日列账单 / 支付单 / 退款 / 团购的列表接口；手动标记爽约（B2 已做）；~~代理商门户开店界面~~（D4 已补）

- [x] B2：补后端接口并接到前端｜交易 `/trade/bill/page`（按营业日列账单，只读）；收银支付单 / 退款 / 团购按营业日分页；可退余额按收款即时计算（未退过款也能查，防超退不变）；预订手动标记爽约（权限 + 原因 + 经理强制、定金按配置没收 / 退回、审计表）；隐藏芋道基线支付订单 / 退款订单菜单；顾客端点歌权限（无权限隐藏控制按钮，绑定本单后令牌补记会员）；管理后台按营业日选账单、日期框默认门店营业日、预订标记爽约｜Flyway `V3.9.1`（菜单 901700–901701）｜验收：`api_gaps_b2_e2e.py` 53 项 + pay / service / app / rule_confirm 回归，admin-a2 冒烟 24 步、小程序冒烟含点歌权限
- [x] C1：收尾遗留｜删除包房前查开台会话 / 进行中钟单（SPI `RoomUsageChecker`，开台锁包房行）；删除楼层清地图草稿、已发布版标记失效、删定位码；并房会话的到店预订随主会话完成（交易只读 `RoomSessionQueryApi`）；删 3 张废弃表；品牌级爽约次数 `/service/reservation/no-show-stats`；小程序点单行间隔｜Flyway `V3.9.3`｜验收：api_gaps_b1 68 / floor_map 64 / service 68 / app 61
- [x] D3：真实外部通道客户端（默认 MOCK，改配置上线）｜支付宝服务商 `channel/alipay/AlipayChannelClient`（当面付主扫 / 条码被扫轮询撤销 / JSAPI、查询关单、退款与退款查询、分账、RSA2 通知验签、对账单，公钥 / 证书两种模式，app_auth_token 代调用）；营销触达 `channel/real/`（腾讯云短信 TC3、阿里云短信 RPC V1、企业微信应用消息 + 群机器人），排在模拟通道前；本地假服务契约测试 34 个；pay 86 / marketing 74 端到端模拟模式通过
  - 剩余：支付宝分账回退（退款带 refund_royalty_parameters）；对账单自然日与营业日口径转换；会员营销走企业微信"客户联系"；拿到真实账号后各做一次 1 分钱 / 单条冒烟

- [x] D4：零散缺口｜管理后台 `clock/tech`（技师自助：状态、排队位置、上下班 / 休息、我的钟报钟开始 / 结束、发起加钟、今日 / 本月业绩）；代理商门户"为名下品牌开店"（选 / 登记经营主体 + 开店表单，新增只读接口 `/platform/agent-portal/legal-entities`）；AI 日报生成方式 / 回退原因 / token 用量落库（存档表加列 + 只追加用量表 `moozu_report_ai_usage`，品牌级 `/report/ai-usage/summary`，门店级 `/report/ai/usage-list`，report/ai 页显示）；次卡按商品 / 服务项目编号匹配（点单写账 SVC_PRODUCT、下钟写账 CLOCK_ITEM，卡种 entries.refs，次数池 item_refs，编号优先、名称兼容，后台卡种页可选商品 / 服务项目）；网关真实驱动 `relay.ModbusTCP`、`printer.TCP`（9100）｜Flyway `V4.2.0`、`V4.2.1`（无新菜单）

- [x] E3：门店网关离线扩展到钟房与点单｜后端：租约守卫前缀扩到钟房营业与点单 / 呼叫写接口（配置项），顾客直连写入经交易扩展点 `StoreLeaseWriteGuard`（网关心跳新鲜放行、断网拒绝）；离线重放新增 9 种命令（派钟 / 上钟 / 加钟发起与确认 / 下钟 / 排钟 / 点单 / 呼叫 / 呼叫完成，`EdgeStoreOpsReplayer`，按网关业务时间与幂等键，派钟按网关选定技师与派钟类型，点单不重打出品单）；网关 `gateway/`：本地 SQLite 钟单 / 加钟 / 点单 / 呼叫 / 技师队列 / 目录缓存，与云端同路径的最小接口子集（在线用调用方令牌转发、断网本地处理），本地计时到点提醒，离线出品单本地打印，加钟本地确认码 + 店内确认页，在线时镜像云端未结会话明细，重放后回填云端编号｜验收：`go test ./...`（含离线钟房与点单重放）、edge / clock / service 测试、`backend/scripts/e2e/offline_clock_service_e2e.py`、原 `offline_drill_e2e.py`
  - 剩余：真实设备上验证店内确认页（https 混合内容、店内证书）；技师端小程序加"网关地址"设置界面（现在只认本地存储 moozu.apiBase）；离线退钟（需离线授权码）；离线提成预估在网关显示；到点提醒推送到手表（现在是事件 + 打印）；顾客断网窗口内 4G 点单的自动对账

- [x] D2：多实例就绪 + 部署套件｜定时任务统一 Redis 分布式锁 `MoozuJobLock`（`moozu-framework-store`，SET NX PX + 续期 + 持有者校验释放 + lockAtLeast）：防飞单日终（全局 + 单店单营业日）、设备对账（门店锁 + 全量修正全局锁）、营销日任务（按品牌）、平台计费；设备长轮询事件队列改 Redis（`RedisDeviceEventStore` Lua 原子入队 / 取走）+ 跨实例唤醒（`RedisDeviceWakeBus` 发布订阅）；`deploy/`（后端 / Web Dockerfile 非 root、Nginx 模板、docker-compose 两实例 + demo PG/Redis + 备份容器、`.env.example`、`db/init-roles.sql`、`backup.sh` / `restore.sh`）、`application-prod.yaml`（密钥只读环境变量、debug / mock 全关、Quartz 集群、管理端口 48081 只暴露 health / info / prometheus）、actuator + Prometheus、日志滚动；`docs/DEPLOY.md`（上线清单 + 外部资料清单）｜验收：`MoozuJobLockTest` 10 项（两实例并发，Redis + 进程内）、`RedisPollingDeviceChannelTest` 3 项；两实例（48089 / 48093，moozu_d2，Redis 13）audit_report 59、marketing 74、device 72（设备 / 网关连另一实例）+ `multi_instance_check.py` 6 项；prod 配置启动；docker 构建 + compose 全栈健康；备份恢复演练
  - 剩余：镜像内从源码构建未在本机验证（沙箱容器无外网）；调试时钟仍是进程内（仅调试）；平台运营 `/platform/ops/billing/run` 手动出账未加锁（依赖出账幂等）
- [x] E4：已确认的小功能｜顾客自助结账（`trade.selfCheckout.enabled`，与店员开始结账同一套计价、幂等互斥，小程序账单页按钮）；超时转加钟（`clock.overtime.offerExtension`，系统邀请 → 确认码 + 订阅消息 / 包房页确认，按加钟计费，不确认不收费）；代理商门户登记设备（`/platform/agent-portal/device/*` + 后台页 `platform/agentDevice`）；收银对账跨零点（营业日 = 通道自然日区间，合并相邻两天）
  - 剩余：自助结账接入网关离线租约守卫（如需要，与 E3 一起）；超时邀请的钟数 / 有效期是否单独配置待产品确认

- [x] E2：上线前安全审查｜报告 `docs/security-review.md`（问题清单 + 修复状态 + 依赖漏洞 + 上线清单）；修：启动安全闸（默认 local 配置 / 调试开关 / 模拟登录 / 开发密钥 / 种子演示账号）、URL 编码路径绕过租户越权与代登录 / 订阅 / 租约守卫、网关本地接口口令、访问日志脱敏、actuator 收紧｜验收：`security_e2e.py` 11 项 + platform / offline_drill / store_isolation / trade_concurrency / device / app / service 回归，隔离与改动模块测试、`gateway go test`
  - 剩余：网关 Go 工具链升级、前端运行时依赖升级（D4 合入后）、网关一机一证（替代明文员工令牌与共享租约密钥）、幂等重放校验请求内容

- [x] G1：网关断网店内扫码点单凭证（安全审查 S13）｜顾客在线扫包房码时云端用本店网关设备密钥派生子密钥签发 `offlinePass`（租户 / 门店 / 网关 / 会话 / 包房 / 过期），网关 `/local/guest/order` 要求 `X-Guest-Pass` 并验签、过期、门店、包房、会话；Java / Go 共享测试向量；小程序接口层｜验收：`go test ./...`、device / app 单测、`offline_clock_service_e2e.py` 56、`app_e2e.py` 81
  - 剩余：顾客端断网点单界面与店内网关地址下发（G2 已做）
- [x] G2：断网顾客点单界面（全自动）｜网关随设备通道上报店内私网地址、进包房下发；在线点单遇门店断网自动改走网关（小程序直连、H5 跳网关内嵌点单页），同一幂等键不重复；断网后才开台的房发包房级凭证；无 4G 用包房桌贴码；Flyway V4.7.0｜验收：Go 39、device / app / edge 单测、`offline_clock_service_e2e.py` 68、`app_e2e.py` 87、H5 冒烟 10
- [x] G3：出品单不重复打印 + 断网呼叫走店内网关｜云端出品单经设备通道下发网关打印（确认 / 轮询时重发），网关按点单幂等键 + 档口去重（两种先后顺序）；顾客断网呼叫凭断网凭证经网关、同房 60 秒合并、员工经网关呼叫列表 / 呼叫单收到，恢复后重放；小程序 / H5 自动切换｜验收：Go 44、device / service 单测、`offline_clock_service_e2e.py` 86、`app_e2e.py` 87、`service_e2e.py` 69、H5 冒烟 16
- [x] I2：包房二维码打印页｜包房码 + 断网码 + 店内 Wi-Fi 印在一张贴纸，四种纸张；换码、自动提示重打；Flyway V5.1.0、菜单 901980–901982｜验收：`room_code_e2e.py` 54、打印 PDF 逐码解码
- [x] H2：断网员工界面 + 自动切换｜网关 `/staff/` 员工页（签名凭证、逐项权限、操作人带到云端）；后台 / 技师端 / 手表断网自动转过去、恢复同步后自动返回
- [x] I1：顾客小程序自助预订｜小程序选门店 / 日期 / 人数 / 时间 / 房型自助预订、付定金、取消，系统自动确认、分房、提醒、释放、退款；规则 18 项进确认单（默认关）；定金走收银统一通道；开始结账自动抵扣定金
  - 剩余：真实微信支付 / 订阅消息 / 真机联调；门店经纬度（一键导航）；默认值待用户确认（PRODUCT-DECISIONS 第九节）
- [x] H1：断网收银底层｜网关镜像云端全部未结会话、断网按已发布规则计价、定金抵扣、重放差异按店内实收入账并进对账 / 异常

- [x] E1：容量压测与性能优化｜压测脚本 `backend/scripts/perf/`、报告 `docs/perf-report.md`；修房态 N+1、计价引擎重复编译、两个缺失索引（V4.5.0）；单实例 75 店稳定（原约 25 店）
  - 剩余（建议，待主线决定）：芋道 SQL 解析缓存深拷贝、RLS set_config 往返、门店 / 配置 / 套餐缓存、轮询改推送、读写分离与按营业日分区

## 不做的事
- 前端管理后台：前台核心页（房态、收银台、地图编辑器）+ A1 / A2 管理页面（均已完成）
- 不启用芋道的商城、ERP、CRM、BPM、AI、IoT 等模块
- 不上 K8s、分析库、Kafka
