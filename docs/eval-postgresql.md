# 评估：交易库从 MySQL 8 换成 PostgreSQL（重点：RLS 作为租户隔离第二道防线）

日期：2026-12-10 ｜ 对应架构方案第 12、14 节 ｜ 实测环境：本机 PostgreSQL 16.15（apt），4 vCPU / 15 GB，**与主线 MySQL、Redis、realtime-poc 等进程共用机器**（性能数字噪声大，只看相对关系）

所有改动都在副本 `/tmp/claude-0/s/551103640926/scratchpad/pg-eval/backend` 中完成，服务端口 48081、独立 Redis 6380；主线 `backend/` 和 MySQL 库没有动过。

---

**决定（2026-12-10）**：用户采纳，已切换到 PostgreSQL 16，moozu 业务表开启 RLS（实现见 `moozu-framework-store` 的 `core/rls/` 与迁移 V2.4.2）。

## 1. 结论

**推荐 PostgreSQL 16+，但有前提条件（见下）。理由一句话：现在还没有业务数据，切换成本很低。芋道在 PG 上只改 1 处依赖、修 1 处种子数据就能跑起来，RLS 原型能挡住"绕过拦截器"这类漏洞，而且不泄漏、开销小。同时 PG 的部分唯一索引、排他约束、事务内 DDL 正好对应第 6 节"钱和占用的正确性"里最难的两条约束。MySQL 做不到这些，只能靠应用层自律。**

前提（任何一条不满足就留在 MySQL，按第 7 节补应用层措施）：
1. 团队（或运维外包）接受 PG 运维；大陆用阿里云 RDS PostgreSQL，海外用 Aurora PostgreSQL（两边都是标准托管产品）。
2. 主线**立即**停止只写 MySQL 的迁移脚本。主线已经有 `V2.0.0__moozu_store.sql`、`V2.1.0__moozu_trade.sql` 两个只有 MySQL 版的脚本，越晚切成本越高。
3. 接受"芋道上游以 MySQL 为主、PG 是二等公民"。我们本来就是一次性 fork、只挑安全修复合入，这条影响有限，但每次合入都要在 PG 上回归。

RLS 是**第二道**防线，不代替第一道。无论选哪个库，第 7 节里"拦截器缺租户上下文时直接抛错"等应用层措施都要做。

---

## 2. 实测结果

### 2.1 芋道在 PG 上启动（任务 1）——通过

| 项 | 结果 |
|---|---|
| Flyway 用 PG 基线建表 | 通过：V1.0.0 + V1.0.1（quartz）约 1.0 秒完成，61 张表、48 个序列 |
| 启动 | 通过：约 13–16 秒（`Started YudaoServerApplication`） |
| 管理员登录 `POST /admin-api/system/auth/login`（tenant-id: 1, admin/admin123） | 通过：返回 accessToken |
| 冒烟（岗位增改删分页、部门、用户创建、角色、菜单、权限信息、通知、字典、配置、租户、登录/操作日志、文件配置、定时任务、代码生成读库表、邮箱账号） | 全部 `code:0`。逻辑删除写入 `deleted=1` 正常 |
| 新建租户（`/system/tenant/create`，内部用 `TenantUtils.execute` 在事务里切换租户） | 修完种子数据坑（2.1 第 3 条）后通过，新租户 173 的管理员能登录并增删部门、通知 |
| id-type | `id-type: NONE` 由 `IdTypeEnvironmentPostProcessor` 按 JDBC URL 自动改为 `INPUT`，主键取 `@KeySequence` 序列，**不用改配置** |
| `@KeySequence` 审计 | 95 处注解全部有对应序列。只有 `OAuth2RefreshTokenDO` 误用了 `system_oauth2_access_token_seq`（上游复制粘贴错误，两张表共用一个序列，无害） |
| Quartz（PG 委托类） | **未测**：local profile 排除了 Quartz 自动配置。代码会自动设置 `PostgreSQLDelegate` |

