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

## 合入上游记录
（暂无）
