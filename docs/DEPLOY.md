# 部署与上线（阶段 A：托管 PostgreSQL + 托管 Redis + 应用机）

> 适用：每个区域一个单元 = 托管 RDS PostgreSQL 16（一主一备、多可用区）+ 托管 Redis 7（主备）+ 1–3 台应用机（Docker Compose）。
> 不引入 K8s / Kafka / Doris 等（架构方案第 4 节，阶段 B 以后再说）。部署套件在 `deploy/`。

## 0. 目录速览

| 文件 | 用途 |
|---|---|
| `deploy/backend.Dockerfile` | 后端镜像：Maven + JDK 25 多阶段构建 → `eclipse-temurin:25-jre`，非 root（uid 10001），健康检查走管理端口就绪探针；`--target runtime-prebuilt` 直接装 CI 打好的 jar |
| `deploy/web.Dockerfile` | Web 镜像：管理后台 + 顾客端 / 技师端 H5 + Nginx（`nginx-unprivileged`，非 root）；`--target web-prebuilt` 用 CI 产物 |
| `deploy/nginx/` | Nginx 模板（`/` 管理后台、`/h5/` H5、`/admin-api` `/app-api` 反代多实例、`/infra/ws`；屏蔽 `/actuator` `/admin/` `/druid` `/swagger-ui` 等），`https.conf.example` 本机终止 TLS |
| `deploy/docker-compose.yml` | 单机：`backend-1`、`backend-2`、`web`；`--profile demo` 本地 PG / Redis（仅演示）；`--profile backup` 每日 pg_dump |
| `deploy/.env.example` | 全部环境变量名与说明（不含真实值） |
| `deploy/db/init-roles.sql` | 托管 PG 一次性初始化：三个角色、库、授权、btree_gist、自检 |
| `deploy/db/backup.sh` / `restore.sh` | 逻辑备份（按日 + 月备份 + 保留策略 + 校验和 + 可选上传）/ 恢复到新库 |
| `backend/yudao-server/src/main/resources/application-prod.yaml` | 生产配置模板（`SPRING_PROFILES_ACTIVE=prod`）：密钥只从环境变量读、debug / mock 全关、三个数据源账号分离、Quartz 集群、管理端口 |
| `backend/scripts/e2e/start_multi_instance_servers.sh` + `multi_instance_check.py` | 本机两实例验证定时任务不重复、设备跨实例下发 |

## 1. 多实例就绪（已做）

| 项 | 做法 |
|---|---|
| 定时任务 | 统一用 `MoozuJobLock`（`moozu-framework-store`，Redis `SET NX PX` + 续期 + 持有者校验释放，语义同 ShedLock）。`tryRun` 拿不到锁就跳过；`lockAtLeast` 让同一周期只有一个实例真正执行；手动触发用 `callExclusive` 等锁串行（超时 423） |
| 防飞单日终 `DayEndService` | 全局锁 `audit:day-end`（保留到本周期 90%）+ 单店单营业日锁 `audit:day-end:租户:门店:营业日`（手工重跑与定时串行） |
| 设备对账 `DeviceReconcileService` | 门店锁 `device:reconcile:租户:门店`（定时 tryRun、手动 callExclusive）；全量修正全局锁 `device:power-sweep`（保留一个 sweep 周期） |
| 营销日任务 `marketingDailyJob` | 按品牌锁 `marketing:daily:租户`（Quartz 触发拿不到即跳过，手动 `/marketing/job/run` 等锁） |
| 平台计费 `platformBillingJob` | 全局锁 `platform:billing` |
| Quartz | 生产开启 JDBC 集群模式（`isClustered: true`，`PostgreSQLDelegate`），同一触发只在一个实例执行；上面的锁再兜底手动"执行一次"等重叠 |
| 设备长轮询 | 事件队列改 Redis（`RedisDeviceEventStore`：每设备有序集合 + 哈希，Lua 原子入队 / 取走，同消息 ID 去重、有界、TTL）；跨实例唤醒走 Redis 发布订阅（`RedisDeviceWakeBus`），丢了由 `long-poll-check-ms` 定时检查兜底。设备 / 网关连任一实例都能收到下发 |
| 其他共享状态 | 设备 / 播放盒签名 nonce、令牌、缓存本来就在 Redis；预订超时是惰性条件更新（无定时任务）；点歌拉取是查库长轮询；WebSocket 生产配 `sender-type: redis` |
| 仍是进程内的（只影响调试） | 调试时钟 `/trade/debug/clock/*`（生产关闭）、模拟支付平台 `MockPayPlatform`（生产关闭）—— 多实例跑端到端时调试时钟要每个实例都拨 |