**遇到的坑：**
1. **PG 驱动没打进 jar**：`org.postgresql:postgresql` 在 `yudao-spring-boot-starter-mybatis` 里是 `optional`，启动报 `java.sql.SQLException: org.postgresql.Driver`。要在 `yudao-server/pom.xml` 显式引入。
2. **Druid 校验 SQL**：`validation-query: SELECT 1 FROM DUAL` 依赖 `dual` 表。PG 基线虽然会建这张表，但连接池初始化可能早于 Flyway，建议改成 `SELECT 1`。
3. **种子数据：租户序列起点冲突（PG 独有）**：PG 脚本的 `system_tenant_seq START 167`（= max(id)+1），但种子里残留 tenant_id 167–172 的角色和用户；MySQL 脚本的 `AUTO_INCREMENT = 173`，所以 MySQL 没问题。PG 上新建租户会报"已经存在名为【租户管理员】的角色"。已用迁移脚本 `setval` 修正。另外对比了 48 个序列，有 32 个与 MySQL 的 AUTO_INCREMENT 不同，其余都是空表或无残留引用，不影响使用。
4. **基线脚本里夹着 `BEGIN; … COMMIT;`**：Flyway 在 PG 上把每个迁移包在一个事务里，于是出现 28 条警告 `there is already a transaction in progress`。中途的 `COMMIT` 会提前提交，**基线迁移因此失去原子性**（PG 的"DDL 可回滚"优势在基线这一个脚本上失效；我们自己写的脚本不受影响）。
5. **bit/boolean**：PG 基线把 MySQL 的 `bit(1)` 业务字段转成 `bool`，与 Java `Boolean` 一致；但 `deleted` 列是 `int2`。芋道逻辑删除用字面量 0/1，没出问题。**自定义 SQL 不能写 `deleted = false`**（PG 会报 `smallint = boolean` 运算符不存在）。
6. **JSON 列绑定**：芋道 JSON 字段在两个库里都存 `varchar`。如果我们自己的表（地图、配置）用 `jsonb`，JDBC `setString` 会报 `column "doc" is of type jsonb but expression is of type character varying`。实测在 URL 加 `stringtype=unspecified` 后正常；也可以写专用 TypeHandler。
7. **MySQL 专有 SQL**：system、infra 模块里没扫到 `FIND_IN_SET`、`ON DUPLICATE KEY`、反引号等写法。芋道 `SqlDialectUtils` 已经为 PG 写了 JSON、日期、FIND_IN_SET 的分支。
8. 控制器路由前缀：不在 `controller.admin` 包下的控制器没有 `/admin-api` 前缀，`@PermitAll` 只认方法级。这只影响探针接口，与 PG 无关。

### 2.2 RLS 原型（任务 2）——通过

**数据库侧**（迁移脚本，副本里的 `rlsmig/V1.0.2__rls_poc.sql`）：对 `system_post`、`system_dept`、`system_notice` 开启 RLS：

```sql
ALTER TABLE system_dept ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON system_dept
  USING      (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::bigint)
  WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::bigint);
```

变量没设或为空时，比较结果是 NULL，查询返回 0 行，即**默认拒绝**。角色分三个：
- `yudao_owner`：表的所有者，只给 Flyway 用（`spring.flyway.user`）。
- `yudao_app`：应用运行用，NOBYPASSRLS。通过 `ALTER DEFAULT PRIVILEGES` 自动获得新表的增删改查权限。
- `yudao_platform`：BYPASSRLS，挂成 dynamic-datasource 的 `platform` 数据源。

**应用侧注入点**：最终选择"**数据源 bean 的 CGLIB 代理 + JDBC 连接代理**"，没有用 MyBatis 拦截器或 Druid Filter。几个注入点的比较：

