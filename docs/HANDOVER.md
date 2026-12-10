# 交接记录（每次会话结束更新，下次新会话只读这里）

## 最后更新
2026-12-10

## 当前状态
- 已完成：
  - 架构方案 v2（`docs/architecture-evaluation.md`），用户已全部确认
  - T1a–T1c：芋道 master-jdk25（SB 4.1.2）底座导入、裁剪、Flyway、启动与登录验证
  - T1d：门店层级（经营主体→门店→区域→楼层→包房→客位）、门店员工、全局身份（手机号 AES-GCM + 盲索引）、store_id 强制隔离；端到端验收 15 项通过
  - T4：规则引擎原型（`rules-poc/`），Java/Go 45 条用例一致
  - T2：隔离自动化防线（`.github/workflows/backend-ci.yml`）：缺上下文即报错测试、Mapper SQL 静态扫描 + 逃生口白名单、Flyway 建表规范、ArchUnit、H2 跨租户跨门店交叉测试
- 进行中：
  - T5：实时与设备原型（`realtime-poc/`，子代理压测中，未提交）
  - T1e：PostgreSQL 评估（子代理，报告写到 `docs/eval-postgresql.md`）
- 下一步：
  1. T3：交易核心（开台会话、追加明细账单、储值账本）

## 已知问题 / 坑
- 构建必须 UTF-8 环境（芋道测试资源有中文文件名）：`export LC_ALL=C.UTF-8 LANG=C.UTF-8`
- 芋道种子数据含示例云密钥，已清除；以后合入上游 SQL 要先扫密钥（GitHub 推送保护会拦）
- Flyway 关闭了占位符替换（种子数据里有 `${...}`）
- 改过 V1 基线后本地库要重建（校验和变化）
- 唯一键带 `deleted`（bit）：同一键逻辑删除两次会冲突，芋道同样的问题，后续统一改为删除时间戳
- 雪花 ID 的 workerId 目前用 MyBatis Plus 默认算法，多节点部署前要显式配置
- 原型压测会占满临时端口，可能抢到 48080：已用 `sysctl -w net.ipv4.ip_local_reserved_ports=48080` 规避（容器重启需重设）
- PG 的 V2 脚本还没写，等 T1e 结论

- 新增 @TenantIgnore / @StoreIgnore / @InterceptorIgnore / executeIgnore / setIgnore(true)、手写 SQL 缺 tenant_id/store_id 条件、动态拼接 SQL，必须登记 `backend/moozu-framework-store/src/test/resources/isolation-allowlist.txt`（类#方法 理由），否则 CI 失败；删代码要同步删条目
- 新表规范由 `MigrationConventionTest` 检查（V2+）；平台级表登记 `schema-conventions.txt` 或表注释写"平台级"
- 新增 moozu-module-* 要加进 CI 的 `-pl` 列表（ArchUnit 只扫已编译的 moozu 模块）
- 芋道原有风险（T2 发现，未改上游）：TenantContextHolder 会被新线程继承（普通线程池可能串租户，如 CacheUtils 异步刷新）；实体显式 tenantId 会进 INSERT/UPDATE（越过上下文，已用 ArchUnit 禁止 moozu 模块 setTenantId、VO 带 tenantId）；SmsCodeDO 表有 tenant_id 却 @TenantIgnore；FileDO 不分租户；@TenantIgnore 接口未带租户头时整请求忽略租户；@InterceptorIgnore(tenantLine) 会同时关掉门店拦截器

## 重要决定（以及原因）
- StoreContextHolder 关闭"随新线程继承"（只经 TtlRunnable/TtlExecutors 显式传递），防止线程池工作线程永久带上某门店或 ignore=true；StoreDatabaseInterceptor 不缓存"表未注册"的结论
- 自有模块 artifactId 用 `moozu-` 前缀、包名沿用 `cn.iocoder.yudao.*`：芋道按 base-package 扫描
- store_id 用第二个 TenantLineInnerInterceptor 实现，只作用于继承 StoreBaseDO 的表；缺上下文报错不跳过；实体 storeId 不参与写入
- 门店本身（moozu_store）是品牌级表；门店访问 = 门店属于当前租户 且（有 store:store:all 或是有效门店员工）
- 全局身份表是平台级（@TenantIgnore），关联表列名用 link_tenant_id 避免被租户拦截器改写

## 本次改动的文件
- `backend/`：底座、Flyway 脚本（V1 基线、V2 门店）、moozu-framework-store、moozu-module-store、`scripts/e2e/`
- `rules-poc/`、`CLAUDE.md`、`docs/PLAN.md`、`.claude/`
