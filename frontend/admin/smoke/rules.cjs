/**
 * 规则确认单冒烟（Playwright）：登录 → 选门店 → 打开规则确认单 → 品牌层改一项 → 门店层覆盖一项 → 确认整单（门店）→
 * 确认记录出现 → 打印预览（iframe 里有确认单）。控制台 / 页面错误即失败。
 *
 * 用法（在 frontend/admin 目录）：
 *   MOOZU_PROXY_TARGET=http://localhost:48089 npx vite --mode env.local --port 48199   # 另开终端
 *   FRONT_URL=http://localhost:48199 node smoke/rules.cjs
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

async function prepare() {
  const { accessToken: token } = await api('POST', '/system/auth/login', {
    body: { username: 'admin', password: 'admin123' }
  })
  const entity = await api('POST', '/store/legal-entity/save', {
    token,
    body: { name: '规则冒烟公司' + SUFFIX, entityType: 1 }
  })
  const storeName = '规则冒烟店' + SUFFIX
  await api('POST', '/store/store/setup', {
    token,
    body: {
      legalEntityId: entity,
      code: 'RS' + SUFFIX,
      name: storeName,
      timezone: 'Asia/Shanghai',
      currency: 'CNY',
      floors: [{ floorNo: 1, roomGroups: [{ roomType: 'KTV_SPA', count: 2 }] }]
    }
  })
  return { storeName }
}

async function main() {
  const { storeName } = await prepare()
  const browser = await chromium.launch()
  const page = await browser.newPage({ viewport: { width: 1600, height: 1000 } })
  const consoleErrors = []
  page.on('console', (m) => {
    // 外网资源（在线图标等）在无外网的环境加载失败，与本页无关，忽略
    if (m.type() === 'error' && !m.text().includes('[菜单路由]') && !m.text().includes('ERR_NAME_NOT_RESOLVED'))
      consoleErrors.push(m.text().slice(0, 300))
  })
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  const shot = (name) => page.screenshot({ path: path.join(OUT, name + '.png'), fullPage: true })
  const step = (s) => console.log('  ✓', s)

  await page.goto(FRONT + '/login')
  // 显式填写租户 / 账号 / 密码（不依赖本地 .env 的默认登录值；.env 不入库）
  await page.getByPlaceholder('请输入用户名').first().waitFor({ timeout: 60000 })
  await page.waitForTimeout(1500)
  const tenantBox = page.getByPlaceholder('请输入租户名称').first()
  if (await tenantBox.count()) await tenantBox.fill('芋道源码')
  await page.getByPlaceholder('请输入用户名').first().fill('admin')
  await page.getByPlaceholder('请输入密码').first().fill('admin123')
  await page.getByRole('button', { name: /登\s*录/ }).first().click()
  const storeSwitch = page.locator('[data-testid="store-switch"]')
  await storeSwitch.waitFor({ timeout: 90000 })
  await storeSwitch.click()
  await page.locator('.el-select-dropdown__item', { hasText: storeName }).click()
  await page.waitForTimeout(1000)
  step('登录并选门店 ' + storeName)

  await page.goto(FRONT + '/moozu-store/rule-sheet')
  await page.locator('[data-testid="cat-钟房与技师"]').waitFor({ timeout: 30000 })
  const cats = await page.locator('[data-testid^="cat-"]').count()
  if (cats < 6) throw new Error('分类太少：' + cats)
  await shot('rules-1-sheet')
  step(`打开规则确认单（${cats} 个分类）`)

  // 品牌层：退钟宽限改成一个随机值（重复跑时与上次不同）
  const grace = String(11 + Math.floor(Math.random() * 100))
  const brandGrace = page.locator('[data-testid="brand-clock.refund.graceMinutes"]')
  await brandGrace.locator('input').fill(grace)
  await brandGrace.locator('[data-testid="editor-save"]').click()
  await page.getByText('已保存：退钟免授权宽限（分钟）').first().waitFor()
  await page.locator('[data-testid="source-clock.refund.graceMinutes"]', { hasText: '品牌' }).waitFor()
  step('品牌层改退钟宽限 = ' + grace + '，来源显示品牌')

  // 门店层：多人点歌权限改为只有绑定会员
  await page.locator('[data-testid="edit-level"]').getByText('修改门店层').click()
  const storeKaraoke = page.locator('[data-testid="store-karaoke.guest.controlPermission"]')
  await storeKaraoke.locator('.el-select').click()
  await page.locator('.el-select-dropdown__item:visible', { hasText: '只有绑定本单的会员' }).click()
  await storeKaraoke.locator('[data-testid="editor-save"]').click()
  await page.locator('[data-testid="source-karaoke.guest.controlPermission"]', { hasText: '门店' }).waitFor()
  const eff = await page.locator('[data-testid="effective-karaoke.guest.controlPermission"]').innerText()
  if (!eff.includes('BOUND_MEMBER')) throw new Error('门店层生效值不对：' + eff)
  step('门店层覆盖多人点歌权限 = BOUND_MEMBER，来源显示门店')

  // 确认整单（门店）
  await page.locator('[data-testid="confirm-store"]').click()
  const remark = page.locator('[data-testid="confirm-remark"]')
  await remark.waitFor()
  const remarkInner = remark.locator('textarea')
  await ((await remarkInner.count()) > 0 ? remarkInner.first() : remark).fill('冒烟确认')
  await page.locator('[data-testid="confirm-submit"]').click()
  await page.getByText('已确认整单').first().waitFor()
  await page.locator('[data-testid="confirm-list"]').getByText('冒烟确认').waitFor()
  await shot('rules-2-confirmed')
  step('确认整单（门店），确认记录出现')

  // 打印预览
  await page.locator('[data-testid="confirm-list"]').getByText('打印').first().click()
  const frame = page.frameLocator('[data-testid="print-frame"]')
  await frame.getByText('业务规则确认单（已确认）').waitFor({ timeout: 15000 })
  await frame.getByText('退钟免授权宽限（分钟）').first().waitFor()
  await shot('rules-3-print-preview')
  step('打印预览（已确认的确认单）')

  await browser.close()
  if (errors.length || consoleErrors.length) {
    throw new Error('页面 / 控制台错误：\n' + [...errors, ...consoleErrors].join('\n'))
  }
  console.log('规则确认单冒烟通过，控制台无报错')
}

main().catch((e) => {
  console.error('✗', e.message)
  process.exit(1)
})
