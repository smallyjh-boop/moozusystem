# 业务规则（行业默认值 + 规则确认单）

## 这次的决定（2026-12-10）

用户决定：**业务规则先按行业规范处理，最后给一张确认单，允许每家品牌或门店微调。**

- 下面每条都写明"采用的行业默认值""能在哪一层调整""对应配置键"。凡是品牌或门店可能想不一样的，都做成了配置项（登记在配置注册表，代码里有中文名、分类、默认值、可选值和说明），读取顺序 **门店 → 品牌 → 平台默认**，门店只存与品牌不同的值。
- 管理后台 **门店管理 → 规则确认单**（`/moozu-store/rule-sheet`，接口 `/admin-api/store/rule-sheet/*`）：按分类列出全部可调整规则，显示平台默认 / 品牌值 / 门店值 / 当前生效值及来源，可直接修改（品牌层、门店层分开）；品牌或门店负责人点"确认整单"签字，系统记录确认人、时间、范围和每条规则当时生效值的快照（只追加，可打印）。确认后再改规则，页面提示"确认后有改动"，需要重新确认。
- 层级说明：**品牌** = 品牌（租户）统一设置，各门店默认沿用；**门店** = 单店可以覆盖品牌值；**不可调整** = 写死在代码或属于平台 / 协议行为，原因见"说明"。
- 平台订阅计费类（第 11–20 条）不是门店 / 品牌的经营规则，不进确认单，仍由平台在平台设置里管理。
- 第 54 条是缺陷修复（已改为按门店时区显示），不做成配置。

## 一、钟房与技师

| # | 规则 | 采用的行业默认值 | 可调整层级 | 配置键 / 说明 |
|---|---|---|---|---|
| 1 | 退钟后技师排队位置 | 未上钟退钟回原位置；上钟后退钟排队尾 | 品牌、门店 | `clock.refund.queuePosition`：RESTORE_IF_NOT_STARTED（默认）/ ALWAYS_RESTORE 一律回原位 / ALWAYS_TAIL 一律排队尾 |
| 2 | 休息回来排队位置 | 排队尾 | 品牌、门店 | `clock.rest.returnPosition`：TAIL（默认）/ KEEP 回到休息前的位置 |
| 3 | 提前下钟 | 仍收整钟，写提前下钟审计（容差 5 分钟） | 品牌、门店 | `clock.finish.earlyChargeMode`：FULL（默认）/ HALF_CLOCK 按实际时长每半钟一档、不足半钟按半钟；容差 `clock.finish.earlyToleranceMinutes`（5） |
| 4 | 超时部分 | 没有顾客确认就不收费，写审计（容差 5 分钟） | 容差、超时转加钟：品牌、门店；"未确认不收费"不可调整 | `clock.finish.overtimeGraceMinutes`（5）。超时收费必须走顾客确认加钟，这是防飞单底线，不做开关。**E4 已做**：`clock.overtime.offerExtension`（false）开启后，超过计划下钟 + 容差仍未下钟时，系统给顾客发"是否加钟"（加钟确认码 + 订阅消息，小程序包房页也提示），顾客确认后按加钟计费；不确认仍不收费。超时加钟一律须顾客确认（不受 `clock.extension.requireCustomerConfirm` 影响）；同一超时区间只邀请一次 |
| 5 | 加钟 | 按整钟加；须顾客确认；同一个钟同时只能有一个待确认加钟；确认有效期 10 分钟 | 品牌、门店（确认开关、有效期） | `clock.extension.requireCustomerConfirm`（true）、`clock.extension.confirmTtlMinutes`（10）。半钟加钟可另建 30 分钟服务项目；"同时只一个待确认"不可调整（防重复计费） |
| 6 | 退钟免授权宽限 | 上钟 10 分钟内退钟免授权、不计费 | 品牌、门店 | `clock.refund.graceMinutes`（10） |
| 7 | 提成基数 | 写入账单的金额（含加钟、提前下钟减收后按实收）；点钟奖励每个钟只算一次 | 品牌（提成规则） | 在提成规则（规则引擎 COMMISSION，`/trade/rule/publish`）里调整系数和奖励；技师等级 `clock.technician.levels`（品牌） |
| 8 | 业绩归属 | 按派钟时的营业日、按排钟门店统计；借调技师提成暂归排钟门店 | 不可调整 | 统一口径保证跨店汇总可比；跨店借调结算列入以后 |
| 9 | 多钟同客位 | 一个客位允许同时多个钟（四手按摩） | 品牌、门店 | `clock.seat.allowConcurrentOrders`（true） |
| 10 | 轮钟策略 | 按上次下钟时间先后；点钟后不保留轮钟位置 | 品牌、门店 | `clock.rotation.strategy`（FIFO_BY_LAST_END / LEAST_CLOCKS_TODAY）、`clock.rotation.requestedKeepsPosition`（false） |

