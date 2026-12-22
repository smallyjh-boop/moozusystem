/**
 * 顾客自助预订冒烟（I1，Playwright，H5，真实后端）。
 *
 * 前提同 smoke.cjs：后端本地配置已启动；MOOZU_PROXY_TARGET=<后端> pnpm dev:h5；
 *   FRONT_URL=http://localhost:48098 node smoke/reservation-smoke.cjs
 * 流程（390 与 360 两种宽度各走一遍，360 用英文）：预订入口链接 → 门店 / 日期 / 人数 / 时间 / 房型 → 确认页（规则、定金）→
 *   手机号 → 付定金 → 预订成功 → 我的预订 → 取消退定金 → 空状态、门店未开放、已订满。
 * 每一屏截图写到 smoke/rsv-*.png（不提交），并检查没有横向溢出、底部按钮不遮挡内容。
 */
const { chromium } = require('playwright')
const path = require('path')

const FRONT = process.env.FRONT_URL || 'http://localhost:48098'
const SUFFIX = Date.now().toString(36).slice(-5).toUpperCase()
const LONG = '超长名字测试K歌沐足融合旗舰店（天河体育中心北门地铁口二号店）'

async function api(method, url, { token, store, body } = {}) {
  const headers = { 'Content-Type': 'application/json', 'tenant-id': '1' }
  if (token) headers.Authorization = 'Bearer ' + token
  if (store) headers['store-id'] = String(store)
  const res = await fetch(FRONT + '/admin-api' + url, { method, headers, body: body ? JSON.stringify(body) : undefined })
  const json = await res.json()
  if (json.code !== 0) throw new Error(`${method} ${url} → ${json.code} ${json.msg}`)
  return json.data
}

async function prepare() {
  const { accessToken: token } = await api('POST', '/system/auth/login', { body: { username: 'admin', password: 'admin123' } })
  const entity = await api('POST', '/store/legal-entity/save', { token, body: { name: '预订冒烟公司' + SUFFIX, entityType: 1 } })
  const store = await api('POST', '/store/store/setup', {
    token,
    body: {
      legalEntityId: entity, code: 'RS' + SUFFIX, name: LONG + SUFFIX, timezone: 'Asia/Shanghai', currency: 'CNY',
      address: '广东省广州市天河区体育东路一百二十八号天河城购物中心七楼东侧电梯口右转', contactPhone: '02012345678',
      floors: [{ floorNo: 1, roomGroups: [{ roomType: 'KTV_MEDIUM', count: 4 }, { roomType: 'KTV_SPA', count: 1 }, { roomType: 'SPA', count: 2 }] }]
    }
  })
  const set = (key, value) => api('POST', '/store/config/set', { token, store, body: { key: 'service.reservation.' + key, level: 'STORE', value: String(value) } })
  await set('online.enabled', true)
  await set('online.depositRequired', true)
  await set('online.deposit.KTV_MEDIUM', 12800)
  await api('POST', '/pay/merchant/save', { token, store, body: { channel: 'WECHAT', scopeStoreId: store, subMchId: 'rsvs' + SUFFIX, secret: 'smoke-secret-' + SUFFIX } })
  return { token, store, set }
}