| 注入点 | 结论 |
|---|---|
| MyBatis 插件 | 覆盖不到 JdbcTemplate、手写 JDBC，也拿不到"归还连接"的时机。不选 |
| `DataSourceTransactionManager.prepareTransactionalConnection` | 能真正 SET LOCAL，但只覆盖 `@Transactional`，非事务语句漏掉。不单独用 |
| Druid Filter（`dataSource_getConnection` / `releaseConnection`） | 能拿到借出和归还的时机，但开了 PSCache 时 `prepareStatement` 命中缓存就不经过 Filter，无法处理"事务中途切换租户"，而且绑死 Druid。不选 |
| **包装 `dataSource` bean（DynamicRoutingDataSource）返回的连接** | 覆盖 MyBatis、JdbcTemplate、`@DS` 切换和事务。用 CGLIB 子类代理，bean 类型不变，芋道 `JdbcUtils.getBean(DynamicRoutingDataSource.class)` 不受影响。**选用** |

连接代理 `TenantRlsConnections` 的规则：
- 每次 `createStatement`/`prepareStatement`/`prepareCall` 之前，比较连接上已生效的值与 `TenantContextHolder`；不同时执行 `set_config('app.tenant_id', ?, is_local)`。
  - 事务中（autoCommit=false）`is_local=true`，即 **SET LOCAL**，提交或回滚后自动失效。
  - 非事务时设为会话级，并在 **close（归还连接池）时重置为空串**。
- `commit`/`rollback`/`setAutoCommit` 之后把已生效值标记为未知，下一条语句前重新设置。这样也覆盖了事务中途 `TenantUtils.execute(另一个租户)` 的情况。
- `@TenantIgnore` **不影响**会话变量。在 RLS 表上跨租户必须显式走平台数据源。

**验证结果**（探针接口全部带 `@TenantIgnore`，即 MyBatis 租户拦截器已失效）：

| 场景 | 开 RLS 前 | 开 RLS 后 |
|---|---|---|
| 手写 SQL `select tenant_id,count(*) from system_dept group by tenant_id`（header tenant-id: 1） | 看到租户 1/121/122/165 共 4 个租户 | 只看到租户 1（15 行） |
| 同上，tenant-id: 122 | 4 个租户 | 只看到租户 122（1 行） |
| `system_notice` 手写 SQL | 租户 1 和 121 | 只看到租户 1 |
| `@TenantIgnore` + `PostMapper.selectList()` | — | 只返回本租户的岗位 |
| 以租户 1 身份手写 INSERT 一行 tenant_id=122 | `inserted 1`（越权写成功） | `new row violates row-level security policy for table "system_post"` |
| 同一事务内先租户 1，`TenantUtils.execute(122)`，再回到 1 | 每一步都看到全部租户 | 1 → 122 → 1，每一步只看到对应租户 |
| 无租户上下文请求（`/guc`） | `depts: 18` | `guc: ""`，`depts: 0` |
| 平台数据源 `@DS("platform")`（BYPASSRLS） | 全部租户 | 全部租户（放行正常） |
| 正常业务接口（冒烟、新建租户、新租户增删部门/通知） | — | 全部正常 |

**平台跨租户放行**，两种做法都验证过：
- 专用 BYPASSRLS 角色作为 `platform` 数据源，用 `@DS("platform")`，已在应用里验证。
- 不用 BYPASSRLS：`CREATE POLICY platform_read ON t FOR SELECT TO rls_ops USING (true)`。已用 NOBYPASSRLS 角色在 psql 里验证能读全部 5 个租户（19 行），且可以限定为只读。托管云上主账号能否授予 BYPASSRLS **未验证**（AWS 文档说明 rds_superuser 不是真正的超级用户），所以**推荐这种基于策略的做法**，各云都能用。
- **不推荐**用"变量放行"（策略里加 `OR current_setting('app.bypass')='on'`）：任何能执行 SQL 的代码都能自己设置这个变量。同理，RLS 防的是"忘了加过滤条件"这类 bug，**防不了 SQL 注入**：注入者可以自己 `set_config('app.tenant_id', …)`。

**连接池复用泄漏测试**（`TenantRlsConnectionsPgTest`，真实 PG + Druid，5 个用例全部通过）：

