/**
 * G2 断网顾客点单冒烟（Playwright，H5，不需要后端 / 网关进程）：
 *   顾客扫包房码进入（云端返回断网点单凭证 + 店内网关地址）→ 点单页 → 在线下单网络失败（模拟门店断网）
 *   → 自动顶层跳转到网关店内点单页（凭证 / 包房 / 待下的单放 URL 片段）→ 网关页自动下单（同一幂等键、带 X-Guest-Pass）
 *   → 提示"网络中断，已通过店内网络下单"、显示本房已点、地址栏去掉片段、"返回"指回原页面。
 * G3 断网呼叫：呼叫页在线呼叫网络失败 → 自动跳到网关店内页并自动呼叫（带凭证、本包房）→ 提示"网络中断，已通过店内网络呼叫"；
 *   网关页上的"呼叫服务"按钮可继续呼叫；刷新不重复呼叫。
 *
 * 云端接口、H5 静态文件、网关（店内点单页取自 gateway/internal/app/guestpage/index.html，与网关二进制内嵌的是同一个文件）
 * 都由 Playwright 拦截请求返回，不监听任何端口。
 * 前提：pnpm build:h5（产物 dist/build/h5）。用法：node smoke/offline-order-smoke.cjs
 */
const { chromium } = require('playwright')
const fs = require('fs')
const path = require('path')

const H5 = 'https://h5.moozu.test'
const GW = 'http://192.168.77.2:8090'
const DIST = path.join(__dirname, '..', 'dist', 'build', 'h5')
const GUEST_PAGE = path.join(__dirname, '..', '..', '..', 'gateway', 'internal', 'app', 'guestpage', 'index.html')
const PASS = 'cGFzcw.c2ln'
const MENU = [{ categoryId: '1', name: '酒水', items: [{ skuId: '801', productId: '80', categoryId: '1', productName: '啤酒',
  specName: '单瓶', price: 1500, currency: 'CNY', soldOut: false }] }]

const ok = (data) => ({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 0, data, msg: '' }) })
const steps = []
function check(name, cond, detail = '') {
  if (!cond) throw new Error('失败：' + name + ' ' + detail)
  steps.push(name)
  console.log('  ✓ ' + name)
}

const MIME = { '.html': 'text/html', '.js': 'application/javascript', '.css': 'text/css', '.json': 'application/json',
  '.png': 'image/png', '.svg': 'image/svg+xml', '.ttf': 'font/ttf', '.woff': 'font/woff', '.woff2': 'font/woff2' }

