# 上线前安全审查（E2，2026-12-10）

基线：主线 5ad02d6。范围：moozu 自有代码（`backend/moozu-*`、`frontend/admin` 的 moozu 页面、`frontend/miniapp`、`gateway/`、`watch-shell/`、`playerbox-shell/`）+ 芋道上游中我们改过的地方和对外入口。
复现 / 回归环境：48095、库 `moozu_e2`、Redis 9。回归脚本 `backend/scripts/e2e/security_e2e.py`。

严重程度：**严重**（不需要账号即可接管 / 大面积越权）、**高**（有账号即可越权或资金受损）、**中**（需要特定条件 / 纵深防御缺口）、**低**（建议）。

## 一、问题清单

| # | 严重 | 问题 | 位置 | 复现 | 状态 |
|---|---|---|---|---|---|
| S1 | 严重 | **默认激活 local 配置**：`application.yaml` 写死 `spring.profiles.active: local`；部署时漏设 `SPRING_PROFILES_ACTIVE` 即带上：芋道**模拟登录**（`Authorization: Bearer test1` + `tenant-id: 1` = 平台超管）、模拟微信登录（`/app-api/wx/phone` 传 `phone:<任意号>` 即冒用该手机号的会员资产）、全部调试接口、仓库里公开的开发密钥（手机号加密、盲索引、设备主密钥、授权码 pepper、子商户密钥加密）、`unsubscribed-policy: ALLOW`、Druid 控制台、`management...include: '*'` | `yudao-server/src/main/resources/application.yaml:6`、`application-local.yaml:264,316-364`、`TokenAuthenticationFilter.java:115` | 48095 上 `curl -H 'Authorization: Bearer test1' -H 'tenant-id: 1' /admin-api/system/user/page` 返回全部用户 | **已修**：新增启动安全闸（见二.1）：local/test 配置连接非本机数据库或 Redis 时拒绝启动；其它配置下任何调试 / 模拟开关、模拟微信、ALLOW、开发密钥、敏感监控端点、接口文档、未开 RLS、缺授权码 pepper 均拒绝启动 |
| S2 | 高 | **芋道种子演示账号上线**：V1.0.0 基线带 28 个口令公开的账号（`admin/admin123` 等，大多在平台租户 1）、4 个演示租户、口令公开的 OAuth2 客户端（`default/admin123`、`test/test2`…） | `db/migration/postgresql/V1.0.0__yudao_baseline.sql:7732,10866,11105` | 新库登录 `admin/admin123` 即平台超管 | **已修**：非开发配置启动完成后检查，未加固则拒绝服务（`moozu.security.check-seed-accounts`）；加固脚本 `backend/scripts/db/prod-harden.sql`（换超管口令、停用演示账号 / 租户 / 客户端、换 default 客户端口令、作废令牌） |
| S3 | 高 | **URL 编码路径绕过租户越权校验**：`ApiRequestFilter.shouldNotFilter` 用未解码的 `getRequestURI()` 判断是否 API，而 Spring MVC 按解码后的路径路由；`/%61dmin-api/...` 能调到 `/admin-api/...` 接口却跳过 `TenantSecurityWebFilter`（登录用户租户 ≠ 请求头租户的拦截、租户停用 / 过期校验、访问日志） | `yudao-framework/.../web/core/filter/ApiRequestFilter.java:23` | 品牌 A 令牌 + `tenant-id: B` 访问 `/%61dmin-api/store/store/my-list`：修复前 code 0，修复后 403 "您无权访问该租户的数据"。影响受接口权限校验限制（权限按头租户取角色），但只要求登录的接口、过期 / 停用租户的拦截全部失效 | **已修**：改为 `UrlPathHelper.getPathWithinApplication`（解码 + 规范化，与路由一致）；`security_e2e.py` 第 1 节 |
| S4 | 高 | **同类：moozu 按路径前缀的守卫可被编码绕过**：代登录写接口黑名单（`/admin-api/system/user/` 等）、订阅只读 / 按前缀的功能键、门店租约守卫（网关持租约时云端交易写入应被拒） | `ImpersonationGuardInterceptor.java:92`、`SubscriptionGuardInterceptor.java:59`、`EdgeLeaseGuardInterceptor.java:40` | 代登录令牌 `POST /admin-api/%73ystem/user/create` 修复前可建账号（品牌管理员权限），修复后 1_130_003_004 | **已修**：三处统一用解码后的路径；`security_e2e.py` 第 2 节 |
| S5 | 高 | **门店网关本地接口无鉴权**：示例配置 `listen: 0.0.0.0:8090`，`/pos/open|add-item|settle-cash` 免口令（店内 Wi-Fi 上任何人可开台、加单、现金结清 = 飞单），`/debug/network` 可人为断网让网关进入离线 | `gateway/internal/app/app.go:170`、`gateway/deploy/gateway.example.json` | `curl -XPOST <网关>:8090/pos/settle-cash` | **已修**：`localApiToken`（Bearer，常量时间比较）；监听非本机地址且无口令时配置校验失败；`/debug/*` 只在本机监听或 `debugApi: true` 时开放；Go 单测 |
| S6 | 中 | **访问日志 / 错误日志记录手机号明文**：芋道 `ApiAccessLogFilter` 默认记录请求参数，只脱敏 password/token 等；moozu 的 `mobile`、`contactPhone`、授权码 `authCode`、加钟令牌 `extToken` 原样进 `infra_api_access_log`（生产配置开了访问日志） | `ApiAccessLogFilter.java:56` | `GET /member/find-by-mobile?mobile=…` 后查表 | **已修**：脱敏键加 `mobile, phone, contactPhone, contactMobile, authCode, extToken, secretKey, apiV3Key`（错误日志共用同一规则）；`security_e2e.py` 第 3 节 |
| S7 | 中 | **Actuator 全部免登录**：infra 安全配置 `/actuator/**` permitAll，配合 local 的 `exposure.include: '*'`，一旦加入 actuator 依赖（D2 加 Prometheus）即暴露 `heapdump`（含全部密钥与令牌）、`env` | `yudao-module-infra/.../SecurityConfiguration.java:27` | 当前包里没有 actuator 依赖，48095 上 `/actuator/heapdump` 为 404（潜在问题） | **已修**：只放行 `health`、`info`、`prometheus`，其余 `/actuator/**` 一律拒绝；安全闸拒绝生产开放敏感端点 |
| S8 | 中 | `moozu.audit.code-pepper` 在 Java 里有开发默认值 `dev-only-audit-code-pepper`；生产漏配会静默使用公开值（授权码摘要可离线穷举） | `AuditProperties.java` | — | **已修**（由安全闸拦截：生产缺失或为开发值拒绝启动）；未改 Java 默认值以免影响模块测试 |
| S9 | 中 | 顾客扫码点单数量无上限（`int`，可下 21 亿份写入自己账单，造成出品单 / 报表异常） | `SvcGuestController.java:47` | — | **已修**：`@Max(99)` |
| S10 | 中 | 网关 Go 工具链 1.24.7：标准库有 60+ 已公开漏洞（`net/http` HTTP/2、`crypto/tls`、`crypto/x509` 等，网关既是 HTTP 服务端也是 TLS 客户端） | `gateway/go.mod`（本机 go1.24.7） | OSV 查询 | **已修**（2026-12-22）：`gateway/go.mod` 要求 Go 1.26.12，低版本自动下载；govulncheck 无命中；CI 按 go.mod 取版本 |
| S11 | 中 | 前端运行时依赖已知漏洞：管理后台 `axios 1.19.0`（toFormData 原型污染等，修复 1.20.0）、`dompurify 3.3.1`（v-html 净化绕过，修复 3.5.0）、`vue-i18n 11.4.8`（XSS / 原型污染，修复 ≥ 11.4.22）；小程序 `@intlify/core-base 9.1.9`（原型污染，uni-app 内置） | `frontend/admin/package.json`、`frontend/miniapp/pnpm-lock.yaml` | OSV 查询 | **已修**（2026-12-22）：axios 1.22.0、dompurify 3.5.2、vue-i18n 11.5.3，另升 vite / vue / markdown-it / qs，传递依赖用 `pnpm.overrides` 提到修复版；剩 glob / parse5（构建与思维导图解析）、wangeditor 4（表单设计器自带，无修复版）。小程序剩余项都在 uni-app 官方工具链内，随官方升级 |
| S12 | 中 | 网关配置里明文存店长员工令牌（`cloud.token`）与 POC 共享租约密钥（`edgeSharedSecret`，所有网关共用、签名不含请求体与 nonce） | `gateway/internal/config/config.go`、`GatewayAuthenticator.java` | — | **已修**（2026-12-22）：网关只用自己的设备密钥逐请求签名（门店、时间、nonce、方法、路径、请求体），配置里去掉员工令牌与共享密钥；云端 `GatewayIdentityFilter` 验签后以网关身份只放行白名单接口，吊销立即失效；生产配置了旧共享密钥则拒绝启动。验证见 `device_e2e.py` 第 5b 节 |
| S13 | 高 | **网关断网店内扫码点单不验身份**（E3 后补查）：`POST /local/guest/order` 免本地口令（顾客拿不到口令），只凭 `roomId` 定位当前会话；断网期间任何连上店内 Wi-Fi 的人可往任意包房账单加单 | `gateway/internal/app/ops.go`、`gateway/internal/pos/svcops.go` `GuestPlace`、`localauth.go` `selfAuthenticatedPath` | 断网时 `curl -XPOST <网关>:8090/local/guest/order -d '{"roomId":<任意包房>,"lines":[...]}'` | **已修（G1，2026-12-11）**：断网点单凭证——顾客在线扫包房码时云端（`moozu-module-device` `GatewayGuestPassService`）用本店网关的设备密钥派生子密钥签发（含租户、门店、网关、会话、包房、过期），`/app-api/customer/room/enter` 返回 `offlinePass`；网关要求请求头 `X-Guest-Pass`，用自己的设备密钥验签、过期、门店 / 网关一致、包房一致、会话 = 本地该包房当前会话（云端编号）；不下发任何云端共享密钥。Java / Go 共享测试向量；Go 单测 + `offline_clock_service_e2e.py`（无凭证 / 别房凭证 / 篡改被拒）|
| S14 | 中 | **G2 断网顾客点单新增暴露面**（2026-12-11 自查）：网关新增免本地口令的 `GET /guest/`（店内点单页）、`GET /local/guest/menu`、`GET /local/guest/orders`、`POST /local/guest/pass`（桌贴码换凭证）；云端在网关离线、包房无云端会话时签发**包房级凭证**（不绑定会话）；网关重放的顾客点单可使用 `g:` 幂等键 | `gateway/internal/app/ops.go`、`localauth.go`、`internal/pos/guestops.go`；`moozu-module-app` `CustomerRoomService`；`moozu-module-edge` `EdgeStoreOpsReplayer` | — | **已控制（G2）**，见二.6：点单页为不含数据的静态页（CSP 只允许同源请求、`no-store`、`no-referrer`），凭证放 URL 片段（不进服务器日志）、页面读后即从地址栏清掉；菜单 / 已点接口要求凭证；包房级凭证只对"断网期间本地开台、云端还不知道"的会话有效且签发时间不早于开台 − 2 分钟、有效期 4 小时（可配）；桌贴码只在断网、本房在消费时换凭证，凭证绑定本次本地会话、2 小时、结账即失效；网关 `g:` 键只接受渠道 GUEST、格式 `g:<会话|L>:<客户端键>` 且会话号须与命令会话一致。剩余风险：拍下桌贴码 / 包房码的人在**断网期间连上店内 Wi-Fi**可给该包房当前消费加单（出品送到该包房、账单可见，结账时可发现）——评估可接受 |
| S15 | 中 | **G3 出品单经网关打印、断网呼叫新增暴露面**（2026-12-11 自查）：网关新增免本地口令的 `POST /local/guest/call`（顾客断网呼叫）；`GET /admin-api/service/call/active` 断网时返回网关本地未完成呼叫（与 E3 既有 `/admin-api/*` 离线处理一样不校验员工令牌）；云端经设备通道向网关下发 `svc.ticket`（出品单内容），网关上行 `svc.ticket.done` 确认 | `gateway/internal/pos/guestops.go` `GuestCall`、`tickets.go`、`internal/app/ops.go`、`localauth.go`；`moozu-module-device` `GatewaySvcTicketPrinter` | — | **已控制（G3）**，见二.7：断网呼叫凭证与点单完全相同（会话 / 包房级 / 店内码凭证，只能呼叫凭证里的包房、只在断网时受理）；同房同类型 60 秒（可配）内与未完成的呼叫合并、合并不再打印，备注截断 200 字；出品单事件只发给本门店最近在线的网关（设备通道一机一密钥签名），网关只认发给自己的事件并按消息 ID + 点单键双重幂等，确认事件只能把 `svct-` 任务号的待出品单标记已打印。剩余风险：店内网段上的人断网时可读网关的未完成呼叫列表（包房号、呼叫类型、备注），与 E3 的离线看板同级——店内 Wi-Fi 应与收银 / 设备网段隔离（同 S14）|
| S16 | **严重** | **店内 Wi-Fi 匿名借用店长身份**（2026-12-22 复盘发现）：合并 E2 与 E3 时把网关 `/admin-api/*` 整段设为免口令，而网关对空令牌会改用自己配置的店长令牌转发——任何连上店内 Wi-Fi 的人不登录就能派钟、上下钟、代下单、完成呼叫；断网时同样不校验（S15 遗留项） | `gateway/internal/app/localauth.go`、`gateway/internal/cloud/cloud.go` `CallAs` | `staffauth_test.go` 复现 | **已修**：员工接口必须带本地口令或云端认可的员工令牌（在线核对、每 10 分钟复核，只存摘要；断网只认 24 小时内验过的），技师接口必须带令牌。遗留：断网时不区分员工之间的具体权限 |
| S17 | 中 | **H2 员工断网页新增暴露面**（2026-12-22 自查）：网关新增免本地口令的 `GET /staff/`（静态页）、`GET /local/staff/time`，以及凭员工断网凭证的 `/local/staff/*`（开台、点单、收现金、钟房、呼叫） | `gateway/internal/app/staff.go`、`internal/staffpass/`、`localauth.go`；`moozu-module-device` `GatewayStaffPassService` | — | **已控制（H2）**，见二.9；残留：同网段主动冒充网关、停用员工的凭证最长 12 小时内断网仍可用。`onSite`（与网关同一外网出口）只决定前端是否自动跳转，不作鉴权 |
| S18 | 中 | **I2 包房二维码打印页新增暴露面**（2026-12-22 自查）：云端接口能取出包房码、断网码（含包房密钥）和店内 Wi-Fi 密码；包房码由"只存摘要"改为另存可解密的密文，有效期 365 天 → 10 年 | `moozu-module-app` `RoomStickerController` / `RoomStickerService`、`MiniSceneService`；`moozu-module-device` `GatewayStickerService` | — | **已控制（I2）**：取码单独权限 `app:room-code:print`，门店隔离，请求里有一间不属于本店就整体拒绝；取码接口全是 POST，已加进代登录写接口黑名单（平台人员取不到）；响应不进访问日志，Wi-Fi 保存接口不记请求体，校验错误不带原值；包房码与 Wi-Fi 密码用 AES-GCM 加密、附加数据绑定租户 / 门店（/ 包房），密钥只在配置里；顾客接口不下发 Wi-Fi。端到端核对过访问日志、错误日志、服务日志、库表都没有明文。剩余风险：拍下贴纸的人在包房消费期间可远程用包房码进入（原有风险），发现后单间换码立即失效；断网码只有轮换网关密钥才能换（影响同 S14）；Wi-Fi 密码印在墙上等于公开，顾客网要与收银网隔离 |
| S19 | 中 | **I1 顾客自助预订新增暴露面**（2026-12-22 自查）：新增免后台登录的 `/app-api/reservation/*`（可订门店、可订时段、下单、我的预订、取消、付定金），任何人登录小程序就能调 | `CustomerReservationController`、`OnlineReservationService` | `app_reservation_e2e.py`「越权」「限流」 | **已加防护**，见第二节第 10 条 |
| L1 | 低 | 幂等键重放只按键返回已有记录，不校验请求内容（同店员工误用同一键会拿到别的账单的收款记录，金额不会重复入账） | `BillService.java:294,383` 等 | — | **已修**（2026-12-22）：收款、扩展收款、充值、支付单、退款、团购核销、挂账还款重放时比对账单 / 金额 / 对象，不一致返回幂等冲突 |
| L2 | 低 | 设备 / 播放盒签名不含查询串（只签方法 + 路径 + 请求体） | `DeviceAuthenticator.java:94`、`DeviceSignatureVerifier.java:62` | — | 建议：协议下个版本把查询串纳入签名（两端同时改） |
| L3 | 低 | 手表 / 播放盒外壳的设置页 `exported=true`（为 adb 批量装机），同机其它应用可改服务器地址；`usesCleartextTraffic=true` | `watch-shell/app/src/main/AndroidManifest.xml:45`、`playerbox-shell/...:47` | — | 建议：设置页加 `android:permission`（只允许 shell / 同签名），量产设备走 MDM；门店内网也尽量 HTTPS |
| L4 | 低 | 规则确认单打印用 `iframe srcdoc` 且未加 `sandbox`；后端已对全部字段 HTML 转义，暂无可利用点 | `frontend/admin/src/views/moozu/rules/index.vue:206`、`RuleSheetService.java:449` | — | **已修**（2026-12-22）：打印预览加 `sandbox`，不允许执行脚本 |
| L5 | 低 | CORS 允许任意来源且 `allowCredentials=true`（芋道默认）。认证走 Bearer 头、不用 Cookie，无 CSRF 面 | `YudaoWebAutoConfiguration.java:127` | — | 建议：生产按域名白名单收紧 |
| L6 | 低 | 营销模拟触达通道默认加载（`matchIfMissing=true`），生产只记录不发送 | `MockTouchChannel.java:24` | — | **已修**（2026-12-22）：生产配置关闭，没接真实通道时明确发送失败 |
| L7 | 低 | 芋道 `mybatis-plus.encryptor.password` 是上游公开值（用于芋道自带配置字段加密） | `application.yaml:84` | — | **已修**（2026-12-22）：生产必须注入 `MOOZU_ENCRYPTOR_PASSWORD`，用公开默认值时启动安全闸拒绝启动 |

