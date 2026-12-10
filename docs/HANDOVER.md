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
- 进行中：
  - T5：实时与设备原型（`realtime-poc/`，子代理压测中，未提交）
  - T1e：PostgreSQL 评估（子代理，报告写到 `docs/eval-postgresql.md`）
- 下一步：
  1. 合入 T6 离线演练（子代理在独立工作树做，Flyway 用 V2.3.0）
  2. 等用户决定数据库（MySQL / PostgreSQL）；若选 PG，所有 V2.x 迁移脚本补 PG 版并加 RLS

## 已知问题 / 坑
- 构建必须 UTF-8 环境（芋道测试资源有中文文件名）：`export LC_ALL=C.UTF-8 LANG=C.UTF-8`
- 芋道种子数据含示例云密钥，已清除；以后合入上游 SQL 要先扫密钥（GitHub 推送保护会拦）
- Flyway 关闭了占位符替换（种子数据里有 `${...}`）
- 改过 V1 基线后本地库要重建（校验和变化）
- 唯一键带 `deleted`（bit）：同一键逻辑删除两次会冲突，芋道同样的问题，后续统一改为删除时间戳
- 雪花 ID 的 workerId 目前用 MyBatis Plus 默认算法，多节点部署前要显式配置
- 原型压测会占满临时端口，可能抢到 48080：已用 `sysctl -w net.ipv4.ip_local_reserved_ports=48080` 规避（容器重启需重设）
- PG 的 V2 脚本还没写，等用户对 T1e 结论拍板
- "0 时长不收低消"、"赠送从最后一段扣"、"转房低消取各段最大"是规则原型自定的业务约定，待产品确认

- 交易模块的加单/转房/并房先对账单头做 `status='OPEN'` 条件更新（同一行锁），与结账互斥；这是唯一会锁单头的高频操作，晚高峰单张账单并发很低，可接受
- 储值消费用 `SELECT ... FOR UPDATE` 加锁读后再条件扣减（REPEATABLE READ 下普通读会读到快照，不能用于重试计算）
- 时间列 `*_utc` 用 UTC 的 LocalDateTime（避免 JDBC serverTimezone 换算）

- 门店迁移用 JDBC 直接执行（平台级、跨租户），每条 SQL 显式带 tenant_id/store_id；这是隔离白名单里需要登记的用法

- 新增 @TenantIgnore / @StoreIgnore / @InterceptorIgnore / executeIgnore / setIgnore(true)、手写 SQL 缺 tenant_id/store_id 条件、动态拼接 SQL，必须登记 `backend/moozu-framework-store/src/test/resources/isolation-allowlist.txt`（类#方法 理由），否则 CI 失败；删代码要同步删条目
- 新表规范由 `MigrationConventionTest` 检查（V2+）；平台级表登记 `schema-conventions.txt` 或表注释写"平台级"
- 新增 moozu-module-* 要加进 CI 的 `-pl` 列表（ArchUnit 只扫已编译的 moozu 模块）
- 芋道原有风险（T2 发现，未改上游）：TenantContextHolder 会被新线程继承（普通线程池可能串租户，如 CacheUtils 异步刷新）；实体显式 tenantId 会进 INSERT/UPDATE（越过上下文，已用 ArchUnit 禁止 moozu 模块 setTenantId、VO 带 tenantId）；SmsCodeDO 表有 tenant_id 却 @TenantIgnore；FileDO 不分租户；@TenantIgnore 接口未带租户头时整请求忽略租户；@InterceptorIgnore(tenantLine) 会同时关掉门店拦截器

- 有 store_id 列的表必须是门店级实体（隔离规范）；品牌级/平台级表里表示"某门店"的列不能叫 store_id（如 occurred_store_id、migrated_store_id）
- 隔离扫描器的建表模型支持 RENAME COLUMN；H2 测试建表脚本 `moozu-module-store/src/test/resources/sql/create_tables.sql` 要跟 Flyway 同步维护

## 重要决定（以及原因）
- StoreContextHolder 关闭"随新线程继承"（只经 TtlRunnable/TtlExecutors 显式传递），防止线程池工作线程永久带上某门店或 ignore=true；StoreDatabaseInterceptor 不缓存"表未注册"的结论
- 自有模块 artifactId 用 `moozu-` 前缀、包名沿用 `cn.iocoder.yudao.*`：芋道按 base-package 扫描
- store_id 用第二个 TenantLineInnerInterceptor 实现，只作用于继承 StoreBaseDO 的表；缺上下文报错不跳过；实体 storeId 不参与写入
- 门店本身（moozu_store）是品牌级表；门店访问 = 门店属于当前租户 且（有 store:store:all 或是有效门店员工）
- 全局身份表是平台级（@TenantIgnore），关联表列名用 link_tenant_id 避免被租户拦截器改写

## 本次改动的文件
- `backend/`：底座、Flyway 脚本（V1 基线、V2 门店）、moozu-framework-store、moozu-module-store、`scripts/e2e/`
- `backend/moozu-module-trade/`、Flyway V2.1.0、`backend/scripts/e2e/trade_concurrency_e2e.py`
- `rules-poc/`、`CLAUDE.md`、`docs/PLAN.md`、`.claude/`
