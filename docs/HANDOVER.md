# 交接记录（每次会话结束更新，下次新会话只读这里）

## 最后更新
2026-12-10

## 当前状态
- 已完成：
  - 架构方案 v2（`docs/architecture-evaluation.md`），用户已全部确认
  - T1a–T1c：芋道 master-jdk25（SB 4.1.2）底座导入、裁剪、Flyway、启动与登录验证
  - T1d：门店层级（经营主体→门店→区域→楼层→包房→客位）、门店员工、全局身份（手机号 AES-GCM + 盲索引）、store_id 强制隔离；端到端验收 15 项通过
  - T3：交易核心 `moozu-module-trade`：开台会话 + 占用段（唯一索引防重复占用）、转房/并房、账单明细只追加 + 冲销、结账锁单、AA 并发防超付、储值条件扣减 + 流水 + 幂等、每日对账；并发验收 30 项通过
  - T4：规则引擎原型（`rules-poc/`），Java/Go 45 条用例一致
  - T6：门店离线演练（租约制）：`moozu-module-edge`（门店租约 + fencing token、交易写入租约守卫拦截器、网关离线命令重放、离线日报、交易表 origin 来源标记）+ Go 网关原型 `gateway-poc/`（SQLite、单调时钟锚定云端时间、UUIDv7、命令日志哈希链）；演练 `backend/scripts/e2e/offline_drill_e2e.py` 44 项通过，详见 `gateway-poc/README.md`
- 进行中：
  - T5：实时与设备原型（`realtime-poc/`，子代理压测中，未提交）
  - T1e：PostgreSQL 评估（子代理，报告写到 `docs/eval-postgresql.md`）
- 下一步：
  1. 合入 T2（子代理在独立工作树做隔离测试框架和 CI）
  2. T7 门店迁移演练；T6 遗留：4G 下单改排队转发、一机一证、两级租约、epoch 校验进事务（`gateway-poc/README.md` 第 6 节）
  3. 房费接入规则引擎（把 rules-poc 的 Java 实现产品化）

## 已知问题 / 坑
- 构建必须 UTF-8 环境（芋道测试资源有中文文件名）：`export LC_ALL=C.UTF-8 LANG=C.UTF-8`
- 芋道种子数据含示例云密钥，已清除；以后合入上游 SQL 要先扫密钥（GitHub 推送保护会拦）
- Flyway 关闭了占位符替换（种子数据里有 `${...}`）
- 改过 V1 基线后本地库要重建（校验和变化）
- 唯一键带 `deleted`（bit）：同一键逻辑删除两次会冲突，芋道同样的问题，后续统一改为删除时间戳
- 雪花 ID 的 workerId 目前用 MyBatis Plus 默认算法，多节点部署前要显式配置
- 原型压测会占满临时端口，可能抢到 48080：已用 `sysctl -w net.ipv4.ip_local_reserved_ports=48080` 规避（容器重启需重设）
- PG 的 V2 脚本还没写，等 T1e 结论
- Flyway 版本：V2.2.0 由主线占用，T6 用 V2.3.0（`V2.3.0__moozu_edge.sql`）；已跑过 V2.3.0 但没有 V2.2.0 的库（如演练库 moozu_t6）合入主线后会报乱序，直接删库重建
- 交易写接口（`/admin-api/trade/**` 的 POST）现在经过租约守卫：门店租约在网关且未过期时，非网关来源返回 1_102_000_000；网关来源必须带签名与当前 fencing token
- 演练后端要单独起实例（48082、库 moozu_t6、主从数据源都要改、Redis 库 6），用 `backend/scripts/e2e/start_offline_drill_server.sh`；jar 复制改名后启动，避免别人 `pkill -f yudao-server.jar` 误杀
- application-local.yaml 的 slave 数据源也指向 ruoyi-vue-pro，单独起实例时必须一起覆盖
- 芋道 LocalDateTime 序列化按 JVM 默认时区转毫秒，`*_utc` 列在非 UTC 时区的 JVM 上会偏移；演练用 `-Duser.timezone=UTC`
- trade_concurrency_e2e 在 48082 上跑了 7 次，第 1 次（紧接离线演练之后）步骤 1 的 30 并发开台出现 Druid 连接池耗尽（maxActive 20）+ 占用唯一键锁等待超时（一个开台事务卡 60 秒），其余 6 次全部通过；原因未查清（疑似事务内再取连接 / 芋道异步缓存刷新），需要专门复现

- 交易模块的加单/转房/并房先对账单头做 `status='OPEN'` 条件更新（同一行锁），与结账互斥；这是唯一会锁单头的高频操作，晚高峰单张账单并发很低，可接受
- 储值消费用 `SELECT ... FOR UPDATE` 加锁读后再条件扣减（REPEATABLE READ 下普通读会读到快照，不能用于重试计算）
- 时间列 `*_utc` 用 UTC 的 LocalDateTime（避免 JDBC serverTimezone 换算）

## 重要决定（以及原因）
- 自有模块 artifactId 用 `moozu-` 前缀、包名沿用 `cn.iocoder.yudao.*`：芋道按 base-package 扫描
- store_id 用第二个 TenantLineInnerInterceptor 实现，只作用于继承 StoreBaseDO 的表；缺上下文报错不跳过；实体 storeId 不参与写入
- 门店本身（moozu_store）是品牌级表；门店访问 = 门店属于当前租户 且（有 store:store:all 或是有效门店员工）
- 全局身份表是平台级（@TenantIgnore），关联表列名用 link_tenant_id 避免被租户拦截器改写
- 门店租约：epoch 即 fencing token，每次易主（获取 / 交还 / 收回）+1，到期一律用数据库时间判断；过期后不能续约只能重新获取；收回为惰性（读时条件更新）；离线重放用网关估算的业务时间（TradeClock.callAt），网关会话引用 = 开台幂等键

## 本次改动的文件
- `backend/`：底座、Flyway 脚本（V1 基线、V2 门店）、moozu-framework-store、moozu-module-store、`scripts/e2e/`
- `backend/moozu-module-trade/`、Flyway V2.1.0、`backend/scripts/e2e/trade_concurrency_e2e.py`
- `rules-poc/`、`CLAUDE.md`、`docs/PLAN.md`、`.claude/`
- T6：`backend/moozu-module-edge/`、Flyway V2.3.0、`moozu-module-trade`（TradeClock.callAt、TradeOrigin、origin 字段）、`application-local.yaml`（moozu.edge）、`backend/scripts/e2e/offline_drill_e2e.py`、`start_offline_drill_server.sh`、`gateway-poc/`