## 二、修复说明

1. **启动安全闸**（S1、S7、S8）：`moozu-framework-store` 的 `core/safety/DeploymentSafetyChecker`（纯逻辑 + 单测）+ `yudao-server` 的 `MoozuDeploymentSafetyConfiguration`（只在完整服务里生效）。
   - 激活 `local` / `test`：数据库主库 URL、Redis 主机必须是本机；确需远程开发库设 `moozu.security.allow-local-profile-remote=true`。
   - 其它配置（含不设配置）：拒绝 `yudao.security.mock-enable`、`moozu.debug.*`、`moozu.pay.mock-channels-enabled` 为 true；`moozu.app.wechat.mode` 非 REAL；`unsubscribed-policy=ALLOW`；`moozu.rls.enable` 非 true；密钥含 `dev-only` 或等于仓库公开的开发值；缺 `moozu.audit.code-pepper`；`management...include` 含 `*`/`env`/`heapdump` 等；`springdoc.api-docs.enabled` 未关；Druid 控制台开启且无口令。
   - 启动完成后（S2）：平台超管仍是 admin123、种子演示账号 / 租户 / 演示 OAuth2 客户端未停用 → 拒绝服务（进程退出），按提示执行 `prod-harden.sql`。
2. **路径规范化**（S3、S4）：`ApiRequestFilter`（芋道）与三个 moozu 拦截器改用 `UrlPathHelper.defaultInstance.getPathWithinApplication(request)`。设备 / 网关签名仍用原始 URI（两端一致，不受影响）。
3. **网关本地接口口令**（S5）：`localApiToken` / `debugApi`，`config.ListenIsLoopback`；本机监听保持免口令（演练、端到端不变）。
4. **日志脱敏**（S6）、**actuator 收紧**（S7）、**点单数量上限**（S9）。
5. **断网点单凭证**（S13，G1）：凭证 = `base64url("v1|租户|门店|网关设备编号|会话|包房|过期毫秒") . base64url(HMAC-SHA256(子密钥, 前半段))`，子密钥 = `hex(HMAC-SHA256(网关设备密钥, "moozu-guest-offline-pass|v1"))`；有效期 = min(顾客会话令牌过期, 24 小时)，会话结束后网关按"会话不是该包房当前会话"拒绝；凭证只能给自己的包房点单。门店没登记网关时不签发。设备密钥轮换后旧凭证失效（顾客重新扫码即可）。
6. **断网顾客点单界面**（S14，G2）：
   - 网关店内地址：网关随设备通道轮询上报 `guestBaseUrl`（配置或自动取监听网卡的私网 IPv4），云端只存 / 只下发私网 IPv4 字面地址（`GuestBaseUrls`），且只给签凭证的那台网关的地址。
   - 包房级凭证：载荷 `v1|租户|门店|网关|LOCAL|包房|过期|签发`，同一子密钥；云端只在"门店网关持租约且心跳不新鲜 + 云端没有该房当前会话"时签发（扫已有会话的房时作为第二张凭证附带，网关依次尝试）。网关只接受本地 `offline=1 且 cloud_id 为空` 的当前会话，签发时间 ≥ 开台时间 − 2 分钟（防旧凭证用于后来的会话）；云端已有会话的房只认会话凭证。
   - 店内码（顾客手机只有店内 Wi-Fi、拿不到云端凭证）：安装时按 `GET /local/guest/stickers`（需本地口令）打印每间包房的桌贴二维码 `http://<网关>/guest/#room=<包房>&k=<包房密钥>`，包房密钥 = `hex(HMAC(子密钥, "room-sticker|包房"))[:20]`（不可由包房号推算、网关密钥轮换后需重印）。网关只在断网、该房正在消费时签发 `GW:<本地会话>` 凭证（2 小时、结账即失效）。风险评估：需要同时具备"该包房的桌贴码"与"断网期间连入店内 Wi-Fi"，加单只进该包房本次账单、出品送该包房、数量上限 `maxQuantity`、小票标"扫码"，结账核对可发现——不增加员工操作、可接受；店内 Wi-Fi 建议与收银 / 设备网段隔离。
   - 幂等：顾客端在线失败转离线沿用同一客户端键，网关记 `g:<云端会话|L>:<键>`（= 云端顾客点单键），恢复重放时云端按键去重；网关同时按云端幂等键镜像点单，在线其实已成功的单断网再下会被识别为重复（不记账、不打印）。

