/**
 * 管理后台第二批页面冒烟（Playwright）：收银 / 包房服务 / 报表与防飞单 / 设备 / 平台运营。
 *
 * 流程：建商品上架 → 开台 → 员工点单 → 收银台模拟微信扫码收一部分、团购券收一部分、现金收完 → 部分退款 → 交班
 *      → B2：退款页按营业日选账单（日期框默认门店营业日）、未退过款的微信收款直接显示可退、当日退款 / 核销 / 支付单按营业日列表
 *      → 建预订并到店；再建一个预订「标记爽约」（经理强制）并在详情看到审计
 *      → 建挂账单位、挂账结账 → 出月结单 → 生成授权码 → 营业日报、AI 日报 → 设备注册一台
 *      → 平台超管看套餐和看板 → 其余新页面逐个打开；全程收集控制台错误，有则失败。
 *
 * 前提：后端已启动且打开调试开关（moozu.debug.pay-mock-enabled、mock-channels-enabled，本地配置默认打开），
 *      平台管理员 admin/admin123（租户 1）；前端 `pnpm dev` 已启动并代理到该后端。
 * 用法（在 frontend/admin 目录）：
 *   MOOZU_PROXY_TARGET=http://localhost:48087 pnpm dev --port 48097   # 另开终端
 *   FRONT_URL=http://localhost:48097 node smoke/admin-a2-smoke.cjs
 * 截图写到 smoke/a2-*.png（不提交）。
 */
const { chromium } = require('playwright')
const path = require('path')

const FRONT = process.env.FRONT_URL || 'http://localhost:48097'
const API = FRONT + '/admin-api'
const OUT = __dirname
const SUFFIX = Date.now().toString(36).slice(-5).toUpperCase()

let token
let storeId

async function api(method, url, { store, body } = {}) {
  const headers = { 'Content-Type': 'application/json', 'tenant-id': '1' }
  if (token) headers.Authorization = 'Bearer ' + token
  if (store) headers['store-id'] = String(store)
  const res = await fetch(API + url, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined
  })
  const json = JSON.parse(await res.text())
  if (json.code !== 0) throw new Error(`${method} ${url} → ${json.code} ${json.msg}`)
  return json.data
}

/** 接口准备：门店（1F 4 间 K歌中包 + 1 间足疗）、美团子商户 + 模拟平台发一张团购券 */
async function prepare() {
  token = (
    await api('POST', '/system/auth/login', { body: { username: 'admin', password: 'admin123' } })
  ).accessToken
  const entity = await api('POST', '/store/legal-entity/save', {
    body: { name: 'A2冒烟公司' + SUFFIX, entityType: 1 }
  })
  const storeName = 'A2冒烟店' + SUFFIX
  storeId = await api('POST', '/store/store/setup', {
    body: {
      legalEntityId: entity,
      code: 'A2' + SUFFIX,
      name: storeName,
      timezone: 'Asia/Shanghai',
      currency: 'CNY',
      floors: [
        {
          floorNo: 1,
          roomGroups: [
            { roomType: 'KTV_MEDIUM', count: 4 },
            { roomType: 'SPA', count: 1 }
          ]
        }
      ]
    }
  })
  const mtMch = 'mt' + SUFFIX
  await api('POST', '/pay/merchant/save', {
    store: storeId,
    body: {
      channel: 'MEITUAN',
      scopeStoreId: storeId,
      subMchId: mtMch,
      secret: 'mt-secret-' + SUFFIX,
      status: 0
    }
  })
  const [coupon] = await api('POST', '/pay/debug/mock/groupon/issue', {
    body: { platform: 'MEITUAN', subMchId: mtMch, dealName: '欢唱套餐券', amount: 1000, count: 1 }
  })
  return { storeName, coupon }
}

let page
let clockAdvanced = false
const consoleErrors = []
let currentStep = ''