| 用例 | 结果 |
|---|---|
| 非事务使用后归还；再从池里**绕过包装**直接拿同一个物理连接（backend pid 相同） | 变量已重置为空，查询 0 行 |
| 事务内 SET LOCAL；提交后在同一连接上检查 | 变量已失效；事务中途换租户后，下一条语句正确跟随 |
| 并发：16 线程、连接池上限 2、8000 次随机租户（含 20% 无租户、事务和非事务混合、随机提交或回滚） | **越权 0 次** |
| 反例：会话级 SET 不重置 | 下一个"无租户"使用者看到了租户 1 的 15 行，**确实会泄漏**，说明重置是必要的 |
| HTTP 层：应用连接池 `max-active=1`，8 并发、600 个混合请求（租户 1/122/165/无租户） | 全部请求复用同一个 backend pid，**越权 0 次** |

### 2.3 性能（任务 3）

数据：`perf_bill_norls` 与 `perf_bill_rls` 两张表内容相同，各 100 万行、200 个租户（每个 5000 行），索引 `(tenant_id, id)`。客户端 pgbench `-M prepared -c 4 -j 2 -T 8`，四种场景交替跑 5 轮，取 tps 中位数。

- A：无 RLS 表，不注入变量
- B：无 RLS 表，每个事务先执行一次 `set_config`
- C：RLS 表，注入变量，SQL 也带 `tenant_id = ?`（拦截器 + RLS 同时生效，即实际形态）
- D：RLS 表，注入变量，SQL 不带租户条件（只靠 RLS）

| 查询 | A 无 RLS | B 只注入变量 | C RLS + 条件 | D 只靠 RLS | C 相对 B |
|---|---|---|---|---|---|
| 按主键点查 | 51,580 | 29,518 | 27,890 | 31,185 | −6% |
| 租户内分页 top 20 | 45,181 | 27,248 | 26,378 | 26,850 | −3% |
| 租户内 count（5000 行） | 8,889 | 7,846 | 6,659 | 7,445 | −15% |

（单位 tps。同一场景 5 轮的最小值和最大值相差 20–40%，例如点查 C 是 23,928–34,081，波动区间与差值重叠。）

单线程 JDBC 微基准（借连接 + 1 条点查 + 归还，2 万次，本机回环）：

| 场景 | 每次耗时 |
|---|---|
| 不包装 | 31–39 µs |
| 包装，非事务（set + 查询 + 重置） | 87–112 µs |
| 包装，事务（SET LOCAL） | 116–135 µs |

**结论（实事求是）：**
- **RLS 策略本身的开销很小**：点查和分页与"只注入变量"相比差 0–6%，在噪声范围内；count 这类扫几千行的查询约 −5% 到 −15%。EXPLAIN 确认 `NULLIF(current_setting(...))::bigint` 能作为 Index Cond 走 `(tenant_id, id)` 索引；SQL 自带 `tenant_id = ?` 时只多一个 One-Time Filter。
- **真正的成本在"注入变量"多出的一次网络往返**：每次借连接多 1 次（事务内），非事务多 2 次（设置 + 归还时重置）。本机回环约 +50–80 µs；云上同可用区 RTT 通常 0.1–0.5 ms，**未测**。对单次请求只有几条 SQL 的业务影响有限，但批处理和高频小查询要注意。可以优化：非事务路径去掉"归还时重置"（因为下一条语句前一定会覆盖），以多一点泄漏面换掉一次往返；或者把读取路径尽量放进事务。
- 本机与其它进程共用，**绝对数值不能当作容量依据**。

### 2.4 顺带验证：PG 对第 6 节约束的直接支持

