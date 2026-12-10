/**
 * 技师手表版冒烟（Playwright，H5，模拟手表视口）。
 *
 * 前提：后端已启动且开了调试时钟（moozu.debug.clock-enabled=true，例如
 *   PLATFORM_DB=moozu_q backend/scripts/e2e/start_platform_server.sh → 48088 / Redis 12），
 *   H5 开发服务器代理到该后端：MOOZU_PROXY_TARGET=http://localhost:48088 pnpm dev:h5（默认 48098）。
 *   FRONT_URL=http://localhost:48098 node smoke/watch-smoke.cjs
 * 视口：WATCH_VIEWPORTS（默认 "320x360,240x240,240x240r,410x502"，末尾 r = 圆屏模式 ?round=1）。截图写到 smoke/watch-*.png（不提交）。
 *
 * 每个视口一遍：接口造数（门店、服务项目、技师账号与档案、开台）→ 打开手表页（未登录跳登录，登录后回手表页）→ 上班看到排队 →
 *   访问令牌失效后自动用刷新令牌续期 → 接口派钟 → 页面出现房号并振动一次（页面注入假的 window.MoozuWatch 记录调用）→
 *   短按开始不生效、长按 1 秒开始 → 调试时钟前拨 55 分钟 → 离结束 5 分钟振动一次（不重复）→ 加钟选 1 个钟出二维码 →
 *   用顾客接口确认 → 页面自动返回并提示加钟成功 → 长按结束 → 回到空闲显示排队。每个状态检查一屏不滚动。
 */
const { chromium } = require('playwright')
const path = require('path')

const FRONT = process.env.FRONT_URL || 'http://localhost:48098'
const BASE = process.env.API_URL || FRONT
const API = BASE + '/admin-api'
const APP_API = BASE + '/app-api'
const TENANT_ID = '1'
const TENANT_NAME = process.env.TENANT_NAME || '芋道源码'
const OUT = __dirname
const TECH_PASSWORD = 'Tech@12345'
const VIEWPORTS = (process.env.WATCH_VIEWPORTS || "320x360,240x240,240x240r,410x502").split(',').map((v) => {
  const m = /^(\d+)x(\d+)(r?)$/.exec(v.trim())
  if (!m) throw new Error('视口格式不对：' + v)
  return { width: Number(m[1]), height: Number(m[2]), round: !!m[3], tag: v.trim() }
})

async function call(base, method, url, { token, store, body, tenant = TENANT_ID } = {}) {
  const headers = { 'Content-Type': 'application/json', 'tenant-id': String(tenant) }
  if (token) headers.Authorization = 'Bearer ' + token
  if (store) headers['store-id'] = String(store)
  const res = await fetch(base + url, { method, headers, body: body ? JSON.stringify(body) : undefined })
  const text = await res.text()
  let json
  try {
    json = JSON.parse(text)
  } catch (e) {
    throw new Error(`${method} ${url} → HTTP ${res.status} ${text.slice(0, 200)}`)
  }
  if (json.code !== 0) throw new Error(`${method} ${url} → ${json.code} ${json.msg}`)
  return json.data
}
const api = (method, url, opts) => call(API, method, url, opts)
const appApi = (method, url, opts) => call(APP_API, method, url, opts)

async function adminToken() {
  return (await api('POST', '/system/auth/login', { body: { username: 'admin', password: 'admin123' } })).accessToken
}

