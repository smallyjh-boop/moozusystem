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

- [x] T10：管理后台前端 + 楼层地图后端｜`moozu-module-store/service/map`（地图草稿 / 发布、员工版与顾客版、定位码、方格草稿生成、房态聚合）、Flyway `V2.9.0`（菜单 900600–900622）、`frontend/admin`（芋道 vue3 前端裁剪；门店切换、房态 列表/网格/地图、收银台、地图编辑器）｜验收：`backend/scripts/e2e/floor_map_e2e.py` 56 项、`pnpm build`、Playwright 冒烟 `frontend/admin/smoke/smoke.cjs`
  - 剩余：待清洁 / 预订状态与呼叫、即将到钟、设备离线等叠加标记（等钟房、预订、设备模块）；房态实时推送（WebSocket）替代轮询；顾客小程序 app-api（顾客版地图、定位码"你在这里"）；地图 JSON 进对象存储 + 签名地址 + 网关缓存；编辑器底图上传、多边形编辑、按位置自动重算指引、定位码画布摆放；门店 / 包房 / 员工 / 配置等管理页面（V2.0–V2.5 菜单的 component 还没有对应页面）；后端 V1 基线里商城、ERP 等菜单在前端无页面（菜单数据待清理）

## 不做的事
- 前端只做管理后台的前台核心页（房态、收银台、地图编辑器），其余管理页面后补
- 不启用芋道的商城、ERP、CRM、BPM、AI、IoT 等模块
- 不上 K8s、分析库、Kafka