7. **出品单去重与断网呼叫**（S15，G3）：
   - 出品单：云端出品单经设备通道下发给本门店网关（`svc.ticket`，消息 ID `svct-<出品单编号>`），网关与离线本地打印共用 `printed_tickets(点单幂等键, 档口)`，同一键同一档口只打一张；云端出品单在网关确认（`svc.ticket.done`）前保持待出品，网关轮询时重发未确认的；重放的离线点单不会再下发。顾客 / 员工的点单幂等键本身已按会话隔离（顾客 `g:<会话>:<客户端键>`），不同包房撞不到。
   - 断网呼叫：`POST /local/guest/call` 只在断网时受理、凭断网凭证（同 S13 / S14），只能呼叫自己的包房；合并窗口防连按刷屏 / 刷打印；恢复后重放渠道 GUEST，云端同会话同类型未完成呼叫合并。员工呼叫列表 / 完成沿用 E3 的 `/admin-api/*` 离线处理（断网不校验员工令牌，依赖店内网段隔离）。

8. **断网收银新增暴露面**（H1，2026-12-22 自查）：
   - 云端新增 `GET /edge/sync/snapshot`：须 `edge:gateway:sync` 权限 + 网关签名 + 当前租约令牌，受租户 / 门店隔离；返回未结会话与已发布规则，不含密钥、手机号。网关本地库因此多了会员编号与等级（无姓名手机）。
   - 网关新增 `GET /pos/estimate`：在需要本地口令的接口里，没有新增免登录路径。
   - 网关能让云端按"店内实收"改账单应收（差额写明细）：只在离线重放里、须签名与租约，差额必进每日对账与高等级异常事件；持有网关设备密钥的人本来就能上传现金收款命令。

