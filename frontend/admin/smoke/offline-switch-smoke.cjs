/**
 * 断网自动切换冒烟（H2，Playwright，真实后端 + 真实网关）：由 backend/scripts/e2e/offline_staff_e2e.py 带 STAFF_UI_SMOKE=1 调起。
 *   收银员登录后台（静默拿到断网凭证）→ 网络抖 5 秒不切换 → 真断网约 10 秒后自动转到网关员工页 → 开台、点单、派钟、收现金
 *   → 恢复后自动同步并回到原来的后台页面 → 断网时刷新后台也能进 → 退出登录清掉凭证 → 没有网关的门店不切换
 * 前提：pnpm build:local（产物 dist）。浏览器里店内地址 10.77.0.1 映射到本机网关。截图写到 smoke/offline-*.png（不提交）
 */
const { chromium } = require('playwright')
const path = require('path')
const { startSite } = require('./offline-site.cjs')

const E = process.env
const shotDir = E.SHOT_DIR || __dirname
const PASS_KEY = 'MOOZU_OFFLINE_PASS'
const ok = (s) => console.log('  ✓', s)
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

;(async () => {
  const site = await startSite(
    path.join(__dirname, '..', 'dist'),
    E.CLOUD,
    Number(E.SITE_PORT || 48297)
  )
  const net = async (up) => {
    site.cut(!up)
    await fetch(E.CONTROL + (up ? '/restore' : '/cut'))
  }
  const browser = await chromium.launch({
    args: [`--host-resolver-rules=MAP ${new URL(E.GW_URL).host} ${new URL(E.GW_LOCAL).host}`]
  })
  const login = async (user, store) => {
    const ctx = await browser.newContext({
      viewport: { width: 1366, height: 860 },
      locale: 'zh-CN'
    })
    const page = await ctx.newPage()
    page.on('pageerror', (e) => console.log('  [pageerror]', e.message))
    if (E.DEBUG)
      page.on('response', async (r) => {
        if (r.url().includes('-api/')) {
          const j = await r.json().catch(() => ({}))
          if (j.code) console.log('  [api]', r.url().slice(-70), j.code, j.msg)
          if (r.url().includes('staff-offline'))
            console.log('  [issue]', JSON.stringify(j).slice(0, 80))
        }
      })
    if (E.DEBUG)
      page.on('requestfailed', (r) =>
        console.log('  [failed]', r.url().slice(-80), r.failure().errorText)
      )
    await page.goto(site.url + '/login')
    await page.getByPlaceholder('请输入租户名称').first().fill(E.TENANT_NAME)
    await page.getByPlaceholder('请输入用户名').first().fill(user[0])
    await page.getByPlaceholder('请输入密码').first().fill(user[1])
    await page
      .getByRole('button', { name: /登\s*录/ })
      .first()
      .click()
    const sw = page.locator('[data-testid="store-switch"]')
    await sw.waitFor({ timeout: 90000 })
    if (store) {
      await sw.click()
      await page.locator('.el-select-dropdown__item', { hasText: store }).click()
    }
    return page
  }
  const onGateway = (page, timeout) =>
    page.waitForURL((u) => u.href.startsWith(E.GW_URL + '/staff/'), { timeout, waitUntil: 'load' })
  const shot = (page, name) => page.screenshot({ path: path.join(shotDir, `offline-${name}.png`) })
  const t = (page, id) => page.locator(`[data-testid="${id}"]`)
  try {
    const page = await login([E.CASHIER, E.STAFF_PASSWORD])
    const home = site.url + '/moozu-front/room-status?from=smoke'
    await page.goto(home)
    await page.locator('[data-testid^="room-card-"]').first().waitFor({ timeout: 30000 })
    await page.waitForFunction((k) => localStorage.getItem(k), PASS_KEY, { timeout: 20000 })
    await page.waitForFunction(() => navigator.serviceWorker.controller, null, { timeout: 20000 })
    ok('登录后静默拿到断网凭证，离线页就绪')

    await net(false)
    await sleep(5000)
    await net(true)
    await sleep(9000)
    if (page.url() !== home || (await t(page, 'offline-notice').count()))
      throw new Error('网络抖 5 秒不该切换：' + page.url())
    ok('网络抖 5 秒不切换')

    // 人不在店里（与网关不是同一外网出口）：不自动跳到打不开的店内地址，只给按钮
    const setOnSite = (v) =>
      page.evaluate(
        ([k, on]) =>
          localStorage.setItem(
            k,
            JSON.stringify({ ...JSON.parse(localStorage.getItem(k)), onSite: on })
          ),
        [PASS_KEY, v]
      )
    if (!(await page.evaluate((k) => JSON.parse(localStorage.getItem(k)).onSite, PASS_KEY)))
      throw new Error('店内设备应判定为在店里')
    await setOnSite(false)
    await net(false)
    await t(page, 'offline-go').waitFor({ timeout: 40000 })
    await sleep(4000)
    if (page.url() !== home) throw new Error('店外不该自动跳转：' + page.url())
    await shot(page, '0-offsite')
    await net(true)
    await t(page, 'offline-notice').waitFor({ state: 'detached', timeout: 40000 })
    await setOnSite(true)
    ok('店外断网：不自动跳转，只给按钮，恢复后提示自动收起')

    const t0 = Date.now()
    await net(false)
    await t(page, 'offline-notice').waitFor({ timeout: 40000 })
    await shot(page, '1-notice')
    await onGateway(page, 15000)
    const secs = Math.round((Date.now() - t0) / 1000)
    if (secs < 9) throw new Error('切换太快：' + secs)
    ok(`真断网 ${secs} 秒后自动转到店内收银页面`)
    await t(page, 'net').filter({ hasText: '网络中断' }).waitFor({ timeout: 20000 })
    if (new URL(page.url()).hash) throw new Error('凭证没有从地址栏清掉')
    ok('地址栏里没有凭证')

    // 开台 → 点单 → 派钟（轮钟）→ 上钟 → 下钟 → 收现金
    await t(page, 'room-V102').click()
    await t(page, 'do-open').click()
    await t(page, 'room-V102').filter({ hasText: '消费中' }).waitFor()
    await t(page, 'room-V102').click()
    await t(page, 'act-order').click()
    await t(page, 'sku-啤酒').locator('[data-testid="sku-inc"]').click({ clickCount: 2 })
    await shot(page, '2-order')
    await t(page, 'do-order').click()
    await t(page, 'room-V102').filter({ hasText: '¥30.00' }).waitFor()
    ok('离线开台、点单，包房显示应收 ¥30.00')
    await t(page, 'room-V102').click()
    await t(page, 'act-dispatch').click()
    await shot(page, '3-dispatch')
    await t(page, 'do-dispatch').click()
    await t(page, 'tab-board').click()
    await t(page, 'clock-start').click()
    await t(page, 'clock-extend').click()
    await t(page, 'do-extend').click()
    await t(page, 'ext-qr').waitFor()
    await shot(page, '4-extend-qr')
    await page.locator('#dlg .foot button').last().click()
    await t(page, 'clock-finish').waitFor()
    await shot(page, '5-board')
    // 还有钟没下：账单标"估算"并说明原因，不给收款按钮
    await t(page, 'tab-rooms').click()
    await t(page, 'room-V102').click()
    await t(page, 'act-bill').click()
    await t(page, 'estimated').filter({ hasText: '没下钟' }).waitFor()
    if (await t(page, 'pay-cash').count()) throw new Error('还有钟没下，不应该能收款')
    await shot(page, '5b-estimated')
    await page.locator('#dlg .foot button').first().click()
    await t(page, 'tab-board').click()
    await t(page, 'clock-finish').click()
    await t(page, 'do-finish').click()
    await t(page, 'clock-finish').waitFor({ state: 'detached' })
    ok('派钟、上钟、出加钟二维码、下钟')
    await t(page, 'tab-calls').click()
    await shot(page, '6-calls')
    await t(page, 'tab-rooms').click()
    await shot(page, '7-rooms')
    await t(page, 'room-V102').click()
    await t(page, 'act-bill').click()
    const due = await t(page, 'bill-due').innerText()
    // 按同步下来的真实计价规则算，不是估算
    if (await t(page, 'estimated').count()) throw new Error('规则齐全、钟都下了，不应该标"估算"')
    await shot(page, '8-bill')
    await t(page, 'pay-cash').click()
    if ((await t(page, 'cash-amount').innerText()) !== due)
      throw new Error('二次确认的金额与账单不一致')
    await shot(page, '9-confirm')
    await t(page, 'confirm-cash').dblclick() // 双击只收一次
    await t(page, 'room-V102').filter({ hasText: '空闲' }).waitFor()
    if (due !== '¥228.00') throw new Error('应收应为 啤酒 30 + 足疗 198：' + due)
    ok(`收现金 ${due}，二次确认，双击不重复`)
    await t(page, 'pending').filter({ hasText: '待同步' }).waitFor()

    await net(true)
    await page.waitForURL(home, { timeout: 40000 })
    await page
      .locator('[data-testid="room-card-V102"]')
      .filter({ hasText: '空闲' })
      .waitFor({ timeout: 30000 })
    ok('网络恢复、同步完成后自动回到原来的后台页面')

    // 断网时刷新：静态页面也打不开，由离线页带到网关
    await page.evaluate(() => sessionStorage.removeItem('MOOZU_OFFLINE_JUMP_AT')) // 跳过"刚跳过"的保护
    await net(false)
    await page.reload().catch(() => undefined)
    await t(page, 'offline-text').waitFor({ timeout: 10000 })
    await shot(page, '10-reload')
    await onGateway(page, 30000)
    await t(page, 'room-V102').waitFor()
    ok('断网时刷新后台：离线页确认断网后自动转到店内收银页面')
    // 按返回：不再自动弹走，给按钮
    await page.goBack().catch(() => undefined)
    await t(page, 'offline-go').waitFor({ timeout: 40000 })
    await shot(page, '11-back')
    ok('员工自己返回后不再自动跳走，只给按钮')
    await net(true)
    await page.locator('[data-testid^="room-card-"]').first().waitFor({ timeout: 40000 })
    ok('网络恢复后离线页自动打开后台')

    // 本机还能连云端（4G），只有门店网关断了：后台写入被拒（门店由网关营业）→ 切到网关页
    await page.evaluate(() => sessionStorage.removeItem('MOOZU_OFFLINE_JUMP_AT'))
    await fetch(E.CONTROL + '/cut')
    await sleep(8000) // 后端按网关心跳判断（演练配置 5 秒）
    if (page.url() !== home) throw new Error('云端可用时，只看不写不该切换')
    await page.locator('[data-testid="room-card-V103"]').click()
    await page.locator('[data-testid="action-open"]').click()
    await page.locator('[data-testid="open-confirm"]').click()
    await onGateway(page, 15000)
    await t(page, 'net').filter({ hasText: '网络中断' }).waitFor({ timeout: 20000 })
    await shot(page, '14-lease')
    await net(true)
    await page.waitForURL(home, { timeout: 40000 })
    await page.locator('[data-testid^="room-card-"]').first().waitFor({ timeout: 30000 })
    ok('本机 4G 可用、只有门店网关断了：开台被拒后自动转到店内收银页面，恢复后返回')

    // 手机宽度
    const phone = await browser.newContext({
      viewport: { width: 360, height: 740 },
      isMobile: true,
      hasTouch: true
    })
    const pp = await phone.newPage()
    const p = await page.evaluate((k) => JSON.parse(localStorage.getItem(k)), PASS_KEY)
    await net(false)
    await pp.goto(
      `${E.GW_URL}/staff/#${new URLSearchParams({ pass: p.pass, key: p.key, back: 'https://evil.example.com/', reason: 'net' })}`
    )
    await t(pp, 'room-V101').waitFor()
    await shot(pp, '12-phone-rooms')
    for (const id of ['tab-board', 'tab-calls']) {
      await t(pp, id).click()
      await shot(pp, '13-phone-' + id)
    }
    const over = await pp.evaluate(() => document.documentElement.scrollWidth - innerWidth)
    if (over > 0) throw new Error('手机宽度横向溢出 ' + over)
    await net(true)
    await t(pp, 'net').filter({ hasText: '网络正常' }).waitFor({ timeout: 40000 })
    await sleep(8000)
    if (!pp.url().startsWith(E.GW_URL)) throw new Error('不能跳到别的网站：' + pp.url())
    ok('返回地址不是签发时的来源：不跳转')

    await page.evaluate(() => fetch('/')) // 确认在线
    await page.locator('.v-user-info, [class*="user-info"]').first().click()
    await page.getByText('退出系统').click()
    await page.locator('.el-message-box__btns .el-button--primary').click()
    await page.waitForURL(/\/login/, { timeout: 20000 })
    if (await page.evaluate((k) => localStorage.getItem(k), PASS_KEY))
      throw new Error('退出登录没有清掉凭证')
    ok('退出登录清掉断网凭证')

    const boss = await login([E.BOSS, E.BOSS_PASSWORD], '另一家店')
    await boss.goto(home)
    await boss.locator('[data-testid^="room-card-"]').first().waitFor({ timeout: 30000 })
    await sleep(3000)
    if (await boss.evaluate((k) => localStorage.getItem(k), PASS_KEY))
      throw new Error('没有网关的门店不该有凭证')
    await net(false)
    await sleep(16000)
    if (boss.url() !== home || (await t(boss, 'offline-notice').count()))
      throw new Error('没有网关的门店不该切换')
    ok('没有网关的门店：断网后行为不变')
  } catch (e) {
    let n = 0
    for (const c of browser.contexts())
      for (const p of c.pages()) await shot(p, 'fail-' + n++).catch(() => undefined)
    throw e
  } finally {
    await net(true)
    await browser.close()
    site.close()
  }
})().catch((e) => {
  console.error('失败：', e)
  process.exit(1)
})