锁的键前缀 `moozu:job-lock:`，Redis 里可直接看到谁在持有（值是"主机:进程:随机串:序号"）。

## 2. 上线清单

### 2.1 准备云资源

- [ ] **托管 PostgreSQL 16**：一主一备、多可用区；开启自动备份 + 按时间点恢复（保留 ≥ 7 天，目标 RPO ≤ 1 分钟、RTO ≤ 30 分钟）；参数 `max_connections` ≥ 实例数 × 40 + 50；时区 UTC；只允许应用机所在 VPC / 安全组访问；强制 SSL
- [ ] **托管 Redis 7**：主备（非集群模式——设备事件取走脚本一次操作多个键）；设口令；`maxmemory-policy` 用 `volatile-lru` 或 `noeviction`（锁和设备事件都带 TTL，不能被 `allkeys-*` 随机淘汰）；只允许 VPC 访问
- [ ] **应用机** 1–3 台（4 核 8G 起），装 Docker Engine + Compose 插件；安全组只开 80 / 443（来自负载均衡或公网），22 只对运维堡垒机
- [ ] **镜像仓库**（阿里云 ACR / 腾讯云 TCR / ECR）
- [ ] **对象存储**（备份异地存放；以后文件上传）
- [ ] **域名与证书**：管理后台 / 接口域名（如 `admin.example.com`）、顾客端 H5 域名（可同域 `/h5/`）；大陆域名须 **ICP 备案**；证书用云厂商免费证书或 Let's Encrypt。多台应用机时前面放云负载均衡（CLB / SLB）终止 TLS，后端 80
- [ ] **监控**：Prometheus（或云监控的 Prometheus 托管版）+ Grafana + 告警通道（短信 / 企业微信 / 钉钉）

### 2.2 初始化数据库（只做一次）

```bash
psql "host=<RDS 地址> port=5432 dbname=postgres user=<高权限账号> sslmode=require" -v ON_ERROR_STOP=1 \
  -v db_name=moozu \
  -v owner_password="$MOOZU_FLYWAY_PASSWORD" \
  -v app_password="$MOOZU_DB_APP_PASSWORD" \
  -v platform_password="$MOOZU_DB_PLATFORM_PASSWORD" \
  -f deploy/db/init-roles.sql
```

- 输出最后的自检表里三个角色 `rolsuper = f`、`rolbypassrls = f` 才算对
- **云厂商的高权限账号绝不配给应用**（它通常能绕过行级安全）
- 表结构由应用启动时的 Flyway（`moozu_owner`）建；多个实例同时启动时 Flyway 用咨询锁串行，只迁移一次
- 行级安全：`moozu_enable_tenant_rls` 在迁移里给每张带 `tenant_id` 的表开 RLS；`moozu.rls.enable: true` 让应用把租户写进会话变量。上线后用 `SELECT count(*) FROM pg_class WHERE relrowsecurity` 核对（当前 114 张）

### 2.3 密钥放哪