| 第 6 节要求 | PG（已在本机验证） | MySQL 8 |
|---|---|---|
| 一间包房同一时刻只有一个活动会话 | 部分唯一索引 `UNIQUE (tenant_id, room_id) WHERE status='active'`：第二个 active 会话被拒 | 没有部分索引。主线现在用"可空列 `active_room_id` + 唯一索引"变通，依赖应用在会话结束时把它置空 |
| 一个技师同一时段只有一个钟 | 排他约束 `EXCLUDE USING gist (tenant_id WITH =, tech_id WITH =, period WITH &&)`（需 btree_gist）：重叠时段被拒，相邻时段允许 | 没有等价物，只能加锁加应用层校验 |
| 逻辑删除 + 唯一键 | 部分唯一索引 `WHERE deleted = 0` | 主线 `uk_tenant_member_currency` 把 `deleted` 放进唯一键，同一组键只允许有一条已删除记录 |
| 迁移失败可回滚 | DDL 在事务内（芋道基线脚本除外，见 2.1 第 4 条） | DDL 隐式提交，失败的迁移会留下半成品 |

---

## 3. MySQL 8 与 PostgreSQL 对比（结合我们的需求）

| 维度 | MySQL 8 | PostgreSQL 16+ | 倾向 |
|---|---|---|---|
| 租户隔离 | 只能靠应用层（拦截器 + CI 扫描 + 交叉测试）。视图或存储过程方案和 ORM 配合差，不现实 | 应用层 + **RLS 数据库兜底**，实测可用、开销小。注意它防不了 SQL 注入 | PG |
| 交易约束（第 6 节） | 唯一索引 + 变通 | 部分唯一索引、排他约束、CHECK、事务内 DDL | PG |
| JSON（门店配置、地图 JSON） | `JSON` 类型、`JSON_TABLE`、函数索引和多值索引；够用 | `jsonb` + GIN 索引 + jsonpath，更强。注意 2.1 第 6 条的绑定问题。地图按方案以带版本号的整份 JSON 发布到对象存储，库里按 key 读写，两者都够 | 略偏 PG |
| 按营业日分区 | 支持 RANGE 分区；主键和唯一键必须包含分区键；分区表不支持外键；运维工具少 | 声明式分区，同样要求唯一键包含分区键；`DETACH PARTITION CONCURRENTLY`、pg_partman 成熟。**RLS 策略要建在父表上**（直接访问子分区时用的是子分区自己的策略） | 略偏 PG，两者都可行 |
| 云托管（大陆） | 阿里云 RDS MySQL、PolarDB MySQL，最主流，生态最全 | 阿里云 RDS PostgreSQL、PolarDB PostgreSQL 均有 16 版本（版本细节以控制台为准，**未在云上实测**） | 两者都可 |
| 云托管（海外） | Aurora MySQL 3（8.0 兼容） | Aurora PostgreSQL（16、17） | 两者都可 |
| 芋道脚本成熟度 | 一等公民，上游在 MySQL 上开发和测试 | PG 脚本由上游转换工具生成。实测 4 个坑（驱动依赖、租户序列、夹带 BEGIN/COMMIT、refresh token 序列名），都能修；`SqlDialectUtils` 已适配 PG。**二等公民**，每次合入上游都要在 PG 上回归 | MySQL |
| 国内运维人才 | 多，DBA、开发普遍熟悉 | 少一些，但近年增长明显；托管库降低了对 DBA 的依赖 | MySQL |
| CDC / 数据同步（阶段 B 接 Doris 等） | binlog + Canal/DTS，最成熟 | 逻辑复制 + Debezium/DTS，可用，但国内案例少 | MySQL |
| 未来单元化 | 每个单元一套库，与数据库种类无关；跨单元迁移走第 3 节的迁移管线 | 同左。RLS 不影响单元化；大品牌独占单元时也可以保留 RLS | 持平 |
| 主线现状 | 已有 V2.0.0、V2.1.0 两个 MySQL 业务脚本（约 340 行） | 需要移植（`datetime`→`timestamp`、`bit(1)`/`tinyint`→`bool`/`int2`、`UNIQUE KEY`→`CREATE UNIQUE INDEX`，并改用部分索引） | 现在切成本最低 |

---

## 4. 需要的改动清单（选 PG 时）

