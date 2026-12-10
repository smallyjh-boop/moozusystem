# 开发计划（由 /plan 生成，/go 逐条执行）

## 目标
完成架构方案第 17 节的"动手前验证"，任何一项不通过就回到方案调整。

## 任务清单
- [x] T1a：导入芋道 `master-jdk25`（Spring Boot 4.1.2）并裁剪到 system + infra｜`backend/`｜验收：编译通过
- [x] T1b：接入 Flyway，芋道建表脚本作为 V1 基线｜`backend/yudao-server`｜验收：空库启动自动建表
- [x] T1c：启动服务，管理员登录接口可用｜验收：`/admin-api/system/auth/login` 返回 token
- [x] T1d：新建 `moozu-framework-store` + `moozu-module-store`：经营主体、门店、区域、楼层、包房、客位；`store_id` 强制上下文；全局身份表｜验收："平台开通品牌 → 品牌建门店 → 店长只看本店"跑通
  - 剩余：全局身份的登录接入（小程序登录时查目录 → 找到全局账号 → 进入品牌）；PG 版 V2 脚本（等 T1e 结论）
- [ ] T1e：评估 PostgreSQL（行级安全做租户隔离第二道防线）｜验收：结论写入架构方案
- [x] T2：租户、门店隔离测试框架 + Mapper SQL 静态扫描，接入 CI｜验收：故意漏租户条件的用例被拦下
  - 遗留：上游风险点（TenantContextHolder 随线程继承、实体 tenantId 覆盖上下文、SmsCodeDO、文件不分租户）待决定是否打补丁
- [ ] T3：交易核心：开台会话、转房并房、追加明细账单、储值条件扣减、幂等重放、每日对账｜验收：并发测试通过
- [x] T4：规则引擎原型（CEL + 决策表，Java/Go 一致）｜`rules-poc/`｜验收：45 条共享用例两边一致
- [ ] T5：实时与设备原型（NATS + 设备影子 + WebSocket 压测）｜`realtime-poc/`｜验收：压测报告
- [ ] T6：离线演练：网关断网 + 顾客 4G 下单，验证租约制
- [ ] T7：门店迁移演练：一家门店迁到另一租户，出余额核对报告

## 不做的事
- 不做前端界面（验证阶段只做接口）
- 不启用芋道的商城、ERP、CRM、BPM、AI、IoT 等模块
- 不上 K8s、分析库、Kafka