| 密钥 | 环境变量 | 说明 |
|---|---|---|
| 三个数据库口令 | `MOOZU_FLYWAY_PASSWORD`、`MOOZU_DB_APP_PASSWORD`、`MOOZU_DB_PLATFORM_PASSWORD` | 随机 32 位以上；轮换：重跑 init-roles.sql（会 ALTER 口令）→ 更新 .env → 滚动重启 |
| Redis 口令 | `SPRING_DATA_REDIS_PASSWORD` | 无口令时整行注释掉（空值也会发 AUTH） |
| 手机号加密 / 盲索引 | `MOOZU_IDENTITY_MOBILE_AES_KEY`、`MOOZU_IDENTITY_BLIND_INDEX_KEY` | `openssl rand -base64 32`；**上线后不可更换**（换了旧数据解不开、查不到），必须离线备份两份 |
| 子商户支付密钥加密 | `MOOZU_PAY_SECRET_KEY` | 同上，不可随意更换 |
| 设备 / 播放盒 / 网关 | `MOOZU_DEVICE_MASTER_KEY`、`MOOZU_KARAOKE_DEVICE_KEY` | 设备密钥（含门店网关）由主密钥派生；更换 = 所有设备重新下发密钥 |
| 经理授权码 | `MOOZU_AUDIT_CODE_PEPPER` | 更换后未用的授权码失效 |
| 芋道配置字段加密 | `MOOZU_ENCRYPTOR_PASSWORD` | 更换后后台“数据源配置”里存的口令要重填 |
| 微信 | `MOOZU_WX_APP_ID`、`MOOZU_WX_APP_SECRET`、订阅消息模板 `MOOZU_WX_TPL_*` | |
| AI 日报 | `MOOZU_ANTHROPIC_API_KEY` + `MOOZU_AI_GENERATOR=claude` | 不设就用规则模板 |

- 生产：放云厂商密钥管理服务（KMS / Secrets Manager / 凭据管家），部署时渲染成应用机上的 `deploy/.env`（权限 600，属主部署用户），**不进仓库、不进镜像**
- `application-prod.yaml` 里密钥都没有默认值：缺一个应用就启动失败（失败关闭）
- 管理后台初始超管 `admin / admin123`（芋道种子数据）：**首次登录立即改密码**，并开双因素（架构方案第 12 节，待做）

### 2.4 首次启动

```bash
# 应用机上（或 CI）：构建并推送镜像
docker build -f deploy/backend.Dockerfile -t $REG/moozu-server:$VER .
docker build -f deploy/web.Dockerfile     -t $REG/moozu-web:$VER .
docker push $REG/moozu-server:$VER && docker push $REG/moozu-web:$VER

# 应用机：
cp deploy/.env.example deploy/.env && chmod 600 deploy/.env   # 按 2.3 填写，MOOZU_VERSION=$VER
docker compose -f deploy/docker-compose.yml --env-file deploy/.env pull
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d
docker compose -f deploy/docker-compose.yml --env-file deploy/.env ps     # 全部 healthy
```

- 首次启动 `backend-1` 跑完全部 Flyway 迁移（约 1–3 分钟），健康后才启动 `backend-2` 和 `web`
- 验证：`https://<域名>/` 管理后台登录页（带图形验证码）；`https://<域名>/h5/` 顾客端；`https://<域名>/actuator/health` 必须 404
- **加固芋道种子账号（必做，安全审查 E2）**：Flyway 建完表后，启动安全闸会因芋道演示账号 / 演示租户 / 演示 OAuth2 客户端拒绝提供服务（`backend-1` 不健康，属预期）。用表所有者执行：`HASH=$(htpasswd -nbBC 10 "" '<新口令>' | tr -d ':\n')` 后 `psql -v ON_ERROR_STOP=1 -v admin_hash="$HASH" -h <主机> -U moozu_owner -d <库> -f backend/scripts/db/prod-harden.sql`（重设平台超管 admin 口令、停用演示数据，可重复执行），再 `docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d` 等全部 healthy。安全闸拒绝启动时按日志列出的配置项修 `.env`，不要关安全闸
- 内网验证：`docker compose exec web wget -qO- http://backend-1:48081/actuator/health/readiness` → `{"status":"UP"}`
- 平台超管登录后：建套餐、开通品牌（订阅策略生产是 `DENY`：没有订阅的品牌按套餐拦截）；在"基础设施 → 定时任务"新建 `marketingDailyJob`（建议每小时）、`platformBillingJob`（每小时）
- 多台应用机：每台跑同一份 compose（`MOOZU_HOST_NAME` 不同），负载均衡指向各台 80 端口，健康检查路径 `/nginx-health`

### 2.5 升级与回滚