已在副本中实现并验证：
1. `yudao-server/pom.xml`：加 `org.postgresql:postgresql` 依赖。
2. 配置：主数据源 URL 改为 PG，用户 `yudao_app`；`spring.flyway.url/user/password` 用所有者账号；Druid `validation-query: SELECT 1`；新增 `platform` 数据源；开关 `yudao.tenant.rls.enable=true`。`id-type` 保持 `NONE`，不用改。
3. 新迁移：校正 `system_tenant_seq`（`setval` 到全库最大 tenant_id）。
4. `yudao-spring-boot-starter-biz-tenant`：新增 `core/db/rls/TenantRlsConnections.java`（约 140 行）、`TenantRlsDataSourcePostProcessor.java`（约 35 行），`YudaoTenantAutoConfiguration` 加条件 Bean，测试 `TenantRlsConnectionsPgTest`。**属于改芋道核心代码，要记入 `UPSTREAM.md`。**
5. RLS 迁移：为带 tenant_id 的表启用策略（原型只做了 3 张）。

正式落地还需要：
6. 移植主线的 MySQL 业务脚本 V2.0.0、V2.1.0 到 `postgresql/`；之后的每个迁移都要同时写两份，或干脆只写 PG。
7. 给全部 28 张带 tenant_id 的芋道表和所有业务表加策略。用一个通用函数或 DO 块批量生成；在 CI 里检查"有 tenant_id 列但没开 RLS 的表"，作为建表规范的一部分。门店级表可以按同样方式再加 `app.store_id`。
8. 角色与权限脚本：owner、app、platform 三个角色加默认权限，纳入环境初始化（不进 Flyway，因为建角色需要高权限）。
9. 盘点芋道里所有 `@TenantIgnore` 和 `TenantUtils.executeIgnore` 的用法，找出需要真正跨租户读 RLS 表的地方（定时任务、租户管理、缓存预热等），改走平台数据源，或改为逐租户执行。
10. `jsonb` 列：URL 加 `stringtype=unspecified`，或写 jsonb TypeHandler。
11. 单测、集成测试改用 PG（Testcontainers 或本地 PG）；芋道单测默认用 H2，与 PG 行为差异要留意。

---

## 5. 风险

| 风险 | 说明与缓解 |
|---|---|
| 不经过包装的连接路径 | Flyway（所有者，不受 RLS 约束）、Quartz 若配独立数据源、未来新增的连接池、`unwrap` 到原始 Druid 数据源的代码，都会绕过变量注入。缓解：RLS 默认拒绝，没设变量时返回 0 行而不是泄漏；不要对表开 `FORCE ROW LEVEL SECURITY`，否则所有者执行的数据迁移也会被过滤；CI 禁止直接注入原始 DataSource |
| `@TenantIgnore` 语义改变 | 原来 `@TenantIgnore` 能跨租户读，开 RLS 后在 RLS 表上读不到。好处是更安全，但芋道自带功能可能出现"静默读 0 行"。需要按第 4 节第 9 条逐个盘点，并做全量回归 |
| 额外网络往返 | 每次借连接 +1–2 次往返（2.3）。云上开销未测，上线前要在目标云上压测 |
| 芋道 PG 二等公民 | 上游补丁、代码生成器、报表等可能有只适用 MySQL 的写法。缓解：只挑安全修复合入；CI 用 PG 跑 |
| 托管云上的角色权限 | 能否授予 BYPASSRLS 未验证；改用基于策略的平台角色，已验证 |
| 团队与运维熟悉度 | PG 的 VACUUM、膨胀、连接数（每连接一个进程，需要控制连接池总量，必要时上 PgBouncer）。PgBouncer 用 transaction 模式时**只能用 SET LOCAL**，会话级变量会串到别的客户端：本原型非事务路径用的是会话级设置，上 PgBouncer 前要改成只在事务内注入 |
| SQL 注入 | RLS 挡不住，注入者可以自己设置 app.tenant_id。仍然依赖参数化 SQL 与代码审查 |

---

## 6. 选 PG 的落地步骤