async function main() {
  const { storeName, coupon } = await prepare()
  console.log('准备完成：门店', storeName, '团购券', coupon)
  const browser = await chromium.launch()
  page = await browser.newPage({ viewport: { width: 1500, height: 950 } })
  // 忽略：芋道 V1 基线里本前端已裁掉模块的菜单（"未找到视图组件"）；沙箱里解析不到外网域名的资源（芋道布局里的外链图片）；
  // vite 开发服务器首次预构建依赖时的 504 Outdated Optimize Dep（页面会自动重载）
  const IGNORED = ['[菜单路由]', 'net::ERR_NAME_NOT_RESOLVED', 'Outdated Optimize Dep']
  page.on('requestfailed', (r) => {
    if (!r.url().startsWith(FRONT)) console.log('  [外部资源失败，忽略]', r.url().slice(0, 120))
  })
  page.on('console', (m) => {
    if (m.type() === 'error' && !IGNORED.some((x) => m.text().includes(x))) {
      consoleErrors.push(`[${currentStep}] ${m.text().slice(0, 300)}`)
      console.log('  [console]', m.text().slice(0, 300))
    }
  })
  page.on('pageerror', (e) => consoleErrors.push(`[${currentStep}] pageerror ${e.message}`))
  const shot = (name) =>
    page.screenshot({ path: path.join(OUT, 'a2-' + name + '.png'), fullPage: true })
  const step = (s) => console.log('  ✓', s)
  const tid = (id) => page.locator(`[data-testid="${id}"]`)
  // Element Plus 的 el-input 把 data-testid 透传到内部 input
  const fill = async (testId, value) => {
    const inner = page.locator(
      `[data-testid="${testId}"] input, [data-testid="${testId}"] textarea`
    )
    const target = (await inner.count()) > 0 ? inner.first() : tid(testId)
    await target.fill(value)
  }
  const pickOption = async (text) => {
    await page.locator('.el-select-dropdown__item:visible', { hasText: text }).first().click()
  }
  const selectIn = async (testId, text) => {
    await tid(testId).click()
    await pickOption(text)
  }
  const confirmBox = async () => {
    await page.locator('.el-message-box__btns .el-button--primary:visible').click()
  }
  const toast = (text) =>
    page.locator('.el-message', { hasText: text }).first().waitFor({ timeout: 15000 })
  const go = async (p, ready) => {
    currentStep = p
    await page.goto(FRONT + p)
    if (ready) await ready.waitFor({ timeout: 30000 })
    await page.waitForTimeout(600)
  }

  // 1. 登录 + 选门店
  currentStep = 'login'
  await page.goto(FRONT + '/login')
  // 显式填写租户 / 账号 / 密码（不依赖本地 .env 的默认登录值；.env 不入库）
  await page.getByPlaceholder('请输入用户名').first().waitFor({ timeout: 60000 })
  await page.waitForTimeout(1500)
  const tenantBox = page.getByPlaceholder('请输入租户名称').first()
  if (await tenantBox.count()) await tenantBox.fill('芋道源码')
  await page.getByPlaceholder('请输入用户名').first().fill('admin')
  await page.getByPlaceholder('请输入密码').first().fill('admin123')
  await page
    .getByRole('button', { name: /登\s*录/ })
    .first()
    .click()
  const storeSwitch = tid('store-switch')
  await storeSwitch.waitFor({ timeout: 90000 })
  await storeSwitch.click()
  await page.locator('.el-select-dropdown__item', { hasText: storeName }).click()
  await page.waitForTimeout(800)
  step('登录并选门店 ' + storeName)

  // 2. 微信子商户（品牌默认）走界面配置
  await go('/moozu-pay/merchant', tid('merchant-table'))
  await tid('merchant-add').click()
  await fill('merchant-submch', 'wx' + SUFFIX)
  await fill('merchant-secret', 'wx-secret-' + SUFFIX)
  await tid('merchant-save').click()
  await toast('已保存')
  await page.locator('[data-testid="merchant-table"]', { hasText: 'wx' + SUFFIX }).waitFor()
  if (!(await page.locator('[data-testid="merchant-table"]').innerText()).includes('****'))
    throw new Error('密钥没有脱敏显示')
  step('子商户配置：微信品牌默认，密钥只显示末 4 位')

  // 3. 上班登记备用金
  await go(
    '/moozu-pay/shift',
    page.locator('[data-testid="shift-open"], [data-testid="shift-current"]').first()
  )
  if (await tid('shift-open').count()) {
    await fill('shift-float', '100')
    await tid('shift-open').click()
    await tid('shift-current').waitFor()
  }
  step('上班登记备用金 100')

  // 4. 建商品 → 上架
  await go('/moozu-service/menu', tid('category-add'))
  await tid('category-add').click()
  await fill('category-name', '酒水' + SUFFIX)
  await tid('category-save').click()
  await toast('已保存')
  await tid('product-add').click()
  await fill('product-code', 'BEER' + SUFFIX)
  await fill('product-name', '啤酒' + SUFFIX)
  await fill('spec-price-0', '25')
  await tid('product-save').click()
  await page.locator('[data-testid="product-table"]', { hasText: '啤酒' + SUFFIX }).waitFor()
  await page.getByRole('tab', { name: '本店上架与价格' }).click()
  const shelfBtn = page
    .locator('[data-testid="store-menu-table"] .el-table__row', { hasText: '啤酒' + SUFFIX })
    .locator('[data-testid^="shelf-"]')
  await shelfBtn.waitFor()
  if ((await shelfBtn.innerText()).includes('下架')) {
    await shelfBtn.click() // 先下架再上架，走一遍两个动作
    await toast('已更新')
    await page.waitForTimeout(500)
  }
  await shelfBtn.click()
  await page
    .locator('[data-testid="store-menu-table"] .el-table__row', { hasText: '啤酒' + SUFFIX })
    .filter({ hasText: '在售' })
    .waitFor()
  await shot('menu')
  step('建分类 + 商品（25 元），本店下架再上架')

  // 5. 开台（房态页）
  await go('/moozu-front/room-status', tid('room-card-V101'))
  await tid('room-card-V101').click()
  await tid('action-open').click()
  await tid('open-confirm').click()
  await page.getByText('V101 已开台').waitFor()
  const rs = await api('GET', '/store/room-status/list', { store: storeId })
  const v101 = rs.rooms.find((r) => r.roomNo === 'V101')
  step('开台 V101')

  // 6. 员工点单 → 出品单
  await go('/moozu-service/order', page.getByRole('tab', { name: '员工点单' }))
  await page.getByRole('tab', { name: '员工点单' }).click()
  await selectIn('order-session', 'V101')
  const qty = page.locator(`[data-testid="qty-啤酒${SUFFIX}"] input`)
  await qty.waitFor()
  await qty.fill('2')
  await qty.press('Tab')
  await tid('order-place').click()
  await toast('已下单')
  await page.getByRole('tab', { name: '出品单' }).click()
  await page
    .locator('[data-testid="ticket-table"]', { hasText: '啤酒' + SUFFIX })
    .waitFor({ timeout: 15000 })
  await shot('order')
  step('员工点单 啤酒 × 2，出品单可见')

  // 7. 收银台：开始结账 → 微信扫码收 20 → 团购券 10 → 现金收完
  await go('/moozu-front/cashier?sessionId=' + v101.sessionId, tid('start-settle'))
  await tid('start-settle').click()
  await tid('pay-method').waitFor()
  await tid('benefit-panel').waitFor()
  const due = await tid('amount-due').innerText()
  await tid('pay-method').getByText('微信').click()
  await fill('channel-amount', '20')
  await tid('channel-create').click()
  await page
    .locator('[data-testid="channel-order"] img, [data-testid="channel-order"] canvas')
    .first()
    .waitFor()
  await shot('cashier-qrcode')
  await tid('mock-customer-pay').click()
  await page
    .locator('[data-testid="channel-order-status"]', { hasText: '成功' })
    .waitFor({ timeout: 20000 })
  await page
    .locator('[data-testid="bill-summary"]', { hasText: '¥20.00' })
    .waitFor({ timeout: 15000 })
  step(`应收 ${due}；模拟微信扫码收 20.00（显示二维码 → 顾客付款 → 轮询到成功）`)

  await tid('pay-method').getByText('团购券').click()
  await fill('cashier-groupon-code', coupon)
  await tid('cashier-groupon-prepare').click()
  await page.locator('[data-testid="groupon-pay"] .el-tag', { hasText: '可用' }).waitFor()
  await tid('cashier-groupon-redeem').click()
  await toast('团购券已核销')
  step('团购券核销 10.00')

  await tid('pay-method').getByText('现金').click()
  await page.waitForTimeout(500)
  await tid('pay-confirm').click()
  await tid('bill-paid').waitFor({ timeout: 15000 })
  await shot('cashier-paid')
  step('现金收完，已结清')

  // 8. 部分退款（现金 5 元）
  await tid('go-refund').click()
  await page.locator('[data-testid="refund-CASH"]').waitFor({ timeout: 20000 })
  await tid('refund-CASH').click()
  await fill('refund-amount', '5')
  await fill('refund-reason', '冒烟：顾客少要一瓶')
  await tid('refund-confirm').click()
  await toast('已退款')
  await page.locator('[data-testid="refund-table"]', { hasText: '已结账退款' }).waitFor()
  await shot('refund')
  step('部分退款 现金 5.00（原路、只追加）')

  // 8b. B2：按营业日选账单 / 列表（不再依赖"在台会话 + 本机最近账单"）
  const sessV101 = await api('GET', '/trade/session/get?id=' + v101.sessionId, { store: storeId })
  const bizDay = sessV101.session.businessDate
  // 清掉旧版本留下的"本机最近账单"缓存，证明选账单不靠它
  await page.evaluate(() =>
    Object.keys(localStorage)
      .filter((k) => k.startsWith('moozu-recent-bills'))
      .forEach((k) => localStorage.removeItem(k))
  )
  await go('/moozu-pay/refund', tid('bill-picker'))
  const refundDay = await page
    .locator('[data-testid="bill-picker-wrap"] .el-date-editor input')
    .first()
    .inputValue()
  if (refundDay !== bizDay) throw new Error(`日期框默认不是门店营业日：${refundDay} ≠ ${bizDay}`)
  await tid('bill-picker').click()
  await pickOption('V101')
  await tid('refund-WECHAT').waitFor({ timeout: 15000 })
  const wxRow = await page
    .locator('[data-testid="refundable-table"] .el-table__row', { hasText: '微信' })
    .innerText()
  if (!wxRow.includes('20.00')) throw new Error('未退过款的微信收款没有显示全额可退：' + wxRow)
  await page
    .locator('[data-testid="refund-day-table"]', { hasText: '冒烟：顾客少要一瓶' })
    .waitFor({ timeout: 15000 })
  await shot('refund-by-day')
  step(
    `退款页：日期框默认门店营业日 ${bizDay}，按营业日选 V101 账单；未退过款的微信 20.00 直接可退；当日退款列表可见`
  )

  await go('/moozu-pay/groupon', tid('groupon-day-table'))
  await page
    .locator('[data-testid="groupon-day-table"]', { hasText: coupon })
    .waitFor({ timeout: 15000 })
  await go('/moozu-pay/order', tid('order-table'))
  await page.locator('[data-testid="order-table"]', { hasText: '成功' }).waitFor({ timeout: 15000 })
  step('团购当日核销列表、支付单按营业日列表（默认当日）可见')

  // 9. 交班
  await go('/moozu-pay/shift', tid('shift-expected'))
  const expected = (await tid('shift-expected').innerText()).replace('¥', '')
  await fill('shift-counted', expected)
  await tid('shift-close').click()
  await toast('已交班')
  await tid('shift-open').waitFor()
  await page.locator('[data-testid="shift-table"]', { hasText: '已交班' }).waitFor()
  await shot('shift')
  step('交班：应有现金 ' + expected + '，实点一致')

  // 10. 预订 → 到店
  await go('/moozu-service/reservation', tid('rsv-create-open'))
  await tid('rsv-create-open').click()
  await selectIn('rsv-room', 'V102')
  await fill('rsv-guest', '王先生' + SUFFIX)
  await fill('rsv-mobile', '13700002222')
  await tid('rsv-create').click()
  await toast('已预订')
  await tid(`rsv-arrive-王先生${SUFFIX}`).waitFor({ timeout: 15000 })
  await shot('reservation')
  await tid(`rsv-arrive-王先生${SUFFIX}`).click()
  await confirmBox()
  await toast('已到店开台')
  await page.locator('[data-testid="rsv-table"]', { hasText: '已到店' }).waitFor()
  step('建预订（V102）并到店开台')

  // 10b. B2：另建一个预订（V103），未过保留时间 → 经理强制标记爽约 → 详情里看到审计
  // 到店后页面会打开详情抽屉，先关掉
  if (await page.locator('.el-drawer:visible').count()) {
    await page.keyboard.press('Escape')
    await page.locator('.el-overlay.is-drawer').first().waitFor({ state: 'hidden', timeout: 10000 })
  }
  await tid('rsv-create-open').click()
  await selectIn('rsv-room', 'V103')
  await fill('rsv-guest', '赵先生' + SUFFIX)
  await fill('rsv-mobile', '13700003333')
  await tid('rsv-create').click()
  await toast('已预订')
  await tid(`rsv-noshow-赵先生${SUFFIX}`).waitFor({ timeout: 15000 })
  await tid(`rsv-noshow-赵先生${SUFFIX}`).click()
  await fill('rsv-noshow-reason', '冒烟：电话说不来了')
  await tid('rsv-noshow-force').click()
  await tid('rsv-noshow-confirm').click()
  await toast('已标记爽约')
  await page
    .locator('[data-testid="rsv-table"] .el-table__row', { hasText: '赵先生' + SUFFIX })
    .filter({ hasText: '爽约' })
    .waitFor({ timeout: 15000 })
  await tid(`rsv-detail-赵先生${SUFFIX}`).click()
  await page
    .locator('[data-testid="rsv-audit-table"]', { hasText: '强制标记爽约' })
    .waitFor({ timeout: 15000 })
  await shot('reservation-no-show')
  await page.keyboard.press('Escape')
  step('预订 V103 经理强制标记爽约（必填原因），详情里有审计')

  // 11. 挂账单位 + 签单人
  await go('/moozu-service/corp', tid('corp-add'))
  await tid('corp-add').click()
  await fill('corp-code', 'C' + SUFFIX)
  await fill('corp-name', '星辰科技' + SUFFIX)
  await fill('corp-limit', '1000')
  await tid('corp-save').click()
  await toast('已保存')
  await page.getByRole('tab', { name: '签单人' }).click()
  await tid('signer-add').click()
  await fill('signer-name', '李经理')
  await tid('signer-save').click()
  await toast('已保存')
  step('建挂账单位（额度 1000）+ 签单人')

  // 12. V102 加单 → 结账 → 企业挂账收款
  const rs2 = await api('GET', '/store/room-status/list', { store: storeId })
  const v102 = rs2.rooms.find((r) => r.roomNo === 'V102')
  await go('/moozu-front/cashier?sessionId=' + v102.sessionId, tid('cashier-add-item'))
  await fill('cashier-item-name', '果盘')
  await fill('cashier-item-price', '30')
  await tid('cashier-add-item').click()
  await toast('已加单')
  await tid('start-settle').click()
  await tid('pay-method').getByText('企业挂账').click()
  await selectIn('corp-customer', '星辰科技' + SUFFIX)
  await selectIn('corp-signer', '李经理')
  await tid('corp-charge').click()
  await tid('bill-paid').waitFor({ timeout: 15000 })
  step('V102 挂账结账')

  // 13. 月结对账单
  await go('/moozu-service/corp', tid('corp-table'))
  await page
    .locator('[data-testid="corp-table"] .el-table__row', { hasText: '星辰科技' + SUFFIX })
    .click()
  await page.getByRole('tab', { name: '挂账记录' }).click()
  await page.locator('[data-testid="corp-charge-table"] .el-table__row').first().waitFor()
  await page.getByRole('tab', { name: '月结对账单' }).click()
  await tid('statement-generate').click()
  await toast('对账单')
  await page.locator('[data-testid="statement-table"] .el-table__row').first().waitFor()
  await shot('corp')
  step('出本月月结对账单')

  // 14. 经理授权码
  await go('/moozu-audit/auth', tid('auth-generate'))
  await tid('auth-generate').click()
  await tid('auth-code-result').waitFor()
  const codeText = await tid('auth-code-result').innerText()
  if (!/\d{8}/.test(codeText)) throw new Error('没有看到 8 位授权码：' + codeText)
  await page.getByRole('tab', { name: '敏感操作审计' }).click()
  await tid('auth-oplog').waitFor()
  step('生成授权码 ' + codeText.match(/\d{8}/)[0])

  // 15. 营业日报（营业日取会话的营业日）+ AI 日报
  const sess = await api('GET', '/trade/session/get?id=' + v101.sessionId, { store: storeId })
  const bizDate = sess.session.businessDate
  // 日报只能在营业日结束后生成：前拨交易调试时钟一天（moozu.debug.clock-enabled，进程内全局，结束时复位）
  await api('POST', '/trade/debug/clock/advance?minutes=1440')
  clockAdvanced = true
  const setDate = async () => {
    const input = page.locator('.el-date-editor input').first()
    if ((await input.inputValue()) !== bizDate) {
      await input.fill(bizDate)
      await input.press('Enter')
      await page.waitForTimeout(800)
    }
  }
  const setPickerDate = async (d) => {
    const input = page.locator('[data-testid="bill-picker-wrap"] .el-date-editor input').first()
    await input.waitFor()
    if ((await input.inputValue()) !== d) {
      await input.fill(d)
      await input.press('Enter')
      await page.waitForTimeout(800)
    }
  }
  await go('/moozu-audit/daily', tid('daily-generate'))
  await setDate()
  await tid('daily-generate').click()
  await tid('daily-revenue').waitFor({ timeout: 20000 })
  const revenue = await tid('daily-revenue').innerText()
  await page.getByRole('tab', { name: '收款方式' }).click()
  await tid('dim-PAY_METHOD').waitFor()
  await shot('daily')
  step(`营业日报 ${bizDate}：营收 ${revenue}`)

  await go('/moozu-audit/ai', tid('ai-generate'))
  await setDate()
  await tid('ai-generate').click()
  await tid('ai-report').waitFor({ timeout: 20000 })
  await shot('ai')
  step('AI 日报生成并显示')

  // 16. 设备注册
  await go('/moozu-device/device', tid('device-register-open'))
  await tid('device-register-open').click()
  await fill('device-code', 'relay-' + SUFFIX.toLowerCase())
  await tid('device-register').click()
  await tid('device-credential').waitFor()
  await page.keyboard.press('Escape')
  await page
    .locator('[data-testid="device-table"]', { hasText: 'relay-' + SUFFIX.toLowerCase() })
    .waitFor()
  await shot('device')
  step('注册继电器一台，密钥只显示一次')

  // 17. 平台超管：套餐、看板
  await go('/platform/plan', tid('plan-table'))
  await go('/platform/dashboard', tid('dash-brands'))
  await shot('platform-dashboard')
  step('平台套餐与看板：品牌数 ' + (await tid('dash-brands').innerText()))

  // 18. 其余新页面逐个打开
  const others = [
    ['/moozu-pay/order', 'order-table'],
    ['/moozu-pay/groupon', 'groupon-table'],
    ['/moozu-pay/refund', 'refundable-table'],
    ['/moozu-pay/print', 'print-template'],
    ['/moozu-pay/reconcile', 'reconcile-query'],
    ['/moozu-pay/audit', 'pay-audit-table'],
    ['/moozu-service/call', 'call-active-table'],
    ['/moozu-service/wine', 'wine-table'],
    ['/moozu-audit/anomaly', 'anomaly-table'],
    ['/moozu-audit/brand', 'brand-table'],
    ['/moozu-device/power', 'power-table'],
    ['/moozu-device/upgrade', 'upgrade-table'],
    ['/platform/subscription', 'sub-table'],
    ['/platform/bill', 'platform-bill-table'],
    ['/platform/agent', 'agent-table'],
    ['/platform/impersonation', 'impersonation-table'],
    ['/platform/agent-portal', 'agent-portal-brands'],
    ['/brand-subscription', null]
  ]
  for (const [p, testId] of others) {
    await go(p, testId ? tid(testId) : page.locator('.el-tabs').first())
  }
  // 支付单页：切到"按账单"，按营业日选刚才的账单查询，应看到微信支付单（日报步骤前拨了调试时钟，日期框选会话的营业日）
  await go('/moozu-pay/order', tid('order-query'))
  await page.locator('[data-testid="order-mode"]').getByText('按账单').click()
  await setPickerDate(bizDate)
  await tid('bill-picker').click()
  await pickOption('V101')
  await tid('order-query').click()
  await page.locator('[data-testid="order-table"]', { hasText: '成功' }).waitFor()
  await tid('sync-pending').click()
  await toast('已同步')
  // 打印预览
  await go('/moozu-pay/print', tid('print-template'))
  await setPickerDate(bizDate)
  await tid('bill-picker').click()
  await pickOption('V101')
  await tid('print-preview').click()
  await page.locator('[data-testid="print-receipt"]', { hasText: '结账单' }).waitFor()
  step(`其余 ${others.length} 个页面均已打开；支付单查询、同步待支付、小票预览可用`)

  await browser.close()
  if (consoleErrors.length) {
    console.log('控制台错误：\n' + consoleErrors.join('\n'))
    throw new Error(`控制台有 ${consoleErrors.length} 条错误`)
  }
  console.log('冒烟通过，截图在', OUT)
}

const resetClock = async () => {
  if (clockAdvanced) await api('POST', '/trade/debug/clock/reset').catch(() => {})
}

main()
  .then(resetClock)
  .catch(async (e) => {
    await resetClock()
    console.error('冒烟失败：', e)
    if (page) {
      console.error('当前页面：', page.url())
      await page.screenshot({ path: path.join(OUT, 'a2-fail.png'), fullPage: true }).catch(() => {})
    }
    process.exit(1)
  })