- **发布窗口**：门店当地上午（晚高峰 18:00–04:00 禁发，架构方案第 13 节）
- **滚动升级**（不停服）：
  ```bash
  sed -i "s/^MOOZU_VERSION=.*/MOOZU_VERSION=$NEW/" deploy/.env
  docker compose -f deploy/docker-compose.yml --env-file deploy/.env pull
  docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --no-deps backend-1   # 等 healthy
  docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --no-deps backend-2   # 等 healthy
  docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d --no-deps web
  ```
  后端优雅停机 35 秒（等进行中请求和设备长轮询），Nginx 对失败的幂等请求换实例重试，POST 不重发
- **数据库变更**只能"先扩后缩"（新增 Flyway 脚本，旧代码能在新表结构上跑），所以**回滚只回镜像**：把 `MOOZU_VERSION` 改回上一个，按上面顺序重启。不回滚 Flyway
- 必须删列 / 改类型的变更分两次发布（第一次不再使用，第二次删）
- 发布前：确认当天逻辑备份成功；大迁移先在恢复出来的副本上演练耗时

### 2.6 备份与恢复演练

- **第一道**：托管库自动备份 + 按时间点恢复（整库回滚、误操作找回都优先用它——恢复成新实例，核对后切换）
- **第二道**：每日逻辑备份 `deploy/db/backup.sh`（`pg_dump -Fc`，校验可读、sha256、每日保留 14 天、每月 1 日另存保留 6 个月、`BACKUP_UPLOAD_CMD` 上传对象存储）。两种跑法：
  - 应用机 crontab：`0 20 * * * PGHOST=... PGUSER=moozu_owner PGPASSWORD=... PGDATABASE=moozu BACKUP_DIR=/data/backup/moozu BACKUP_UPLOAD_CMD='ossutil cp "$1" oss://<桶>/db/' /opt/moozu/deploy/db/backup.sh >> /var/log/moozu-backup.log 2>&1`（UTC 20 点 = 北京 4 点）
  - 或 `docker compose --profile backup up -d pg-backup`（`MOOZU_BACKUP_*` 变量）
  - 备份用表所有者 `moozu_owner`（RLS 对表所有者不生效，能导出全部租户；`pg_dump` 若遇到 RLS 会直接报错而不是导出空表）
- **恢复演练（每季度）**：
  ```bash
  PGHOST=<RDS> PGUSER=<高权限账号> PGPASSWORD=... deploy/db/restore.sh moozu-20261210-200000.dump moozu_restore_test
  ```
  脚本校验 sha256 → 建新库（绝不覆盖已有库）→ 授权 / btree_gist → 以 `moozu_owner` 恢复 → 补授权 → 打印表数、开 RLS 的表数、Flyway 最新版本。再起一个临时后端实例指向新库，登录、查几张账单、跑对账。记录耗时（RTO）
  - 本机演练结果（2026-12-10，库 moozu_d2，1.3 MB）：恢复 190 张表、114 张开 RLS、228 条策略、Flyway 3.9.2，门店 / 账单 / 用户行数与源库一致
- **个人信息**：备份里手机号是密文；注销时销毁租户密钥的流程覆盖备份（架构方案第 12 节）

### 2.7 监控告警

指标端点：每个后端实例的 `http://<实例>:48081/actuator/prometheus`（只在 Docker 内网 / VPC，Nginx 不转发；带 `instance` 标签）。Prometheus 抓取示例：

```yaml
scrape_configs:
  - job_name: moozu-backend
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['app1-backend-1:48081', 'app1-backend-2:48081']   # 按实际网络改
```

