# 上游信息（芋道 yudao-ui-admin-vue3）

- 仓库：https://github.com/yudaocode/yudao-ui-admin-vue3
- 分支：`master`（远端只有 master / dev 和若干功能分支，没有与后端 `master-jdk25` 对应的分支；vue3 管理后台的 master 同时对接后端 master 与 master-jdk17/jdk25 系列）
- 提交：`09932226b1a2350dabbbad4b2e9ea52855a1d86d`（2026-11-29，v2026.11 发布）
- 导入方式：浅克隆后整体拷贝（不带 `.git`），2026-12-10
- 技术栈：Vue 3.5 + Element Plus 2.14 + Vite 8 + TypeScript 6 + Pinia；Node 22、pnpm 10

## 裁剪（不用的模块）

- 删除 `src/views`、`src/api` 下：ai1、bpm、crm、erp、fms、hrm、im、iot、mall、member、mes、mp、oa、pay、pms、report、wms
- 删除组件：AppLinkInput、DiyEditor、MagicCubeEditor、SimpleProcessDesignerV2、bpmnProcessDesigner、Tinyflow；`src/store/modules/mall`；`src/assets/audio`、`src/assets/ai1`；README 截图目录 `.image`
- `src/router/modules/remaining.ts`：只保留 redirect、首页、个人中心、字典数据、代码生成、定时任务日志、登录、SSO、社交登录、403/404/500
- 保留：系统管理（system）、基础设施（infra）、登录、个人中心、首页
- package.json 依赖暂未精简（bpmn、three 等仍在依赖里但不再被引用，不进产物）；以后合并上游时再决定是否删除

## 对上游文件的改动（合并上游时注意）

| 文件 | 改动 |
|---|---|
| `.env` | 标题、端口 48097、关闭验证码 / 文档提示 / 百度统计、关闭 API 加密（后端 `yudao.api-encrypt.enable=false`） |
| `.env.local` | `VITE_BASE_URL` 留空走同源 + `VITE_PROXY_TARGET`（开发代理目标） |
| `vite.config.ts` | 开启 `/admin-api` 开发代理，目标取 `MOOZU_PROXY_TARGET` 环境变量或 `VITE_PROXY_TARGET` |
| `vite.config.ts`（分包） | echarts + zrender + tslib 放同一个 chunk：原配置循环依赖，生产包首页报 `W is not a function` 并不停刷新 |
| `src/config/axios/service.ts`、`src/main.ts`、`src/store/modules/user.ts` | 接入断网切换（H2）：上报请求成败、登录后取断网凭证、退出时清除 |
| `package.json` | 新增 `build` 脚本（等同 build:prod）；新增依赖 `konva` |
| `src/config/axios/service.ts` | 已登录时自动带 `store-id` 请求头（跳过 `/store/store/my-list`、`/system/auth/`；单请求可用 `headers.isStore=false` 关闭） |
| `src/utils/auth.ts` | `getStoreId / setStoreId / removeStoreId` |
| `src/hooks/web/useCache.ts` | 退出登录时清当前门店 |
| `src/layout/components/ToolHeader.vue` | 顶栏用门店切换（StoreSwitch）替换 FMS 账套切换 |
| `src/components/Editor/src/Editor.vue` | 去掉 BPM 打印模板插件注册 |
| `src/router/modules/remaining.ts` | 见上方裁剪 |
| `.gitignore` | 忽略 `smoke/*.png`（注意：仓库根 .gitignore 忽略 `.env`，上表 `.env` 的改动不在仓库里，本地需自建，见 docs/HANDOVER.md A2 条） |

## moozu 新增

- 断网自动切换（H2）：`src/utils/offline/`、`public/offline-sw.js`（Nginx 须对它禁缓存）；冒烟 `smoke/offline-switch-smoke.cjs`（由 `offline_staff_e2e.py` 拉起）、单测 `smoke/offline-detector.test.mjs`
- `src/api/moozu/`：门店、房态、营业、楼层地图接口
- `src/store/modules/moozuStore.ts`：当前门店（my-list + 本地保存）
- `src/layout/components/StoreSwitch/`：顶栏门店切换
- `src/views/moozu/roomStatus`（房态：列表 / 网格 / 地图）、`src/views/moozu/cashier`（收银台）、`src/views/moozu/floorMap`（地图编辑器，Konva）；菜单见 Flyway `V2.9.0__moozu_floor_map.sql`（900600–900622）
- `smoke/smoke.cjs`：Playwright 冒烟脚本
- A1 管理页面：`src/views/store/`（经营主体、门店 + 开店向导、楼层 / 包房 / 客位、门店员工、配置项）、`src/views/clock/`（服务项目、技师、看板 + 钟单、审计、提成）、`src/views/member/`（档案 + 标签、等级、卡种、次卡、积分、导入、手机号查看审计）、`src/views/marketing/`（券、人群、活动、触达、效果）；接口 `src/api/moozu/{storeBase,clock,member,marketing}.ts`；冒烟 `smoke/admin-a1-smoke.cjs`。芋道上游原有的 `views/member`（会员中心）已在裁剪时删除，现 `views/member` 是 moozu 的
- 注意：`.env` 被 `.gitignore` 忽略，上表"对上游文件的改动"里的 `.env` 实际未入库
- 第二批（A2）：`src/api/moozu/{pay,service,audit,device,platform,benefit}.ts`；页面按后端菜单 component 放在 `src/views/pay|service|audit|report|device|platform/`（注意：芋道 V1 基线的"支付管理 → 支付订单 / 退款订单"菜单 component 也是 `pay/order/index`、`pay/refund/index`，现在会打开 moozu 的页面；上游 pay 视图已裁掉）；共用件 `src/views/moozu/backoffice/`；冒烟 `smoke/admin-a2-smoke.cjs`
