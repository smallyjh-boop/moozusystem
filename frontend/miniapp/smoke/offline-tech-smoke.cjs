/**
 * 技师端断网自动切换冒烟（H2，真实后端 + 真实网关）：由 backend/scripts/e2e/offline_staff_e2e.py 带 STAFF_UI_SMOKE=1 调起。
 *   1. 技师 H5（手机宽度）：登录 → 断网约 10 秒 → 自动转到网关"我的钟" → 恢复后自动回到技师端
 *   2. 手表版页面（方屏 240×240、圆屏 240×240、410×502）：断网 → 网关页手表样式 → 派钟振动、上钟、加钟二维码、下钟，一屏不溢出
 *   3. 微信小程序：用编译产物 dist/build/mp-weixin 的接口层 + 模拟 wx 对象，断网后直连网关（带签名）上钟 / 下钟，恢复后切回在线
 * 前提：pnpm build:h5 && pnpm build:mp-weixin。截图写到 smoke/offline-*.png（不提交）
 */
const { chromium } = require('playwright')
const path = require('path')
const { startSite } = require('../../admin/smoke/offline-site.cjs')
const { signRequest } = require('../../../gateway/internal/app/staffpage/crypto.js')

const E = process.env
const shotDir = E.SHOT_DIR || __dirname
const ok = (s) => console.log('  ✓', s)
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const must = (c, m) => { if (!c) throw new Error(m) }

async function api(method, url, token, body) {
  const r = await fetch(E.CLOUD + '/admin-api' + url, { method, body: body ? JSON.stringify(body) : undefined, headers: {
    'Content-Type': 'application/json', 'tenant-id': E.TENANT_ID, ...(token ? { 'store-id': E.STORE_ID, Authorization: 'Bearer ' + token } : {}) } })
  const j = await r.json()
  must(j.code === 0, `${url} ${JSON.stringify(j)}`)
  return j.data
}

/** 前台的断网凭证（派钟用） */
async function cashier() {
  const { accessToken } = await api('POST', '/system/auth/login', null, { username: E.CASHIER, password: E.STAFF_PASSWORD })
  const p = await api('POST', '/device/staff-offline-pass/issue', accessToken, {})
  return async (method, uri, body) => {
    const text = body ? JSON.stringify(body) : ''
    const ts = String(Date.now()), nonce = 'n-' + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2) + ts
    const r = await fetch(E.GW_LOCAL + uri, { method, body: text || undefined, headers: { 'X-Staff-Pass': p.pass, 'X-Staff-Ts': ts,
      'X-Staff-Nonce': nonce, 'X-Staff-Sign': signRequest(p.key, method, uri, ts, nonce, text) } })
    const j = await r.json()
    must(j.code === 0, `${uri} ${JSON.stringify(j)}`)
    return j.data
  }
}