| 告警 | 条件（建议起点） |
|---|---|
| 实例不可用 | `up == 0` 持续 1 分钟；或容器健康检查失败（`/actuator/health/readiness` 包含 db、redis） |
| 接口错误率 | `rate(http_server_requests_seconds_count{status=~"5.."}[5m]) / rate(...[5m]) > 1%` |
| 接口延迟 | P95 `http_server_requests_seconds` > 1 秒（营业时段 18:00–04:00 单独更严） |
| JVM | 堆使用 > 85% 持续 10 分钟；GC 暂停占比 > 10%；`jvm_threads_live` 接近 `MOOZU_TOMCAT_MAX_THREADS`（长轮询占线程） |
| 数据库连接池 | Druid 活跃连接接近 `MOOZU_DB_POOL_MAX`；托管库 CPU > 80%、连接数 > 80%、主备延迟、磁盘 > 80% |
| Redis | 内存 > 80%、连接失败、主备切换 |
| 定时任务 | 日终：营业日结束 + 延迟后 1 小时仍没有日报（查 `moozu_report_store_daily`）；Quartz 任务失败日志 `infra_job_log`；`moozu:job-lock:*` 某个键长期存在（任务卡死） |
| 设备 | 在线设备数突降（门店网关断网）；对账"离线积压"持续增长 |
| 备份 | 当天逻辑备份脚本退出码非 0 / 没有新文件；托管库自动备份失败 |
| 证书 | 到期前 30 天 |

日志：容器 stdout 由 Docker `json-file` 驱动滚动（50 MB × 10）；应用文件日志在卷 `backend-*-logs`（`/app/logs/moozu-server.log`，按天 + 100 MB 滚动，保留 30 天、总量 10 GB，`MOOZU_LOG_*` 可调）。需要集中检索时接云日志服务（SLS / CLS）采集容器日志，不自建 ELK。

## 3. 门店网关（`gateway/`）部署

网关是门店里的小主机（ARM / x86 Linux），不在云上：

1. 编译：`cd gateway && make linux-arm64`（或 `linux-amd64`），产物 `bin/moozu-gateway-linux-*`
2. 云端先在管理后台"设备"里注册网关设备（类型 GATEWAY），记下一次性返回的设备密钥；继电器、打印机注册时上级选这个网关
3. 按 `gateway/deploy/gateway.example.json` 写 `/etc/moozu-gateway/gateway.json`：`cloud.baseUrl` 填 **公网接口域名**（`https://<域名>`，经 Nginx 到任一后端实例——事件队列在 Redis，连哪个实例都行）、租户 / 门店 / 设备编号与密钥；不需要填员工令牌，之后也没有要定期更换的东西；文件权限 0640（含密钥）
4. 安装 systemd 单元：见 `gateway/deploy/moozu-gateway.service` 顶部注释（专用用户 `moozu-gw`、`ProtectSystem=strict`、只可写 `/var/lib/moozu-gateway`）
5. 给网关固定店内 IP（路由器里绑定）；网关上线后，店长在后台"门店管理 → 包房二维码"填好顾客 Wi-Fi，打印贴纸贴到各包房（一张贴纸含包房码、连 Wi-Fi 码、断网码）。网关密钥轮换、网关 IP 变、Wi-Fi 改名改密后，该页会提示重新打印。正式张贴前页面不能有"测试地址"红字（需配好 `MOOZU_WX_APP_ID` / `MOOZU_APP_H5_ENTRY`）
6. 网关本地接口只监听店内网段，用防火墙限制来源；离线收银数据在 SQLite（`dataDir`），按门店规定定期拷出
7. 网关升级走云端"升级批次"（晚高峰禁止）；网关与云端的时间差、离线重放见 `gateway/README.md`

## 4. 需要用户提供的外部资料

上线前要找用户（或品牌方）要的东西，没有这些相应功能只能用模拟实现（生产已关闭模拟，所以这些功能不可用）：