9. **员工断网页新增暴露面**（H2，2026-12-22 自查）：
   - 凭证由云端用本店网关设备密钥派生的子密钥签发，限本租户 / 本店 / 本网关，只含签发时的权限；签发接口须登录且有本店权限。
   - 签名密钥 `key` 从不发给网关，每次请求单独签名（方法、路径、时间、随机数、请求体摘要）：嗅探到凭证、原样重放、篡改请求体均拒绝（端到端已测）；顾客凭证不能冒充员工。
   - 每个接口在网关检查权限，技师只能动自己的钟；操作不借用网关的店长令牌，命令带操作人，云端按本人记账。
   - 页面 CSP 不允许内联脚本、`no-store`；凭证与 key 走 URL 片段并立即清除；返回地址只认签发时的来源；退出登录清除凭证。Service Worker 不缓存业务接口和业务页面。
   - 残留风险：① 网关是 http，同一网络里主动冒充网关的人可以改写页面，员工设备必须与顾客 Wi-Fi 分开；② 断网时网关不知道员工已停用，凭证最长 12 小时后失效（可调小 `moozu.device.staff-pass-ttl-minutes`）；③ 凭证存在浏览器本地，共用电脑要退出登录。

10. **顾客自助预订**（I1，2026-12-22 自查）：
   - 身份只取自登录令牌（member-token），下单必须已授权手机号；看、取消、付款都核对账号是本人，不是本人一律返回"预订不存在"；没有账号的令牌直接当没有预订，不会查成"不限账号"。
   - 跨门店只读本人的预订（租户拦截 + 行级安全仍生效，已登记隔离白名单），写入都切到预订所在门店；别的品牌的门店、预订都查不到。
   - 可订查询只返回有房 / 紧张 / 已满，不返回包房号、数量、别人的预订；系统提前分的房号到店后才显示；店员填写的取消原因、备注不给顾客看。
   - 定金金额、币种只取服务端预订记录；付款走收银统一通道，回调先验签、再核对金额、按支付单号幂等。
   - 防刷：查询每人每分钟 60 次、写入 20 次（另有按 IP 的上限）；每人同时有效预订有上限；爽约多了须付定金或禁止；幂等键按账号隔离。限流不用芋道 `@RateLimiter`：它按 IP 时把参数也算进键，换参数就能绕过，触发时还会把令牌写进日志。
   - 残留风险：① 限流依赖 Redis，Redis 不可用时放行；② 不收定金的门店，有人用多个手机号仍可占满时段，需要时打开"必须付定金"；③ 真实微信支付、真实订阅消息未联调。

