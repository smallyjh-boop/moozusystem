/**
 * 前端冒烟（Playwright）：登录 → 顶栏选门店 → 房态页看到包房 → 开台 → 加单 → 结账收款 → 地图视图。
 *
 * 前提：后端已启动（含调试数据接口权限的平台管理员 admin/admin123，租户「芋道源码」），前端 `pnpm dev` 已启动并代理到该后端。
 * 用法（在 frontend/admin 目录）：
 *   MOOZU_PROXY_TARGET=http://localhost:48087 pnpm dev   # 另开终端
 *   FRONT_URL=http://localhost:48097 node smoke/smoke.cjs
 * 截图写到 smoke/*.png（不提交）。脚本先用接口建一家冒烟门店（两层、生成并发布楼层地图），再走界面。
 */
const { chromium } = require('playwright')
const path = require('path')

const FRONT = process.env.FRONT_URL || 'http://localhost:48097'
const API = FRONT + '/admin-api'
const OUT = __dirname
const SUFFIX = Date.now().toString(36).slice(-5).toUpperCase()

async function api(method, url, { token, store, body } = {}) {
  const headers = { 'Content-Type': 'application/json', 'tenant-id': '1' }
  if (token) headers.Authorization = 'Bearer ' + token
  if (store) headers['store-id'] = String(store)
  const res = await fetch(API + url, { method, headers, body: body ? JSON.stringify(body) : undefined })
  const json = JSON.parse(await res.text())
  if (json.code !== 0) throw new Error(`${method} ${url} → ${json.code} ${json.msg}`)
  return json.data
}

/** 接口准备：经营主体 + 门店（1F 3 间、3F 2 间）+ 生成并发布楼层地图 */
async function prepare() {
  const { accessToken: token } = await api('POST', '/system/auth/login', {
    body: { username: 'admin', password: 'admin123' }
  })
  const entity = await api('POST', '/store/legal-entity/save', {
    token,
    body: { name: '冒烟测试公司' + SUFFIX, entityType: 1 }
  })
  const storeName = '冒烟店' + SUFFIX
  const store = await api('POST', '/store/store/setup', {
    token,
    body: {
      legalEntityId: entity,
      code: 'SMK' + SUFFIX,
      name: storeName,
      timezone: 'Asia/Shanghai',
      currency: 'CNY',
      floors: [
        { floorNo: 1, roomGroups: [{ roomType: 'KTV_MEDIUM', count: 2 }, { roomType: 'SPA', count: 1 }] },
        { floorNo: 3, roomGroups: [{ roomType: 'KTV_SPA', count: 2 }] }
      ]
    }
  })
  const floors = await api('POST', '/store/floor-map/generate-draft', { token, store, body: {} })
  for (const floorId of floors) {
    await api('POST', '/store/floor-map/publish?floorId=' + floorId, { token, store })
  }
  return { storeName }
}

let page

async function main() {
  const { storeName } = await prepare()
  console.log('准备完成：门店', storeName)
  const browser = await chromium.launch()
  page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  page.on('console', (m) => {
    // 芋道 V1 基线里有大量本前端已裁掉模块的菜单，"未找到视图组件"的提示忽略
    if (m.type() === 'error' && !m.text().includes('[菜单路由]')) console.log('  [console]', m.text().slice(0, 300))
  })
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  const shot = (name) => page.screenshot({ path: path.join(OUT, name + '.png'), fullPage: true })
  const step = (s) => console.log('  ✓', s)
  // Element Plus 的 el-input 把 data-testid 透传到内部 input，el-input-number 留在外层 div：两种都兼容
  const fill = async (testId, value) => {
    const inner = page.locator(`[data-testid="${testId}"] input`)
    const target = (await inner.count()) > 0 ? inner.first() : page.locator(`[data-testid="${testId}"]`)
    await target.fill(value)
  }

  // 1. 登录（登录表单默认值来自 .env：租户 芋道源码 / admin / admin123）
  await page.goto(FRONT + '/login')
  await page.getByRole('button', { name: /登\s*录/ }).first().click()
  // 登录后会经过多次路由跳转（加载动态菜单），直接等顶栏的门店切换器出现
  const storeSwitch = page.locator('[data-testid="store-switch"]')
  await storeSwitch.waitFor({ timeout: 90000 })
  step('登录')

  // 2. 顶栏选门店
  await storeSwitch.click()
  await page.locator('.el-select-dropdown__item', { hasText: storeName }).click()
  await page.waitForTimeout(1000)
  step('选门店 ' + storeName)

  // 3. 房态页（网格视图）
  await page.goto(FRONT + '/moozu-front/room-status')
  const card = page.locator('[data-testid="room-card-V101"]')
  await card.waitFor({ timeout: 30000 })
  if ((await page.locator('[data-testid^="room-card-"]').count()) !== 5) throw new Error('房态页包房数不对')
  await shot('1-room-status-grid')
  step('房态页看到 5 间包房')

  // 4. 开台
  await card.click()
  await page.locator('[data-testid="action-open"]').click()
  await page.locator('[data-testid="open-confirm"]').click()
  await page.getByText('V101 已开台').waitFor()
  await card.filter({ hasText: 'K歌中' }).waitFor({ timeout: 15000 })
  step('开台 V101')

  // 5. 加单
  await card.click()
  await page.locator('[data-testid="action-add-item"]').click()
  await page.locator('[data-testid="item-name"]').waitFor()
  await fill('item-name', '啤酒')
  await fill('item-qty', '2')
  await fill('item-price', '25')
  await page.locator('[data-testid="item-confirm"]').click()
  await page.getByText('已加单：啤酒').waitFor()
  await shot('2-room-status-after-order')
  step('加单 啤酒 × 2')

  // 6. 结账 → 收银台 → 开始结账 → 收款
  await card.click()
  await page.locator('[data-testid="action-settle"]').click()
  await page.locator('[data-testid="start-settle"]').click({ timeout: 30000 })
  await page.locator('[data-testid="pay-confirm"]').waitFor({ timeout: 15000 })
  const due = await page.locator('[data-testid="amount-due"]').innerText()
  await shot('3-cashier-settling')
  await page.locator('[data-testid="pay-confirm"]').click()
  await page.locator('[data-testid="bill-paid"]').waitFor({ timeout: 15000 })
  await shot('4-cashier-paid')
  step('结账收款，应收 ' + due + '，已结清')

  // 7. 回房态：V101 空闲；地图视图
  await page.goto(FRONT + '/moozu-front/room-status')
  await card.filter({ hasText: '空闲' }).waitFor({ timeout: 30000 })
  step('V101 回到空闲')
  await page.locator('[data-testid="view-switch"]').getByText('地图').click()
  await page.locator('[data-testid="room-map"] canvas').first().waitFor({ timeout: 15000 })
  await page.waitForTimeout(800)
  await shot('5-room-status-map')
  step('地图视图渲染')

  // 8. 地图编辑器
  await page.goto(FRONT + '/moozu-store/floor-map')
  await page.locator('[data-testid="map-canvas"] canvas').first().waitFor({ timeout: 30000 })
  await page.waitForTimeout(800)
  await shot('6-floor-map-editor')
  step('地图编辑器渲染')

  await browser.close()
  if (errors.length) {
    console.log('页面脚本错误：\n' + errors.join('\n'))
  }
  console.log('冒烟通过，截图在', OUT)
}

main().catch(async (e) => {
  console.error('冒烟失败：', e)
  if (page) {
    console.error('当前页面：', page.url())
    await page.screenshot({ path: path.join(OUT, 'fail.png'), fullPage: true }).catch(() => {})
  }
  process.exit(1)
})
