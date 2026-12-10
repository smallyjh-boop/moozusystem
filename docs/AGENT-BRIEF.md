# 并行开发子任务的通用规则（每个子任务开工前必读）

1. 先读 CLAUDE.md（规范必须遵守）、docs/HANDOVER.md、docs/PLAN.md、docs/BUILD-ROADMAP.md（你的 Flyway 区间、菜单 id、端口、库名、Redis 库在这里）、docs/architecture-evaluation.md 相关章节。
2. 在自己的 git 工作树里开发，完成后 `git commit`（中文 `feat: ...`，末尾两行：`Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>` 和 `Claude-Session: https://claude.ai/code/session_01Y8jNG8Maa5oLGpzZMkFktb`），**不要 push**。
3. 新后端模块：`backend/moozu-module-<名>`，加进 backend/pom.xml、backend/yudao-server/pom.xml、.github/workflows/backend-ci.yml 两条命令的 -pl 列表。类名不要和芋道已有 bean 撞名（先 grep）。
4. Flyway：只写 PostgreSQL，放 `backend/yudao-server/src/main/resources/db/migration/postgresql/`，**只能用分配给你的版本区间**；门店级表 tenant_id + store_id；索引以 tenant_id 开头；唯一索引部分索引 `WHERE deleted = 0`；**带 tenant_id 的新表必须 `SELECT moozu_enable_tenant_rls('表名');`**；表和列写 `COMMENT ON`；菜单只用分配给你的 id 段。
5. 外部依赖一律"接口 + 模拟实现"，模拟实现要能在端到端里驱动（例如模拟支付回调接口仅在 `moozu.debug.*` 开关打开时加载、仅平台超管可调）。
6. 测试：单元测试；涉及门店级表的做 H2 交叉隔离（H2 建表脚本在 backend/moozu-module-store/src/test/resources/sql/create_tables.sql，或你模块自己的 test 资源）；隔离白名单（backend/moozu-framework-store/src/test/resources/isolation-allowlist.txt）与 ArchUnit、建表规范测试必须通过；资金类功能必须有并发测试。
7. 端到端：`backend/scripts/e2e/<名>_e2e.py`，仿照 trade_concurrency_e2e.py；BASE_URL 用环境变量指向你的端口。
8. 运行环境（避免与并行任务冲突）：
   - PostgreSQL 16 本机已运行。建你的库：`su postgres -c "psql -c \"CREATE DATABASE <库> OWNER moozu_owner TEMPLATE template0\""`，再对该库执行 backend/scripts/db/init-postgres.sql 里 `\c` 之后的 GRANT / ALTER DEFAULT PRIVILEGES / CREATE EXTENSION 语句（角色已存在）。
   - 启动后端参考 backend/scripts/e2e/start_offline_drill_server.sh 的覆盖参数（主/从/平台数据源 URL、spring.flyway.url、server.port、spring.data.redis.database）；jar 复制改名再启动；结束时停掉你启动的所有进程。
   - 只用分配给你的端口、库、Redis 库；不要碰 48080、库 moozu、moozu_t6，不要 `pkill -f yudao-server.jar`。
   - 构建：`export LC_ALL=C.UTF-8 LANG=C.UTF-8 JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64`，可以 `mvn -B -q install -DskipTests`。
   - 本机 4 核，有多个任务并行：不要开超过 1 个后端进程，压测规模适中。
9. 完成后更新 docs/HANDOVER.md、docs/PLAN.md（新增条目）、CLAUDE.md 目录说明（新模块一行、新命令）。
10. 最后简洁中文汇报：做了什么、测试与端到端结果、关键设计、需要主线注意的合并点、待产品确认的规则、未完成项。
11. 前几批踩过的坑（必须避开）：
   - `@Resource` 按字段名先匹配 bean：字段名不要和其他模块的 bean 同名（如 deviceMapper、billMapper、reconcileService 都撞过，导致整个服务起不来）；新模块字段名加模块前缀，合并前全局 grep。
   - 临时文件、jar 副本放 scratchpad 时用你任务字母做前缀（多个任务共用一个 scratchpad，会互相覆盖）。
   - 新库要 `CREATE EXTENSION IF NOT EXISTS btree_gist;`（钟房排他约束需要，用 postgres 超级用户在库内执行）。
   - 建表列名不要以 key / index / unique / check 开头（隔离扫描器会误判为索引）。
   - 多个任务共用 ~/.m2：打服务包用 `mvn -q -B package -pl yudao-server -am -DskipTests`，别依赖 ~/.m2 里别人装的 moozu 模块。
   - 错误码区间：门店 1_100、交易 1_101、edge 1_102、钟房 1_103、会员 1_106、点歌 1_108、平台 1_130、设备 1_131；第 3 批：L 1_110、M 1_111、N 1_112、O 1_113。
   - 改交易模块（BillService 等）尽量只加扩展点 / 新类，少改已有方法；交易不得依赖你的新模块（反过来依赖，或用扩展点接口）。
   - 本地开发配置 `moozu.platform.entitlement.unsubscribed-policy: ALLOW`；新功能如属于套餐功能键（marketing、ai-report 等），控制器加 `@RequireFeature`。
12. 界面语言（用户决定，2026-12-10）：**所有界面**（管理后台、小程序顾客端 / 技师端、手表、外壳 App、以后新增的）只做中文，需要时加英文；**不做泰语**。已有的泰语文案保留不删、不再补全（小程序泰文缺键运行时回退英文，`pnpm i18n:check` 只检查中英）。
13. 新增 moozu 菜单（id >= 900000）的 Flyway 脚本，末尾必须加 `SELECT moozu_grant_new_menus_to_packages();`（V3.9.2）：否则已开通品牌的套餐和品牌管理员看不到新页面 / 新按钮。