;(async () => {
  if (!fs.existsSync(path.join(DIST, 'index.html'))) throw new Error('先 pnpm build:h5')
  const browser = await chromium.launch()
  const page = await browser.newPage()
  let onlineKey = null
  const gwOrders = []
  const gwHeaders = []
  const gwCalls = []
  let onlineCalls = 0

  // 云端：H5 静态文件 + 顾客接口
  await page.route(H5 + '/**', async (route) => {
    const url = new URL(route.request().url())
    const p = url.pathname
    if (p.startsWith('/app-api/') || p.startsWith('/admin-api/')) {
      if (p.endsWith('/customer/scene/resolve')) return route.fulfill(ok({ sceneType: 'ROOM' }))
      if (p.endsWith('/customer/room/enter')) {
        return route.fulfill(ok({ roomToken: 'rt-1', expiresAtUtc: Date.now() + 3600e3, offlinePass: PASS,
          offlineGatewayUrl: GW, room: { storeId: '2', roomId: '100', roomNo: 'A01', roomName: 'A01', floorId: '1',
            sessionId: '9001', member: false } }))
      }
      if (p.endsWith('/service/guest/menu')) return route.fulfill(ok(MENU))
      if (p.endsWith('/service/guest/orders')) return route.fulfill(ok([]))
      if (p.endsWith('/service/guest/calls')) return route.abort('internetdisconnected')
      if (p.endsWith('/service/guest/call')) {
        onlineCalls++
        return route.abort('internetdisconnected') // 门店断网：在线呼叫网络失败
      }
      if (p.endsWith('/service/guest/order')) {
        onlineKey = JSON.parse(route.request().postData() || '{}').idempotencyKey
        return route.abort('internetdisconnected') // 门店断网：在线点单网络失败
      }
      return route.fulfill(ok(null))
    }
    const file = path.join(DIST, p === '/' ? 'index.html' : decodeURIComponent(p))
    if (!file.startsWith(DIST) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) {
      return route.fulfill({ status: 404, body: 'not found' })
    }
    return route.fulfill({ status: 200, contentType: MIME[path.extname(file)] || 'application/octet-stream',
      body: fs.readFileSync(file) })
  })
  // 店内网关：点单页 + 菜单 / 下单 / 已点
  await page.route(GW + '/**', async (route) => {
    const req = route.request()
    const p = new URL(req.url()).pathname
    if (p === '/guest/') {
      return route.fulfill({ status: 200, contentType: 'text/html; charset=utf-8', body: fs.readFileSync(GUEST_PAGE) })
    }
    gwHeaders.push(req.headers()['x-guest-pass'])
    if (req.headers()['x-guest-pass'] !== PASS) {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ code: 401, msg: '缺少断网点单凭证' }) })
    }
    if (p === '/local/guest/menu') return route.fulfill(ok({ roomId: '100', online: false, maxQuantity: 99, menu: MENU }))
    if (p === '/local/guest/order') {
      const body = JSON.parse(req.postData() || '{}')
      gwOrders.push(body)
      const key = 'g:9001:' + body.idempotencyKey
      return route.fulfill(ok({ mode: 'OFFLINE', order: { id: key, key, channel: 'GUEST', totalAmount: 1500 * body.lines[0].quantity },
        lines: body.lines }))
    }
    if (p === '/local/guest/call') {
      const body = JSON.parse(req.postData() || '{}')
      gwCalls.push(body)
      return route.fulfill(ok({ id: 'c-' + gwCalls.length, ref: 'c-' + gwCalls.length, callType: body.callType,
        status: 'PENDING', createdAtUtc: Date.now(), mode: 'OFFLINE' }))
    }
    if (p === '/local/guest/orders') {
      return route.fulfill(ok(gwOrders.map((o) => ({ order: { id: 'g:9001:' + o.idempotencyKey, totalAmount: 1500 * o.lines[0].quantity },
        lines: o.lines, mode: 'LOCAL' }))))
    }
    return route.fulfill({ status: 404, body: '' })
  })

  try {
    await page.goto(H5 + '/#/pages/index/index?scene=1.2.abc')
    await page.waitForURL(/pages-customer\/home/, { timeout: 30000 })
    const stored = await page.evaluate(() => localStorage.getItem('moozu.customer'))
    check('扫包房码进入：保存断网点单凭证与店内网关地址（会话级，顾客不做任何设置）',
      stored && stored.includes(PASS) && stored.includes(GW), stored)
    await page.goto(H5 + '/#/pages-customer/service')
    await page.waitForSelector('[data-testid="sku-啤酒"]', { timeout: 30000 })
    await page.click('[data-testid="sku-啤酒"] [data-testid="sku-inc"]')
    await page.click('[data-testid="sku-啤酒"] [data-testid="sku-inc"]')
    await page.click('[data-testid="order-submit"]')
    await page.waitForURL(GW + '/guest/**', { timeout: 30000 })
    check('在线点单网络失败 → 自动跳到店内网关点单页（顶层导航，不弹设置）', page.url().startsWith(GW + '/guest/'))
    await page.waitForSelector('[data-testid="gw-notice"]:not([hidden])', { timeout: 15000 })
    const notice = await page.textContent('[data-testid="gw-notice"]')
    check('网关页自动下单成功并提示', notice.includes('网络中断，已通过店内网络下单') && notice.includes('in-store network'), notice)
    check('沿用在线那次的幂等键、数量与包房（不重复下单）', gwOrders.length === 1 && gwOrders[0].idempotencyKey === onlineKey
      && gwOrders[0].lines[0].quantity === 2 && String(gwOrders[0].roomId) === '100', JSON.stringify({ gwOrders, onlineKey }))
    check('网关请求都带 X-Guest-Pass', gwHeaders.length >= 2 && gwHeaders.every((h) => h === PASS), String(gwHeaders))
    check('凭证不留在地址栏（片段读完即去掉）', !page.url().includes('pass=') && !page.url().includes('#'), page.url())
    await page.waitForSelector('[data-testid="gw-orders"]:not([hidden])', { timeout: 10000 })
    check('网关页显示本房已点', (await page.textContent('[data-testid="gw-orders"]')).includes('啤酒×2'))
    const back = await page.getAttribute('[data-testid="gw-back"]', 'href')
    check('提供"返回原页面"链接（网络恢复后回到 H5 点单页）', back && back.startsWith(H5) && back.includes('pages-customer/service'), back)
    await page.reload()
    await page.waitForSelector('[data-testid="gw-sku-啤酒"]', { timeout: 10000 })
    check('刷新网关页不重复下单（已下的单按幂等键记住）', gwOrders.length === 1, String(gwOrders.length))
    await page.click('[data-testid="gw-sku-啤酒"] [data-testid="gw-inc"]')
    await page.click('[data-testid="gw-submit"]')
    await page.waitForFunction(() => document.querySelector('[data-testid="gw-orders"]').textContent.includes('啤酒×1'))
    check('网关页继续点单（新幂等键）', gwOrders.length === 2 && gwOrders[1].idempotencyKey !== onlineKey)
    await page.screenshot({ path: path.join(__dirname, 'offline-order-gateway.png') })

    // ---------- G3：断网呼叫服务 ----------
    await page.goto(H5 + '/#/pages-customer/service')
    await page.waitForSelector('[data-testid="tab-call"]', { timeout: 30000 })
    await page.click('[data-testid="tab-call"]')
    await page.waitForSelector('[data-testid="call-WATER"]', { timeout: 10000 })
    await page.click('[data-testid="call-WATER"]')
    await page.waitForURL(GW + '/guest/**', { timeout: 30000 })
    check('G3：在线呼叫网络失败 → 自动跳到店内网关页（不需要顾客操作）', onlineCalls === 1 && page.url().startsWith(GW + '/guest/'))
    await page.waitForFunction(() => (document.querySelector('[data-testid="gw-notice"]') || {}).textContent
      && document.querySelector('[data-testid="gw-notice"]').textContent.includes('呼叫'), null, { timeout: 15000 })
    const callNotice = await page.textContent('[data-testid="gw-notice"]')
    check('G3：网关页自动呼叫并提示"网络中断，已通过店内网络呼叫"',
      callNotice.includes('网络中断，已通过店内网络呼叫') && callNotice.includes('called via in-store network'), callNotice)
    check('G3：经网关呼叫带凭证、本包房、类型不变', gwCalls.length === 1 && gwCalls[0].callType === 'WATER'
      && String(gwCalls[0].roomId) === '100' && gwHeaders.every((h) => h === PASS), JSON.stringify(gwCalls))
    check('G3：凭证不留在地址栏', !page.url().includes('pass=') && !page.url().includes('#'), page.url())
    await page.reload()
    await page.waitForSelector('[data-testid="gw-call-box"]:not([hidden])', { timeout: 10000 })
    check('G3：刷新网关页不重复呼叫', gwCalls.length === 1, String(gwCalls.length))
    await page.click('[data-testid="gw-call-WAITER"]')
    await page.waitForFunction(() => document.querySelector('[data-testid="gw-notice"]').textContent.includes('呼叫'))
    check('G3：网关页"呼叫服务"按钮继续呼叫', gwCalls.length === 2 && gwCalls[1].callType === 'WAITER', JSON.stringify(gwCalls))
    await page.screenshot({ path: path.join(__dirname, 'offline-call-gateway.png') })
    console.log(`\n全部通过：${steps.length} 项`)
  } catch (e) {
    await page.screenshot({ path: path.join(__dirname, 'offline-order-fail.png') }).catch(() => {})
    console.error(e.message)
    process.exitCode = 1
  } finally {
    await browser.close()
  }
})()