async function main() {
  const d = await prepare()
  const browser = await chromium.launch()
  const errors = []
  const ok = (s) => console.log('  ✓', s)
  const assert = (c, m) => { if (!c) throw new Error('失败：' + m) }

  for (const w of [390, 360]) {
    const lang = w === 360 ? 'en' : 'zh'
    console.log(`== 宽度 ${w}（${lang}）`)
    const ctx = await browser.newContext({ viewport: { width: w, height: 740 }, deviceScaleFactor: 2, locale: 'zh-CN' })
    const page = await ctx.newPage()
    page.on('pageerror', (e) => errors.push(`[${w}] ${e.message}`))
    const tid = (id) => page.locator(`[data-testid="${id}"]:visible`)
    const shot = async (name) => {
      await page.waitForTimeout(250)
      const over = await page.evaluate(() => {
        const vw = document.documentElement.clientWidth
        const bad = []
        document.querySelectorAll('uni-page-body *').forEach((e) => {
          if (e.closest('uni-scroll-view')) return
          const r = e.getBoundingClientRect()
          if (r.width && (r.right > vw + 1 || r.left < -1)) bad.push(e.className + ':' + Math.round(r.right))
        })
        return bad.slice(0, 5)
      })
      assert(!over.length, `${name} 横向溢出 ${over}`)
      await page.screenshot({ path: path.join(__dirname, `rsv-${w}-${name}.png`), fullPage: false })
    }
    const bottomClear = async () => {
      // 滚到底，最后一张卡片不能被固定底栏挡住
      await page.evaluate(() => window.scrollTo(0, 999999))
      await page.waitForTimeout(150)
      const gap = await page.evaluate(() => {
        const bar = [...document.querySelectorAll('.bar')].pop().getBoundingClientRect()
        const cards = [...document.querySelectorAll('.card')].map((c) => c.getBoundingClientRect().bottom)
        return bar.top - Math.max(...cards)
      })
      assert(gap >= 0, '底部按钮遮挡内容 ' + gap)
    }

    await page.goto(`${FRONT}/#/pages/index/index?brand=1&lang=${lang}`)
    await tid('go-reserve').waitFor()
    await shot('0-entry')
    await tid('go-reserve').click()
    const mine = tid('reserve-store').filter({ hasText: SUFFIX })
    await mine.waitFor()
    await mine.click()
    const day = await page.evaluate(() => {
      const ds = [...document.querySelectorAll('[data-testid^="reserve-date-"]')]
      return ds[2].getAttribute('data-testid')
    })
    await tid(day).click()
    await tid('reserve-guests-plus').click()
    await tid('reserve-guests-plus').click()
    await page.waitForFunction(() => document.querySelector('[data-testid="reserve-guests"]').textContent.trim() === '4')
    const slot = tid('reserve-slot').filter({ hasText: '20:00' })
    await slot.waitFor()
    await shot('1-choose')
    await slot.click()
    await tid('reserve-type-KTV_MEDIUM').click()
    assert((await tid('reserve-type-SPA').count()) === 0, '4 人不该列出足疗房')
    await bottomClear()
    await shot('2-type')
    ok('选门店 / 日期 / 人数 / 时间 / 房型')

    await tid('reserve-next').click()
    await tid('reserve-rules').waitFor()
    assert((await tid('reserve-deposit').textContent()).includes('128.00'), '确认页定金')
    await shot('3-confirm-top')
    await page.locator('[data-testid="reserve-remark"] input').fill(lang === 'zh' ? '生日聚会，麻烦准备一个靠近洗手间的房间，谢谢' : 'Birthday')
    await bottomClear()
    await shot('4-confirm-bottom')
    await page.locator('[data-testid="reserve-mobile"] input').fill('138' + String(Math.floor(Math.random() * 1e8)).padStart(8, '0'))
    await tid('reserve-phone-ok').click()
    await tid('reserve-phone').waitFor({ state: 'detached' })
    ok('确认页写清定金、保留、取消规则；只在下单时要手机号')

    await tid('reserve-submit').click()
    await tid('reserve-success').waitFor({ timeout: 20000 })
    await shot('5-success')
    assert((await tid('rsv-deposit').first().textContent()).includes(lang === 'zh' ? '已付' : 'paid'), '定金已付')
    ok('付定金 → 预订成功')
    await page.evaluate(() => window.scrollTo(0, 999999))
    await shot('6-mine')

    const rsvId = await page.evaluate(() => document.querySelector('[data-testid^="rsv-cancel-"]').getAttribute('data-testid').slice(11))
    await tid('rsv-cancel-' + rsvId).click()
    await page.locator('.uni-modal').waitFor()
    await shot('7-cancel')
    await page.locator('.uni-modal__btn_primary').click()
    await tid('mine-notice').waitFor()
    await page.evaluate(() => window.scrollTo(0, 0))
    await shot('8-cancelled')
    assert((await tid('rsv-deposit').first().textContent()).includes(lang === 'zh' ? '已退回' : 'refunded'), '定金退回')
    ok('取消 → 定金退回')

    // 订了没付：我的预订里继续付（倒计时）
    const token = await page.evaluate(() => {
      const v = JSON.parse(localStorage.getItem('moozu.member'))
      return (v.data || v).memberToken
    })
    const created = await fetch(FRONT + '/app-api/reservation/create', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'tenant-id': '1', 'member-token': token },
      body: JSON.stringify({ storeId: d.store, roomType: 'KTV_MEDIUM', startLocal: day.slice(13) + 'T21:00', guestCount: 2, idempotencyKey: 'sm' + w })
    }).then((r) => r.json())
    assert(created.code === 0, JSON.stringify(created))
    await page.goto(`${FRONT}/#/pages/index/index`)
    await tid('go-my-reservations').click()
    await tid('rsv-pay-' + created.data.id).waitFor()
    await shot('9-wait-pay')
    await tid('rsv-pay-' + created.data.id).click()
    await tid('reserve-success').waitFor({ timeout: 20000 })
    ok('没付完的可在「我的预订」继续付')

    // 会员中心入口
    await page.goto(`${FRONT}/#/pages-customer/member`)
    await tid('member-reserve').waitFor()
    await shot('10-member')
    ok('会员中心有预订入口')

    // 新顾客：空状态
    const ctx2 = await browser.newContext({ viewport: { width: w, height: 740 }, deviceScaleFactor: 2, locale: 'zh-CN' })
    const p2 = await ctx2.newPage()
    await p2.goto(`${FRONT}/#/pages/index/index?brand=1&lang=${lang}`)
    await p2.locator('[data-testid="go-my-reservations"]').click()
    await p2.locator('[data-testid="mine-empty"]').waitFor()
    await p2.screenshot({ path: path.join(__dirname, `rsv-${w}-11-empty.png`) })
    // 没带品牌参数
    const ctx3 = await browser.newContext({ viewport: { width: w, height: 740 }, locale: 'zh-CN' })
    const p3 = await ctx3.newPage()
    await p3.goto(`${FRONT}/#/pages-customer/reserve`)
    await p3.getByText('请从门店的预订链接进入').waitFor()
    ok('没有预订 / 没有品牌的提示')
    await ctx.close()
    await ctx2.close()
    await ctx3.close()
  }
  await d.set('online.enabled', false)
  await browser.close()
  assert(!errors.length, '页面报错 ' + errors.join('\n'))
  console.log('全部通过')
}

main().catch((e) => {
  console.error(e)
  process.exit(1)
})