## 二、平台订阅计费（不进确认单，平台设置）

| # | 规则 | 采用的默认值 | 可调整层级 | 说明 |
|---|---|---|---|---|
| 11 | 出下一期账单 | 到期前 7 天 | 平台 | 平台计费规则，按套餐 / 平台设置 |
| 12 | 宽限期 | 7 天 | 平台（按套餐） | 套餐的宽限天数 |
| 13 | 年付 | 按 10 个月收费 | 平台 | 平台定价 |
| 14 | 不限配额的套餐 | 按实际门店 / 包房数计价 | 平台 | 平台定价 |
| 15 | 短信、AI 超额 | 不阻断，计超额费 | 平台 | 平台定价 |
| 16 | 包房超额计算 | 每日快照，缺的日期沿用前一天 | 平台 | 计费算法 |
| 17 | 中途减门店 / 包房 | 负数明细计入下一期账单 | 平台 | 计费算法 |
| 18 | 到期后只读 | 宽限期过后，每家门店在自己的下一个营业日切换时刻转只读 | 平台 | 订阅状态机 |
| 19 | 代登录禁止写的接口 | 交易、会员、支付、平台、用户、权限、角色、租户 | 平台 | 安全策略 |
| 20 | 没有订阅的品牌（生产） | 拒绝；本地开发放行 | 平台 | `moozu.platform.entitlement.unsubscribed-policy` |

## 三、设备与网关

| # | 规则 | 采用的行业默认值 | 可调整层级 | 配置键 / 说明 |
|---|---|---|---|---|
| 21 | 禁止升级时段 | 门店当地 18:00–04:00 | 品牌、门店 | `device.upgrade.blackoutStartHour`（18）、`device.upgrade.blackoutEndHour`（4）；两者相同表示不设禁止时段 |
| 22 | 手动通电（保洁）保持期 | 30 分钟，期内对账不改回断电 | 品牌、门店 | `device.power.manualHoldMinutes`（30）；手动操作时仍可逐次填写 |
| 23 | 设备离线判定 | 30 秒无心跳 | 不可调整（平台设置） | 协议参数，影响心跳与通道资源，留在 `moozu.device.offline-after-ms` |
| 24 | 断网时开台 / 结账 | 网关本地直接合闸 / 断电 | 不可调整 | 断网营业的安全行为，由网关保证 |

## 四、防飞单与报表