| 类别 | 需要什么 | 用在哪 / 现状 |
|---|---|---|
| **微信小程序** | 已认证的小程序 AppID + AppSecret；小程序后台配置"服务器域名"（request / socket 合法域名 = 接口域名）、"业务域名"；订阅消息模板 4 个（加钟待确认、账单待付、预订提醒、营销通知）的模板编号和字段；小程序代码上传 / 审核 / 发布用的开发者账号；隐私协议 | `moozu.app.wechat`（生产 `mode: REAL`）；小程序前端里的 AppID 占位符 `wxMOOZU_APPID_PLACEHOLDER` 要替换 |
| **微信支付（服务商模式）** | 服务商商户号、APIv3 密钥、商户 API 证书（序列号 + 私钥）、微信支付平台证书 / 公钥；每个品牌 / 门店的**子商户号**（特约商户进件）；回调域名备案；分账权限（如要分账） | `moozu-module-pay`：通道统一接口和 `WechatPayV3Support` 已就绪，真实通道客户端待接（当前只有模拟） |
| **支付宝** | 服务商 / ISV 应用 AppID、应用私钥、支付宝公钥（或证书三件套）；各门店商户授权（app_auth_token）；当面付 / JSAPI 产品签约 | 同上，真实通道待接 |
| **团购核销** | 美团：开放平台开发者账号、AppKey / Secret、门店映射（美团门店 ID）、核销接口权限；抖音：抖音来客开放平台 client_key / client_secret、门店 POI ID、核销权限 | `moozu-module-pay` 团购：当前只有模拟美团 / 抖音 |
| **短信** | 短信服务商（阿里云 / 腾讯云）AccessKey、签名（需报备）、验证码 / 通知模板编号 | 芋道短信渠道（管理后台"系统 → 短信"配置）；营销触达的短信通道待接 |
| **AI 日报** | Anthropic API 密钥（`MOOZU_ANTHROPIC_API_KEY`）；确认数据出境合规（大陆单元的门店经营数据是否允许发往境外模型；不允许则只用规则模板或换境内模型） | `moozu.audit.ai-generator`，默认 `template` |
| **曲库 / 点歌** | 全民K歌 IOT 开放平台测试与正式账号（对接资料清单见 `QmkgIotProvider` 类注释）；KaraFun、视易K米 的接口文档与授权；**曲库版权**（各地音集协等授权，由门店或品牌负责）；海外门店曲库授权 | `moozu-module-karaoke`：当前只有模拟曲库 + 跳转模式 |
| **硬件** | 继电器（包房电源控制）的型号与通信协议（Modbus / 串口 / 网络）；小票打印机型号（ESC/POS、USB / 网口）；门店网关主机（ARM / x86 小主机，带 4G 备份最好）；播放盒 Android 设备型号；技师手表样机（熄屏振动、续航、开机自启待测，见 HANDOVER） | `gateway/`、`playerbox/`、`watch-shell/`；当前继电器 / 打印机是模拟驱动 |
| **域名与合规** | 域名、ICP 备案（大陆）、SSL 证书；隐私政策 / 用户协议文本；等保（按规模） | Nginx / 负载均衡 |
| **云账号** | 托管 PG / Redis / 对象存储 / 镜像仓库 / 密钥管理 的云账号与区域选择（大陆、海外各一套，个人数据不出境） | 第 2.1 节 |

## 5. 本地验证记录（2026-12-10，子任务 D2）

- 两实例（48089、48093，同库 moozu_d2，Redis 13）：`audit_report_e2e` 59 项、`marketing_e2e` 74 项、`device_e2e` 72 项（管理接口走实例 1，设备 / Go 网关连实例 2——跨实例下发、打印事件经 Redis 队列送达）通过；`multi_instance_check.py`：两个实例合计生成 28 份日终、同一门店同一营业日 0 重复，两个实例都出现因锁跳过的扫描；6 次并发手动营销日任务（交替两实例）全部成功；设备对账门店锁有跳过记录
- prod 配置：本机以 `SPRING_PROFILES_ACTIVE=prod` 启动成功；业务端口 `/actuator/*`、`/v3/api-docs` 404，管理端口只暴露 health / info / prometheus（`/actuator/env` 404）；登录要求验证码
- Docker：后端镜像（`runtime-prebuilt`）、Web 镜像（`web-prebuilt`）构建成功，hadolint 无告警；`docker compose --profile demo` 全栈（PG 16 + Redis 7 + 两个后端 + Nginx）从空库启动全部 healthy，经 Nginx 轮询两实例、`/actuator` 404，内网可抓 Prometheus；备份容器跑 `backup.sh` 成功
- 未在本机验证：镜像内从源码构建（沙箱里容器访问不到 Maven / npm 仓库），CI 或有网的构建机上验证