;(async () => {
  const site = await startSite(path.join(__dirname, '..', 'dist', 'build', 'h5'), E.CLOUD, Number(E.SITE_PORT || 48298))
  const net = async (up) => { site.cut(!up); await fetch(E.CONTROL + (up ? '/restore' : '/cut')) }
  const desk = await cashier()
  const key = () => 'smoke-' + Math.random().toString(36).slice(2) + Date.now()
  const catalog = await desk('GET', '/local/staff/catalog')
  /** 前台在网关上给技师 002 派一个点钟 */
  const dispatch = async () => {
    const st = await desk('GET', '/local/staff/state')
    const room = st.rooms.find((r) => r.name === 'V101')
    const tech = st.board.find((t) => t.techNo === '002')
    const seat = catalog.seats.find((s) => String(s.roomId) === String(room.roomId))
    return desk('POST', '/local/staff/clock/dispatch', { sessionRef: room.sessionRef, seatId: String(seat.id), itemId: String(catalog.items[0].id),
      technicianId: String(tech.technicianId), idempotencyKey: key() })
  }
  const browser = await chromium.launch({ args: [`--host-resolver-rules=MAP ${new URL(E.GW_URL).host} ${new URL(E.GW_LOCAL).host}`] })
  const t = (page, id) => page.locator(`[data-testid="${id}"]`)
  const shot = (page, n) => page.screenshot({ path: path.join(shotDir, `offline-tech-${n}.png`) })
  const onGateway = (page, timeout) => page.waitForURL((u) => u.href.startsWith(E.GW_URL + '/staff/'), { timeout, waitUntil: 'load' })
  const noOverflow = async (page, what, vertical) => {
    const o = await page.evaluate(() => ({ x: document.documentElement.scrollWidth - innerWidth, y: document.documentElement.scrollHeight - innerHeight }))
    must(o.x <= 0 && (!vertical || o.y <= 0), `${what} 溢出 ${JSON.stringify(o)}`)
  }
  const open = async (vp, route) => {
    const ctx = await browser.newContext({ viewport: vp, isMobile: true, hasTouch: true })
    await ctx.addInitScript(() => { window.__buzz = []; window.MoozuWatch = { vibrate: (ms) => window.__buzz.push(ms), keepScreenOn() {}, saveOfflineEntry: (u) => localStorage.setItem('__entry', u) } })
    const page = await ctx.newPage()
    page.on('pageerror', (e) => console.log('  [pageerror]', e.message))
    await page.goto(site.url + '/#/pages-tech/login' + (route.includes('watch') ? '?to=watch' : ''))
    await t(page, 'login-tenant').locator('input').fill(E.TENANT_NAME)
    await t(page, 'login-username').locator('input').fill(E.TECH)
    await t(page, 'login-password').locator('input').fill(E.TECH_PASSWORD)
    await t(page, 'login-submit').click()
    return page
  }
  const passReady = (page) => page.waitForFunction(() => localStorage.getItem('moozu.tech.offlinePass'), null, { timeout: 20000 })
  try {
    // 1. 手机 H5
    let page = await open({ width: 360, height: 700 }, 'home')
    await t(page, 'work-status').waitFor({ timeout: 30000 })
    await passReady(page)
    const home = page.url()
    let t0 = Date.now()
    await net(false)
    await onGateway(page, 45000)
    const secs = Math.round((Date.now() - t0) / 1000)
    must(secs >= 9, '切换太快 ' + secs)
    await t(page, 'my-status').waitFor()
    must(!new URL(page.url()).hash && !(await t(page, 'tab-rooms').count()), '技师只看到自己的钟，地址栏没有凭证')
    await noOverflow(page, '手机')
    await shot(page, '1-phone')
    ok(`技师 H5：断网 ${secs} 秒后自动转到店内"我的钟"`)
    await t(page, 'work-RESTING').click()
    await t(page, 'my-status').filter({ hasText: '休息' }).waitFor()
    await t(page, 'work-IDLE').click()
    await t(page, 'my-status').filter({ hasText: '空闲' }).waitFor()
    await net(true)
    await page.waitForURL(home, { timeout: 40000 })
    await t(page, 'work-status').waitFor({ timeout: 20000 })
    ok('恢复后自动回到技师端')
    await page.context().close()

    // 2. 手表
    for (const vp of [{ width: 240, height: 240 }, { width: 240, height: 240, round: true }, { width: 410, height: 502 }]) {
      const tag = `${vp.width}x${vp.height}${vp.round ? 'r' : ''}`
      page = await open({ width: vp.width, height: vp.height }, 'watch')
      await t(page, 'watch-idle').waitFor({ timeout: 30000 })
      if (vp.round) {
        await page.goto(site.url + '/#/pages-tech/watch?round=1')
        await page.reload()
        await t(page, 'watch-idle').waitFor({ timeout: 30000 })
      }
      await passReady(page)
      const entry = await page.evaluate(() => localStorage.getItem('__entry'))
      must(entry && entry.startsWith(E.GW_URL + '/staff/#pass='), '外壳没有拿到断网入口 ' + entry)
      const watchUrl = page.url()
      await net(false)
      await onGateway(page, 45000)
      await t(page, 'my-status').waitFor()
      await noOverflow(page, '手表空闲 ' + tag, true)
      await shot(page, `2-watch-${tag}-idle`)
      await dispatch()
      await t(page, 'clock-start').waitFor({ timeout: 15000 })
      must((await page.evaluate(() => window.__buzz.length)) === 1, '新派钟应振动一次')
      await noOverflow(page, '手表派钟 ' + tag, true)
      await shot(page, `3-watch-${tag}-new`)
      await t(page, 'clock-start').click()
      await t(page, 'clock-finish').waitFor()
      await noOverflow(page, '手表上钟 ' + tag, true)
      await shot(page, `4-watch-${tag}-on`)
      await t(page, 'clock-extend').click()
      await shot(page, `5-watch-${tag}-ext`)
      await t(page, 'do-extend').click()
      await t(page, 'ext-qr').waitFor()
      const qr = await t(page, 'ext-qr').boundingBox()
      must(qr.x >= 0 && qr.y >= 0 && qr.x + qr.width <= vp.width && qr.y + qr.height <= vp.height, '二维码超出屏幕 ' + JSON.stringify(qr))
      await shot(page, `6-watch-${tag}-qr`)
      await page.locator('#dlg .foot button').last().click()
      await t(page, 'clock-finish').click()
      await t(page, 'do-finish').click()
      await t(page, 'my-status').waitFor()
      await net(true)
      await page.waitForURL(watchUrl, { timeout: 40000 })
      await t(page, 'watch-idle').waitFor({ timeout: 20000 })
      ok(`手表 ${tag}：断网转到店内页，派钟振动、上钟、加钟二维码、下钟，恢复后回到手表页`)
      await page.context().close()
    }

    // 3. 微信小程序（编译产物 + 模拟 wx）
    const store = new Map()
    let cut = false
    const sent = []
    const noop = () => undefined
    global.wx = new Proxy({
      getStorageSync: (k) => (store.has(k) ? JSON.parse(store.get(k)) : ''), setStorageSync: (k, v) => store.set(k, JSON.stringify(v)),
      removeStorageSync: (k) => store.delete(k), canIUse: () => true, getSystemInfoSync: () => ({ language: 'zh_CN' }), getAppBaseInfo: () => ({ language: 'zh_CN' }),
      getWindowInfo: () => ({}), getDeviceInfo: () => ({}), getSystemSetting: () => ({}), getAppAuthorizeSetting: () => ({}), getAccountInfoSync: () => ({ miniProgram: {} }),
      request(o) {
        const lan = o.url.startsWith(E.GW_URL)
        if (!lan && cut) return void setTimeout(() => o.fail({ errMsg: 'request:fail' }), 5)
        if (lan) sent.push({ url: o.url, header: o.header, data: o.data })
        fetch(lan ? o.url.replace(E.GW_URL, E.GW_LOCAL) : E.CLOUD + o.url, { method: o.method, headers: o.header, body: o.method === 'GET' ? undefined : typeof o.data === 'string' ? o.data : JSON.stringify(o.data || {}) })
          .then(async (r) => o.success({ statusCode: r.status, data: await r.json(), header: {} }), (e) => o.fail({ errMsg: String(e) }))
        return {}
      }
    }, { get: (o, k) => (k in o ? o[k] : noop) })
    Object.assign(global, { getApp: () => ({}), getCurrentPages: () => [], App: noop, Page: noop, Component: noop, Behavior: noop })
    const mp = path.join(__dirname, '..', 'dist', 'build', 'mp-weixin')
    const tech = require(path.join(mp, 'api', 'tech.js'))
    const mode = require(path.join(mp, 'api', 'staffOffline.js'))
    const fn = (m, name) => { must(m[name], `编译产物里没有 ${name}`); return m[name] }
    await fn(tech, 'login')(E.TENANT_NAME, E.TECH, E.TECH_PASSWORD)
    fn(tech, 'chooseStore')((await fn(tech, 'myStores')())[0])
    must((await tech.myStatus()).workStatus === 'IDLE', '在线我的钟')
    for (let i = 0; i < 20 && !store.has('moozu.tech.offlinePass'); i++) await sleep(300)
    must(store.has('moozu.tech.offlinePass'), '小程序没拿到断网凭证')
    cut = true
    await net(false)
    t0 = Date.now()
    let me = null
    while (!me && Date.now() - t0 < 40000) { me = await tech.myStatus().catch(() => null); if (!me) await sleep(3000) }
    must(me && mode.isGatewayMode() && Date.now() - t0 >= 9000, '小程序断网后应改走网关')
    const o = await dispatch()
    me = await tech.myStatus()
    must(me.currentClock && String(me.currentClock.orderId) === String(o.id) && me.currentClock.roomName === 'V101', JSON.stringify(me))
    await tech.reportStart(me.currentClock.orderId)
    const ext = await tech.requestExtensionQr(me.currentClock.orderId, 1)
    must(ext.url.startsWith(E.GW_URL + '/local/clock/confirm?token=') && ext.ttl === 10, JSON.stringify(ext))
    await tech.reportFinish(me.currentClock.orderId)
    const pass = JSON.parse(store.get('moozu.tech.offlinePass'))
    must(sent.length > 4 && sent.every((r) => !JSON.stringify(r).includes(pass.key)), '本人 key 不能发给网关')
    cut = false
    await net(true)
    for (let i = 0; i < 15 && mode.isGatewayMode(); i++) { await tech.myStatus().catch(noop); await sleep(1500) }
    must(!mode.isGatewayMode() && (await tech.myStatus()).workStatus === 'IDLE', '小程序恢复后应切回在线')
    fn(tech, 'logout')()
    must(!store.has('moozu.tech.offlinePass'), '退出登录清掉凭证')
    ok('小程序接口层：断网直连网关（请求签名、不发送 key）上钟 / 加钟 / 下钟，恢复后切回在线，退出清凭证')
  } catch (e) {
    let n = 0
    for (const c of browser.contexts()) for (const p of c.pages()) { console.log('  页面停在', p.url()); await shot(p, 'fail-' + n++).catch(() => undefined) }
    throw e
  } finally {
    await net(true)
    await browser.close()
    site.close()
  }
  process.exit(0)
})().catch((e) => {
  console.error('失败：', e)
  process.exit(1)
})