| # | 规则 | 采用的行业默认值 | 可调整层级 | 配置键 / 说明 |
|---|---|---|---|---|
| 25 | 打折、冲销免授权阈值 | 各 50 元 | 品牌、门店 | `audit.auth.discountFreeLimit`（5000 分）、`audit.auth.voidFreeLimit`（5000 分） |
| 26 | 免单 / 赠送 | 负数调整抵掉全部明细即算免单，总要授权；零价商品算赠送，要授权 | 赠送：品牌、门店；免单不可调整 | `audit.auth.giftRequiresAuth`（true）。免单必须授权是防飞单底线 |
| 27 | 有授权权限的人自己操作 | 算本人授权（仍写审计） | 品牌、门店 | `audit.auth.selfGrantAllowed`（true）；false 时必须另一个人出授权码 / 远程审批，本人生成的码也不行 |
| 28 | 网关离线期间的敏感操作 | 不拦截，日报标"未验证" | 不可调整 | 离线时无法在线验证授权，只能事后审计 |
| 29 | 营收口径 | 营业日内已结清账单的应收；转房的单记在最后所在包房 | 不可调整 | 统一报表口径，保证多店汇总可比 |
| 30 | 通电无会话 | 5 分钟记异常，超过 30 分钟为高等级 | 品牌、门店 | `audit.recon.powerNoSessionMinutes`（5）、`audit.recon.powerNoSessionHighMinutes`（30） |
| 31 | 日报生成时间 | 营业日结束后 60 分钟 | 品牌、门店 | `report.daily.delayMinutes`（60） |

## 五、收银与支付

| # | 规则 | 采用的行业默认值 | 可调整层级 | 配置键 / 说明 |
|---|---|---|---|---|
| 32 | 已结账退款 | 账单不动，退款单单独记录；**在退款发生的营业日冲减营业额** | 品牌、门店 | `report.daily.refundMode`：REFUND_DAY（默认）/ ORIGINAL_DAY 冲减原营业日（原营业日日报需重跑）/ NONE 不冲减只单列。日报新增"退款金额""净营业额" |
| 33 | 储值部分退款 | 按原消费的本金 / 赠送比例退回，赠送金向下取整 | 不可调整 | 退款必须原路冲回原拆分，否则储值账本对不上；消费时的拆分策略可调：`trade.sv.splitStrategy`（品牌） |
| 34 | 分账上限 | 30% | 不可调整（平台设置） | 微信 / 支付宝服务商的通道限制，`moozu.pay.profit-share-max-bps` |
| 35 | 团购券撤销 | 只能整张撤销 | 不可调整 | 美团 / 抖音平台只支持整券撤销 |
| 36 | 顾客在线自助付款 | 店员先"开始结账"算出房费后，顾客才能按应收付款 | 品牌、门店（自助结账开关） | **E4 已做**：`trade.selfCheckout.enabled`（false）开启后，顾客可在小程序账单页"自助结账"：与店员开始结账同一套计价（房费、折扣、低消），冻结应收后直接小程序支付；有进行中的钟、待确认加钟、未出品点单时拒绝；重复点 / 与店员同时操作幂等互斥（账单行锁）；未付款前店员仍可取消结账 |
| — | 误开台取消宽限 | 开台 5 分钟内且无明细可直接取消 | 品牌、门店 | `trade.session.cancelGraceMinutes`（5） |

## 六、包房服务、预订、挂账

| # | 规则 | 采用的行业默认值 | 可调整层级 | 配置键 / 说明 |
|---|---|---|---|---|
| 37 | 商品门店未设置时 | 默认上架 | 品牌、门店 | `service.product.defaultOnShelf`（true） |
| 38 | 房型预订容量 | 时段重叠就占一间（保守） | 不可调整 | 防超订；精确容量算法列入以后 |
| 39 | 爽约 / 取消 | 爽约没收定金；取消退定金 | 品牌、门店 | `service.reservation.forfeitDepositOnNoShow`（true）、`service.reservation.freeCancelMinutes`（0 = 取消一律退；>0 时开始前不足该分钟数取消的没收）、保留时间 `service.reservation.holdMinutes`（15）；前台取消时也可逐单指定；前台可手动标记爽约（已过保留时间，或经理强制），定金按同一配置没收 / 退回并写审计 |
| 40 | 定金抵扣 | 必须整额，不支持部分抵扣或差额退款 | 不可调整 | 资金规则，部分抵扣是新功能 |
| 41 | 挂账逾期 | 过了到期日（月末 + 账期天数）未结清；有逾期时暂停挂账 | 暂停开关：品牌；账期天数：按挂账单位 | `service.corp.blockWhenOverdue`（true） |
| 42 | 挂账还款 | 按挂账先后核销 | 不可调整 | 会计核销规则；指定对账单核销是新功能 |
| 43 | 存酒到期日 | 含当天；默认保存 30 天 | 天数：品牌、门店 | `service.wine.defaultKeepDays`（30）；"含当天"是定义，不调整 |
| 44 | 呼叫超时 | 5 分钟打标记，不升级通知 | 分钟：品牌、门店 | `service.call.timeoutMinutes`（5）；升级通知是新功能 |
| 45 | 爽约次数 | 按门店统计 | 不可调整（本期） | 品牌级统计要跨门店查询，需按可访问门店过滤，列入以后 |