async function prepare(token) {
  const sfx = Date.now().toString(36).slice(-5).toUpperCase()
  const key = (p) => `${p}-${sfx}-${Math.random().toString(36).slice(2, 10)}`
  const entity = await api('POST', '/store/legal-entity/save', { token, body: { name: '手表冒烟公司' + sfx, entityType: 1 } })
  const store = await api('POST', '/store/store/setup', {
    token,
    body: {
      legalEntityId: entity,
      code: 'WT' + sfx,
      name: '手表冒烟店' + sfx,
      timezone: 'Asia/Shanghai',
      currency: 'CNY',
      floors: [{ floorNo: 1, roomGroups: [{ roomType: 'KTV_SPA', count: 1 }] }]
    }
  })
  const room = (await api('GET', '/store/room/list', { token, store }))[0]
  const item = await api('POST', '/clock/item/save', {
    token,
    store,
    body: { code: 'W' + sfx, name: '足疗 60 分钟', category: 'FOOT', durationMinutes: 60, price: 19800, currency: 'CNY' }
  })
  const role = await api('POST', '/system/role/create', {
    token,
    body: { name: '手表技师' + sfx, code: 'watch_tech_' + sfx.toLowerCase(), sort: 9, status: 0 }
  })
  await api('POST', '/system/permission/assign-role-menu', { token, body: { roleId: role, menuIds: [900300, 900330] } })
  const username = 'wtech' + sfx.toLowerCase()
  const uid = await api('POST', '/system/user/create', { token, body: { username, nickname: '手表技师', password: TECH_PASSWORD } })
  await api('POST', '/system/permission/assign-user-role', { token, body: { userId: uid, roleIds: [role] } })
  await api('POST', '/store/staff/assign', { token, body: { storeId: store, userId: uid, staffRole: 'TECHNICIAN' } })
  const techNo = String(100 + Math.floor(Math.random() * 800))
  const tech = await api('POST', '/clock/technician/save', {
    token,
    store,
    body: { userId: uid, techNo, name: techNo + '号', level: 'JUNIOR', skillItemIds: [item.id] }
  })
  const session = await api('POST', '/trade/session/open', {
    token,
    store,
    body: { roomId: room.id, guestCount: 1, idempotencyKey: key('open') }
  })
  const seats = await api('GET', '/clock/session/seats?sessionId=' + session, { token, store })
  return { token, store, room, item, techId: tech.technician.id, techNo, username, session, seat: seats[0].id, key }
}

/** 假的外壳 JS 桥：记录振动和常亮调用 */
function fakeBridge() {
  window.__watchCalls = []
  window.MoozuWatch = {
    vibrate: (ms) => window.__watchCalls.push(['vibrate', ms]),
    keepScreenOn: (on) => window.__watchCalls.push(['screen', on])
  }
}

