# 上游来源与补丁清单

- 上游：https://github.com/YunaiV/ruoyi-vue-pro （MIT，见 `LICENSE-yudao`）
- 分支：`master-jdk25`（JDK 25 + Spring Boot 4.1.2）
- 导入的提交：`3460895e197cddd3000d37f3accac768dced26fd`（2026-12-08）
- 策略：一次性 fork，自己维护；只挑安全修复合入，每次合入在下面记录

## 导入时的裁剪
- 只保留模块：yudao-dependencies、yudao-framework、yudao-server、yudao-module-system、yudao-module-infra
- 删除 `sql/`：MySQL、PostgreSQL 建表脚本移入 Flyway（`yudao-server/src/main/resources/db/migration/`），其余数据库脚本和转换工具不保留
- 删除 `src/main/java` 下的中文文件名文档链接（.md），避免非 UTF-8 环境编译失败

## 对芋道代码的修改（补丁清单）
| 日期 | 文件 | 修改 | 原因 |
|---|---|---|---|
| 2026-12-10 | `pom.xml` | 删除注释掉的模块 | 裁剪 |
| 2026-12-10 | `yudao-server/pom.xml` | 删除注释掉的模块依赖；加 Flyway 依赖 | 数据库版本管理 |
| 2026-12-10 | `yudao-server/src/main/resources/application.yaml` | 加 `spring.flyway` 配置（关闭占位符替换） | 同上 |
| 2026-12-10 | `db/migration/*/V1.0.0__yudao_baseline.sql` | 删除示例文件存储配置（只留数据库存储并设为主存储）；短信渠道示例密钥换成 CHANGE_ME | 上游种子数据含作者公开的云账号密钥，不能进仓库 |
| 2026-12-10 | `pom.xml`、`yudao-server/pom.xml` | 加入 moozu-framework-store、moozu-module-store 模块 | 门店层级 |
| 2026-12-10 | `application-local.yaml` | 加 `moozu.identity` 本地开发密钥 | 全局身份加密 |
| 2026-12-10 | `pom.xml`、`yudao-server/pom.xml` | 加入 moozu-module-trade 模块 | 交易核心 |
| 2026-12-10 | `pom.xml` | 加入 moozu-framework-rules 模块 | 规则引擎 |
| 2026-12-10 | `application-local.yaml` | 加 `moozu.debug.clock-enabled: true` | 本地演练调试时钟 |
| 2026-12-10 | `yudao-server/pom.xml` | 去掉 flyway-mysql，加 org.postgresql:postgresql | 数据库切到 PostgreSQL |
| 2026-12-10 | `application.yaml`、`application-local.yaml` | Flyway 用表所有者账号；数据源改 PG（moozu_app），新增 platform 数据源；Druid 校验 SQL 改 `SELECT 1`；`moozu.rls.enable` | 同上 + 行级安全 |
| 2026-12-10 | `db/migration/mysql/` | 删除；新增 `postgresql/V1.0.2__fix_tenant_seq.sql`（芋道 PG 种子的租户序列起点与残留数据冲突） | 同上 |
| 2026-12-10 | `biz-tenant` `TenantContextHolder` | TENANT_ID / IGNORE 改为不随新线程继承（覆写 childValue 返回 null） | 线程池懒创建的工作线程会永久带着 A 租户或 ignore=true；跨线程只经 TtlRunnable / TtlExecutors（@Async 已由 YudaoAsyncAutoConfiguration 包装） |
| 2026-12-10 | `security` `TransmittableThreadLocalSecurityContextHolderStrategy` | 登录上下文同样不随新线程继承 | 同上，避免工作线程带着别的登录用户（及其租户） |
| 2026-12-10 | `biz-tenant` 新增 `TenantWriteGuardInnerInterceptor`，`YudaoTenantAutoConfiguration` 注册 | 有租户上下文且未 ignore 时，INSERT / UPDATE（含批量、update(wrapper) 的 SET、手写 SQL、ON DUPLICATE / ON CONFLICT）显式写入的 tenant_id 必须等于上下文，否则抛 IllegalStateException；NULL 与无法判定的表达式也拒绝 | 实体上显式 tenantId 会越过上下文把数据写到 / 挪到别的租户 |
| 2026-12-10 | `system` `OAuth2TokenServiceImpl#createOAuth2AccessToken` | 访问令牌在刷新令牌所属租户上下文中写入（TenantUtils.execute） | 适配写入守卫：令牌租户可能与请求头租户不同（上游行为保留） |
| 2026-12-10 | `infra` `FileServiceImpl`、新增 `FileTenantPathUtils`、`FileMapper#selectPage(reqVO, tenantId)`、`FileService` 加 publicAccess 重载、上传 VO / 预签名接口加 `publicAccess` | 上传路径加 `tenant-<租户>/`（公开为 `public/tenant-<租户>/`）；无租户上下文时目录不能占用保留首段；文件记录查 / 删按当前租户过滤；前端直传登记的路径必须属于当前租户 | infra_file 不分租户（表无 tenant_id，待主线补列） |
| 2026-12-10 | `infra` `FileController#getFileContent` | 公开文件匿名可读；其余必须登录且路径属于登录用户的租户（未登录 401，其它 404）；先校验路径防目录穿越 | 原来 @PermitAll 且不分租户 |
| 2026-12-10 | `system` `TenantController`、`yudao-module-system/pom.xml` | simple-list 去掉 @PermitAll / @TenantIgnore，改 `system:tenant:query`；get-id-by-name 加按 IP 限流（10 次/分钟），pom 加 protection 依赖 | 登录前可枚举租户 |
| 2026-12-10 | `yudao-server/pom.xml` | 加 `spring-boot-starter-actuator`、`micrometer-registry-prometheus` | 部署套件（D2）：健康检查与 Prometheus 指标（生产只在内网管理端口） |
| 2026-12-10 | `yudao-server/src/main/resources/logback-spring.xml` | 文件日志保留天数 / 单文件大小可配（`moozu.log.*`，默认仍 30 天 / 10MB），加 `totalSizeCap`（默认 10GB） | 生产日志滚动 |
| 2026-12-10 | 新增 `yudao-server/src/main/resources/application-prod.yaml` | 生产配置模板（见 docs/DEPLOY.md） | 部署套件 |
| 2026-12-10 | `web` `ApiRequestFilter#shouldNotFilter` | 判断 API 前缀改用解码、规范化后的路径（`UrlPathHelper#getPathWithinApplication`） | 安全审查 E2：`/%61dmin-api/...` 能路由到接口却跳过租户越权校验 `TenantSecurityWebFilter` |
| 2026-12-10 | `web` `ApiAccessLogFilter#SANITIZE_KEYS` | 加 mobile、phone、contactPhone、contactMobile、authCode、extToken、secretKey、apiV3Key | 访问日志 / 错误日志不记录手机号明文、授权码、令牌、商户密钥 |
| 2026-12-10 | `infra` `SecurityConfiguration` | actuator 只放行 health、info、prometheus，其余 `/actuator/**` 拒绝 | 原来全部免登录，配合 `exposure.include='*'` 会暴露 heapdump / env |
| 2026-12-10 | `yudao-server` 新增 `MoozuDeploymentSafetyConfiguration` | 启动安全闸（规则在 moozu-framework-store `DeploymentSafetyChecker`）+ 芋道种子演示账号检查 | 默认 local 配置、种子账号上线的防线（见 docs/security-review.md） |
| 2026-12-22 | `yudao-server/pom.xml` | maven-jar-plugin `forceCreation=true` | 只改依赖模块时启动包不重新打包，端到端会测到旧代码 |

## 合入上游记录
（暂无）