## 三、已核对、未发现问题的部分

- **免登录入口**（全部 `@PermitAll`）：顾客侧 `/app-api/*` 全部经 room-token / member-token（随机 32 / 40 位 base62，库里只存 SHA-256，会话结束即吊销，按令牌内门店切上下文 + 租户拦截 + RLS）；包房服务顾客接口经同一令牌且按会话过滤（撤回呼叫等按 sessionId 校验）；加钟确认令牌 192 位、一次性、只存摘要；播放盒 / 设备接口 HMAC 签名 + 时间窗 + 签名通过后登记 nonce 防重放 + 吊销在验签后判断；支付回调先按订单子商户验签、再核对金额、条件更新只入账一次，退款回调同理；模拟回调与调试接口仅在 `moozu.debug.*` 开关打开时加载，调试接口均要求 `super_admin`（芋道禁止租户创建该角色编码），平台调试另校验平台租户。
- **门店隔离**：`store-id` 请求头必须登录且是该门店有效员工或有 `store:store:all`（按头租户查门店，跨租户门店查不到）；`executeIgnore` / `@TenantIgnore` 用法与隔离白名单一致。
- **资金**：金额全部服务端计算（顾客付款额 = 应收 − 已收 − 付款中，幂等键按顾客令牌隔离）；可退额度条件累加 `refunded + amt ≤ paid`；储值条件扣减 + 流水 + 幂等；幂等唯一键全部以 `tenant_id` 开头（不会跨租户冲突）。
- **注入**：Mapper 无 `${}` 拼接；手写 SQL 拼接的只有门店迁移里由库结构自动发现的表名；排序字段无用户输入；规则确认单 HTML 导出全部字段转义；前端 moozu 页面与小程序无 `v-html` / `rich-text`。
- **秘密**：生产密钥均为配置注入（`application-prod.yaml` 由 D2 提供，均无默认值）；手机号只存密文 + 盲索引、接口默认脱敏、明文查看有审计；日志无令牌 / 密钥输出。
- **令牌**：管理端访问令牌 30 分钟、刷新 30 天（芋道 OAuth2 客户端配置）；代登录令牌限时（默认 30 分钟）、每次请求校验状态与租户；顾客会话令牌最长 12 小时且随会话结束失效；登录令牌 7 天、可登出吊销。