async function runViewport(vp, adminTok, browser) {
  const d = await prepare(adminTok)
  const tag = vp.tag
  const step = (s) => console.log(`  ✓ [${tag}] ${s}`)
  console.log(`[${tag}] 准备完成：门店 ${d.store}、包房 ${d.room.roomNo}、技师 ${d.techNo}（${d.username}）`)
  const ctx = await browser.newContext({
    viewport: { width: vp.width, height: vp.height },
    deviceScaleFactor: 2,
    locale: 'zh-CN'
  })
  await ctx.addInitScript(fakeBridge)
  const page = await ctx.newPage()
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') console.log(`  [${tag} console]`, m.text().slice(0, 300))
  })
  const tid = (id) => page.locator(`[data-testid="${id}"]`)
  const shot = (name) => page.screenshot({ path: path.join(OUT, `watch-${tag}-${name}.png`) })
  const fill = (id, v) => page.locator(`[data-testid="${id}"] input`).first().fill(v)
  const vibrations = () => page.evaluate(() => window.__watchCalls.filter((c) => c[0] === 'vibrate').map((c) => c[1]))
  const screenCalls = () => page.evaluate(() => window.__watchCalls.filter((c) => c[0] === 'screen').map((c) => c[1]))
  const noScroll = async (what) => {
    const r = await page.evaluate(() => ({
      sh: document.documentElement.scrollHeight,
      sw: document.documentElement.scrollWidth,
      h: window.innerHeight,
      w: window.innerWidth
    }))
    if (r.sh > r.h + 1 || r.sw > r.w + 1) throw new Error(`${what}：页面需要滚动 ${JSON.stringify(r)}`)
    // 所有可见按钮都完整落在屏幕内
    const out = await page.evaluate(() =>
      [...document.querySelectorAll('[data-testid^="watch-"]')]
        .map((el) => ({ id: el.getAttribute('data-testid'), r: el.getBoundingClientRect() }))
        .filter((x) => x.r.width > 0 && (x.r.left < -1 || x.r.top < -1 || x.r.right > innerWidth + 1 || x.r.bottom > innerHeight + 1))
        .map((x) => x.id)
    )
    if (out.length) throw new Error(`${what}：元素超出屏幕 ${out.join(',')}`)
  }
  const hold = async (id, ms) => {
    const box = await tid(id).boundingBox()
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
    await page.mouse.down()
    await page.waitForTimeout(ms)
    await page.mouse.up()
  }
  const dismissAlert = async () => {
    await tid('watch-alert').click()
    await tid('watch-alert').waitFor({ state: 'detached', timeout: 5000 })
  }
  const techStorage = () =>
    page.evaluate(() => {
      const raw = JSON.parse(localStorage.getItem('moozu.tech') || 'null')
      return raw && raw.data ? raw.data : raw
    })

  // 1. 打开手表页 → 未登录跳登录 → 登录后回手表页
  await page.goto(`${FRONT}/#/pages-tech/watch${vp.round ? '?round=1' : ''}`)
  await tid('login-tenant').waitFor({ timeout: 20000 })
  await fill('login-tenant', TENANT_NAME)
  await fill('login-username', d.username)
  await fill('login-password', TECH_PASSWORD)
  await tid('login-submit').click()
  await tid('watch-idle').waitFor({ timeout: 20000 })
  if (!page.url().includes('pages-tech/watch')) throw new Error('登录后没有回到手表页：' + page.url())
  step('打开手表页 → 登录 → 回到手表页')

  // 2. 上班 → 排队
  await tid('watch-on-duty').click()
  await tid('watch-queue').waitFor({ timeout: 10000 })
  const queue = (await tid('watch-queue').innerText()).trim()
  if (!/1/.test(queue)) throw new Error('排队位置不对：' + queue)
  await noScroll('空闲')
  await shot('1-idle')
  step('上班，排队：' + queue)

  // 3. 访问令牌失效 → 自动用刷新令牌续期（保持登录）
  const before = await techStorage()
  await page.evaluate(() => {
    const raw = JSON.parse(localStorage.getItem('moozu.tech'))
    const ctx = raw.data ? raw.data : raw
    ctx.accessToken = 'expired-' + Date.now()
    localStorage.setItem('moozu.tech', JSON.stringify(raw))
  })
  await page.waitForFunction(
    (old) => {
      const raw = JSON.parse(localStorage.getItem('moozu.tech') || 'null')
      const c = raw && raw.data ? raw.data : raw
      return c && c.accessToken && !String(c.accessToken).startsWith('expired-') && c.accessToken !== old
    },
    before.accessToken,
    { timeout: 15000 }
  )
  await page.waitForTimeout(500)
  if (!page.url().includes('pages-tech/watch') || (await tid('watch-error').count()) || (await tid('watch-offline').count())) {
    throw new Error('令牌续期后页面不正常：' + page.url())
  }
  step('访问令牌失效后自动续期，仍在手表页')

  // 4. 接口派钟 → 出现房号 + 振动一次
  const order = await api('POST', '/clock/order/dispatch', {
    token: d.token,
    store: d.store,
    body: { sessionId: d.session, seatId: d.seat, itemId: d.item.id, technicianId: d.techId, idempotencyKey: d.key('disp') }
  })
  await tid('watch-alert').waitFor({ timeout: 15000 })
  const alertText = await tid('watch-alert').innerText()
  if (!alertText.includes(d.room.roomNo)) throw new Error('新钟提醒没有房号：' + alertText)
  let vib = await vibrations()
  if (vib.length !== 1 || vib[0] !== 1000) throw new Error('派钟后应振动一次：' + JSON.stringify(vib))
  await noScroll('新钟提醒')
  await shot('2-new-alert')
  await dismissAlert()
  const room = (await tid('watch-room').innerText()).trim()
  if (!room.includes(d.room.roomNo)) throw new Error('页面没有房号：' + room)
  await tid('watch-waiting').waitFor()
  await noScroll('待上钟')
  await shot('3-dispatched')
  step(`派钟：出现房号 ${room}，振动 ${vib[0]}ms 一次`)

  // 5. 短按不生效，长按 1 秒开始
  await hold('watch-start', 300)
  await page.waitForTimeout(1200)
  if (!(await tid('watch-waiting').count())) throw new Error('短按不应开始')
  await hold('watch-start', 1300)
  await tid('watch-remaining').waitFor({ timeout: 10000 })
  const rem = (await tid('watch-remaining').innerText()).trim()
  await noScroll('上钟中')
  await shot('4-in-service')
  if ((await screenCalls()).slice(-1)[0] !== true) throw new Error('有钟时应请求常亮：' + JSON.stringify(await screenCalls()))
  step('短按不生效；长按 1 秒开始，倒计时 ' + rem)

  // 6. 调试时钟前拨 55 分钟 → 离结束 5 分钟振动一次
  await api('POST', '/trade/debug/clock/advance?minutes=55', { token: d.token })
  await tid('watch-alert').filter({ hasText: '5 分钟' }).waitFor({ timeout: 15000 })
  vib = await vibrations()
  if (vib.length !== 2 || vib[1] !== 600) throw new Error('离结束 5 分钟应再振动一次：' + JSON.stringify(vib))
  await shot('5-warn5')
  await dismissAlert()
  await page.waitForTimeout(6000) // 再过一次轮询，不应重复振动
  vib = await vibrations()
  if (vib.length !== 2) throw new Error('5 分钟提醒重复振动：' + JSON.stringify(vib))
  const rem2 = (await tid('watch-remaining').innerText()).trim()
  step(`调试时钟前拨 55 分钟：剩余 ${rem2}，振动一次且不重复`)

  // 6b. 再前拨 5 分钟 → 到点振动一次
  await api('POST', '/trade/debug/clock/advance?minutes=5', { token: d.token })
  await tid('watch-alert').filter({ hasText: '到点' }).waitFor({ timeout: 15000 })
  vib = await vibrations()
  if (vib.length !== 3 || vib[2] !== 1500) throw new Error('到点应再振动一次：' + JSON.stringify(vib))
  await dismissAlert()
  await noScroll('超时')
  await shot('5b-due')
  step(`再前拨 5 分钟：到点振动一次，显示超时 ${(await tid('watch-remaining').innerText()).trim()}`)

  // 7. 加钟：选 1 个钟 → 全屏二维码 → 顾客接口确认 → 自动返回并提示成功
  await tid('watch-ext').click()
  await tid('watch-ext-1').click()
  await tid('watch-ext-qr').waitFor({ timeout: 10000 })
  await noScroll('加钟二维码')
  await shot('6-ext-qr')
  const url = await tid('watch-ext-qr').getAttribute('data-url')
  const m = /[?&]scene=([^&#]+)/.exec(url || '')
  if (!m) throw new Error('二维码内容不对：' + url)
  const scene = decodeURIComponent(m[1])
  const tenant = TENANT_ID
  const resolved = await appApi('GET', '/customer/scene/resolve?scene=' + encodeURIComponent(scene), { tenant })
  if (resolved.sceneType !== 'CLOCK_EXT' || !resolved.extToken) throw new Error('确认码解析不对：' + JSON.stringify(resolved))
  await appApi('POST', '/customer/clock/extension/confirm', { tenant, body: { extToken: resolved.extToken } })
  await tid('watch-alert').filter({ hasText: '加钟成功' }).waitFor({ timeout: 15000 })
  await shot('7-ext-ok')
  await dismissAlert()
  if (await tid('watch-ext-qr').count()) throw new Error('确认后二维码没有关闭')
  const ext = await page.locator('.badge').innerText()
  step('加钟 1 个：出二维码（scene ' + scene + '），顾客确认后自动返回，' + ext.trim())

  // 8. 长按结束 → 回到空闲显示排队
  await hold('watch-finish', 1300)
  await tid('watch-queue').waitFor({ timeout: 10000 })
  const q2 = (await tid('watch-queue').innerText()).trim()
  await noScroll('下钟后空闲')
  await shot('8-idle-again')
  const sc = await screenCalls()
  if (sc[sc.length - 1] !== false) throw new Error('空闲时应允许熄屏：' + JSON.stringify(sc))
  const detail = await api('GET', '/trade/session/get?id=' + d.session, { token: d.token, store: d.store })
  const svc = detail.items.filter((x) => x.itemType === 'SERVICE')
  if (svc.length !== 1 || svc[0].amount !== 19800 * 2) throw new Error('账单服务明细不对：' + JSON.stringify(svc))
  step(`长按结束 → 空闲，排队 ${q2}；账单 2 个钟 ${svc[0].amount / 100} 元；振动共 ${(await vibrations()).length} 次`)

  // 收尾：下班，避免影响下一遍
  await tid('watch-off-duty').click()
  await tid('watch-status').filter({ hasText: '已下班' }).waitFor({ timeout: 10000 })
  await ctx.close()
  if (errors.length) throw new Error('页面错误：\n' + errors.join('\n'))
  return order.id
}

async function main() {
  const token = await adminToken()
  const browser = await chromium.launch()
  try {
    for (const vp of VIEWPORTS) {
      await api('POST', '/trade/debug/clock/reset', { token })
      try {
        await runViewport(vp, token, browser)
      } finally {
        await api('POST', '/trade/debug/clock/reset', { token }).catch(() => undefined)
      }
    }
  } finally {
    await browser.close()
  }
  console.log('手表冒烟通过（视口 ' + VIEWPORTS.map((v) => v.tag).join('、') + '）')
}

main().catch((e) => {
  console.error('手表冒烟失败：', e)
  process.exit(1)
})