## 七、会员与营销

| # | 规则 | 采用的行业默认值 | 可调整层级 | 配置键 / 说明 |
|---|---|---|---|---|
| 46 | 会员通用范围 | 品牌通用 | 品牌 | `member.scope`（BRAND / HOME_STORE） |
| 47 | 频控与退订 | 只拦消息，不拦券 | 品牌 | `marketing.unsubscribe.blockCoupon`（false；true 时退订的会员也不发券）、频控 `marketing.freq.windowDays`（7）、`marketing.freq.maxTouches`（3） |
| 48 | 老系统导入时本品牌已有会员 | 跳过，不合并余额 | 不可调整 | 合并余额有资金风险，需人工核对 |
| 49 | 次卡适用项目 | 按账单明细名称匹配 | 不可调整 | 商品编码上线后改按编码 |
| 50 | 积分抵现 | 上限为应收的 50%；1 积分抵 1 分钱 | 品牌 | `member.points.maxRedeemBps`（5000）、`member.points.cashPerPoint`（1） |
| 51 | 退卡金额 | 操作员填写；系统建议 = 实收 × 剩余次数 / 总次数 | 不可调整 | 退卡需人工判断 |
| 52 | 营销效果归因 | 最近一次触达，窗口 7 天 | 窗口：品牌 | `marketing.attributionDays`（7） |
| 53 | 次卡 / 券 / 积分抵扣时机 | 只能在开始结账后抵扣 | 不可调整 | 金额在结账时才算定，提前抵扣会与房费、折扣冲突；每单用券数可调 `marketing.coupon.maxPerBill`（1，品牌 / 门店） |

## 八、顾客端小程序

| # | 规则 | 采用的行业默认值 | 可调整层级 | 配置键 / 说明 |
|---|---|---|---|---|
| 54 | 加钟确认页"预计结束时间" | **按门店时区显示**（已修复） | 不可调整 | 缺陷修复：加钟预览返回门店时区 `timezone`，顾客确认页按门店时区显示 |
| 55 | 多人扫码同一包房 | 每个人都能切歌、删歌 | 品牌、门店 | `karaoke.guest.controlPermission`：ALL（默认）/ BOUND_MEMBER 只有绑定本单的会员能切歌、删歌、置顶、控制播放（其他人只能点歌）；顾客端可调 `/app-api/karaoke/control-permission` 决定是否显示按钮 |

## 其他已登记、也在确认单上的配置

`store.roomStatus.overtimeMinutes`（360）、`store.roomStatus.settleStaleMinutes`（15）、`audit.auth.codeTtlMinutes`（5）、`audit.auth.remoteTtlMinutes`（10）、`audit.recon.powerDiffMinutes`（10）、`audit.recon.songOutsideSessionMinutes`（5）、`report.ai.pushEnabled`（true）、`service.order.maxQuantityPerLine`（50）、`service.reservation.soonMinutes`（60）、`service.reservation.maxHours`（12）、`member.points.ruleId`、`member.points.expiryPolicy`、`member.points.expiryDays`、`app.member.autoRegister`（true）。