## 四、依赖漏洞（OSV 批量查询，2026-12-10）

- 后端 `yudao-server` 运行期依赖 303 个（不含芋道自身模块）：**无已知漏洞**。
- 网关 Go 模块：标准库 go1.24.7 命中 60+（见 S10）；`golang.org/x/mod`、`x/sys` 命中项为构建期 / Windows 专用，不影响。
- 管理后台 lockfile 命中 214 条、小程序 65 条：运行时相关的见 S11，其余为构建 / 开发服务器依赖。
- 复查方法：`mvn -o dependency:list -pl yudao-server -DincludeScope=runtime`、`go list -m all`、两个 `pnpm-lock.yaml` → `https://api.osv.dev/v1/querybatch`（只发送公开包名与版本）。

## 五、上线清单（与部署文档合并）

1. `SPRING_PROFILES_ACTIVE=prod`（安全闸会拒绝带调试 / 模拟配置的启动）。
2. 首次启动后按提示执行 `backend/scripts/db/prod-harden.sql`（`admin_hash` 用 BCrypt 摘要传入），再启动。
3. 网关：`listen` 非本机时配置 `localApiToken`，收银台带 `Authorization: Bearer`；配置文件 0640。
4. 用 Go ≥ 1.26.12 编译网关；前端升级 axios / dompurify / vue-i18n 后再打生产包。