1. **本周拍板**，并通知主线：新迁移同时写 PG 版（或只写 PG）；把 V2.0.0、V2.1.0 移植到 PG，"活动会话"和"同一技师同一时段只有一个钟"改用部分唯一索引和排他约束。
2. 合入本原型的改动（第 4 节 1–5 条），记入 `UPSTREAM.md`；本地开发环境改为 PG 16，更新 `CLAUDE.md` 的命令。
3. 第 4 节 7–9 条：批量启用 RLS，加 CI 检查（表有 tenant_id 就必须有策略；禁止注入原始 DataSource）；盘点 `@TenantIgnore`。
4. 在 CI 里加跨租户交叉测试：每个接口用 A 租户 token 访问 B 租户 id；在 `@TenantIgnore` 和手写 SQL 场景下断言 RLS 兜底生效。原型里的泄漏测试也进 CI。
5. 在阿里云 RDS PG 和 Aurora PG 各开一个最小实例，验证：建角色和策略权限、btree_gist 扩展、云上 set_config 往返开销、按时间点恢复。**这几项本次都未测。**
6. 账单、流水等大表按营业日分区时，策略建在父表上；分区自动维护用 pg_partman 或应用侧定时任务。

---

## 7. 如果选 MySQL：应用层必须补的隔离措施

（这些措施选 PG 也要做，它们是第一道防线；选 MySQL 时它们就是唯一的防线。）

1. **拦截器失败即抛错**：`TenantDatabaseInterceptor.getTenantId()` 已经用 `getRequiredTenantId()`，没有租户时抛异常。要确认所有异步线程、MQ 消费、定时任务都能正确传递租户上下文（TTL 已使用）。
2. **`@TenantIgnore` 白名单 + CI 扫描**：新增使用必须评审；交易库上禁止 `@TenantIgnore` 跨租户读（与方案第 4 节一致），平台视图读控制面汇总数据。
3. **CI 静态解析 Mapper SQL**：XML、`@Select`、JdbcTemplate 字符串里引用租户表的 SQL，必须带 `tenant_id` 条件，或位于被拦截器覆盖的路径上。
4. **禁止拦截器覆盖不到的访问路径**：业务代码禁止直接使用 JdbcTemplate 或原始 `DataSource`（ArchUnit 检查）；确实需要时封装成带租户断言的工具。
5. **写入兜底**：插入或更新租户表时校验 `tenant_id == 当前租户`（MyBatis 拦截器在执行前检查实体），防止"读隔离了，写串了"。
6. **跨租户、跨门店交叉测试进 CI**（方案第 15 节）。
7. **运行时哨兵**：对关键表抽样，在 DAO 层断言返回行的 tenant_id 都等于当前租户，不一致就报警（性能允许时只在灰度环境开启）。
8. 数据库约束的变通：活动会话用"可空列 + 唯一索引"（主线已有）；技师排钟按"技师 ID 加锁 + 应用层检查重叠"，并写并发测试。

---

## 附：原型文件位置（副本，不进主线）

- 副本根目录：`/tmp/claude-0/s/551103640926/scratchpad/pg-eval/`
- 连接代理与 BPP：`backend/yudao-framework/yudao-spring-boot-starter-biz-tenant/src/main/java/cn/iocoder/yudao/framework/tenant/core/db/rls/`
- 泄漏测试与微基准：`backend/yudao-framework/yudao-spring-boot-starter-biz-tenant/src/test/java/cn/iocoder/yudao/framework/tenant/core/db/rls/TenantRlsConnectionsPgTest.java`
- 探针接口：`backend/yudao-server/src/main/java/cn/iocoder/yudao/server/rlsprobe/`
- RLS 与序列修正迁移：`rlsmig/V1.0.2__rls_poc.sql`、`rlsmig/V1.0.3__fix_tenant_seq.sql`
- 配置覆盖：`conf/application-pg.yaml`；启动脚本 `start.sh`；探针结果 `probe-before-rls.txt`、`probe-after-rls.keep`
- pgbench 脚本与结果：`pgbench/`（`result2.txt` 是 5 轮交替的原始数据）
