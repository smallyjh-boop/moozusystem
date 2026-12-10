/**
 * 顾客端 + 技师端冒烟（Playwright，H5）。
 *
 * 前提：后端已启动（平台管理员 admin/admin123，租户「芋道源码」= 1），H5 开发服务器已启动并代理到该后端：
 *   MOOZU_PROXY_TARGET=http://localhost:48088 pnpm dev:h5      # 另开终端，默认端口 48098
 *   FRONT_URL=http://localhost:48098 node smoke/smoke.cjs
 * 截图写到 smoke/*.png（不提交）。
 *
 * 后端须为本地配置（moozu.app.wechat.mode=MOCK、pay.mode=MOCK、moozu.debug.app-pay-enabled=true、
 * moozu.app.h5-entry-url 指向本前端 http://localhost:48098/#/pages/index/index）。
 *
 * 流程：接口造数（门店两层 + 发布楼层地图、包房绑定模拟曲库、服务项目、技师账号与档案、开台、生成包房码）→
 *   技师登录 → 上班（排队）→（接口派点钟）→ 看到当前钟（带包房号）→ 报钟开始 → 发起加钟出确认码（scene 短码）→
 *   顾客扫包房码（H5 链接 ?scene=…）进入，换真实顾客会话令牌 → 包房首页 → 会员：模拟微信登录 + 手机号授权建档 →
 *   看地图（我的包房高亮、自助找房）→ 点歌（搜歌、点歌、已点队列、切歌）→ 扫加钟确认码 → 预览 → 确认加钟 →
 *   技师看到已加钟 → 报钟结束 → 账单里出现 2 个钟的服务明细 → 前台开始结账 → 顾客在线支付（模拟通道）→ 账单结清。
 */
const { chromium } = require('playwright')
const path = require('path')

const FRONT = process.env.FRONT_URL || 'http://localhost:48098'
const API = (process.env.API_URL || FRONT) + '/admin-api'
const TENANT_ID = '1'
const TENANT_NAME = process.env.TENANT_NAME || '芋道源码'
const OUT = __dirname
const SUFFIX = Date.now().toString(36).slice(-5).toUpperCase()
const TECH_PASSWORD = 'Tech@12345'

async function api(method, url, { token, store, body } = {}) {
  const headers = { 'Content-Type': 'application/json', 'tenant-id': TENANT_ID }
  if (token) headers.Authorization = 'Bearer ' + token
  if (store) headers['store-id'] = String(store)
  const res = await fetch(API + url, { method, headers, body: body ? JSON.stringify(body) : undefined })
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

const key = (p) => `${p}-${SUFFIX}-${Math.random().toString(36).slice(2, 10)}`

async function prepare() {
  const { accessToken: token } = await api('POST', '/system/auth/login', {
    body: { username: 'admin', password: 'admin123' }
  })
  const entity = await api('POST', '/store/legal-entity/save', {
    token,
    body: { name: '小程序冒烟公司' + SUFFIX, entityType: 1 }
  })
  const store = await api('POST', '/store/store/setup', {
    token,
    body: {
      legalEntityId: entity,
      code: 'MP' + SUFFIX,
      name: '小程序冒烟店' + SUFFIX,
      timezone: 'Asia/Shanghai',
      currency: 'CNY',
      floors: [
        { floorNo: 1, roomGroups: [{ roomType: 'KTV_SPA', count: 2 }, { roomType: 'SPA', count: 1 }] },
        { floorNo: 3, roomGroups: [{ roomType: 'KTV_MEDIUM', count: 2 }] }
      ]
    }
  })
  const floors = await api('POST', '/store/floor-map/generate-draft', { token, store, body: {} })
  for (const floorId of floors) await api('POST', '/store/floor-map/publish?floorId=' + floorId, { token, store })
  const rooms = await api('GET', '/store/room/list', { token, store })
  const room = rooms.find((r) => r.roomType === 'KTV_SPA')
  const other = rooms.find((r) => r.roomType === 'KTV_MEDIUM')
  await api('POST', '/karaoke/room/bind', {
    token,
    store,
    body: { roomId: room.id, mode: 'A_PLAYER_BOX', providerCode: 'MOCK' }
  })

  // 服务项目 + 技师（芋道后台用户 + 技师角色 + 门店员工 TECHNICIAN + 技师档案）
  const item = await api('POST', '/clock/item/save', {
    token,
    store,
    body: { code: 'F' + SUFFIX, name: '足疗 60 分钟', category: 'FOOT', durationMinutes: 60, price: 19800, currency: 'CNY' }
  })
  const role = await api('POST', '/system/role/create', {
    token,
    body: { name: '技师' + SUFFIX, code: 'mp_tech_' + SUFFIX.toLowerCase(), sort: 9, status: 0 }
  })
  await api('POST', '/system/permission/assign-role-menu', { token, body: { roleId: role, menuIds: [900300, 900330] } })
  const username = 'mptech' + SUFFIX.toLowerCase()
  const uid = await api('POST', '/system/user/create', {
    token,
    body: { username, nickname: '冒烟技师', password: TECH_PASSWORD }
  })
  await api('POST', '/system/permission/assign-user-role', { token, body: { userId: uid, roleIds: [role] } })
  await api('POST', '/store/staff/assign', { token, body: { storeId: store, userId: uid, staffRole: 'TECHNICIAN' } })
  const techNo = String(100 + Math.floor(Math.random() * 800))
  const tech = await api('POST', '/clock/technician/save', {
    token,
    store,
    body: { userId: uid, techNo, name: techNo + '号', level: 'JUNIOR', skillItemIds: [item.id] }
  })

  // 包房码（小程序码 scene；H5 用同一 scene 的链接）
  const roomScene = await api('POST', '/app/scene/room', { token, store, body: { roomId: room.id, remark: '冒烟' } })

  // 开台
  const session = await api('POST', '/trade/session/open', {
    token,
    store,
    body: { roomId: room.id, guestCount: 2, idempotencyKey: key('open') }
  })
  const seats = await api('GET', '/clock/session/seats?sessionId=' + session, { token, store })
  return { token, store, room, other, item, techId: tech.technician.id, techNo, username, session, seat: seats[0].id, scene: roomScene.scene }
}

async function main() {
  const d = await prepare()
  console.log(`准备完成：门店 ${d.store}、包房 ${d.room.roomNo}、技师 ${d.techNo}（${d.username}）、会话 ${d.session}`)
  const browser = await chromium.launch()
  const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, locale: 'zh-CN' })
  const errors = []
  const step = (s) => console.log('  ✓', s)
  const watch = (page, tag) => {
    page.on('pageerror', (e) => errors.push(`[${tag}] ${e.message}`))
    page.on('console', (m) => {
      if (m.type() === 'error') console.log(`  [${tag} console]`, m.text().slice(0, 300))
    })
  }
  const shot = (page, name) => page.screenshot({ path: path.join(OUT, name + '.png'), fullPage: true })
  const fill = (page, testId, value) => page.locator(`[data-testid="${testId}"] input`).first().fill(value)
  const tid = (page, id) => page.locator(`[data-testid="${id}"]`)

  // ========== 技师：登录 → 上班 ==========
  const tp = await ctx.newPage()
  watch(tp, 'tech')
  await tp.goto(FRONT + '/#/pages/index/index')
  await tid(tp, 'go-tech').click()
  await tid(tp, 'login-tenant').waitFor()
  await fill(tp, 'login-tenant', TENANT_NAME)
  await fill(tp, 'login-username', d.username)
  await fill(tp, 'login-password', TECH_PASSWORD)
  await tid(tp, 'login-submit').click()
  await tid(tp, 'work-status').waitFor({ timeout: 20000 })
  step('技师登录（单门店自动进入）')
  await tid(tp, 'btn-on-duty').click()
  await tid(tp, 'queue-position').waitFor({ timeout: 10000 })
  const queueText = await tid(tp, 'queue-position').innerText()
  if (!/1/.test(queueText)) throw new Error('排队位置不对：' + queueText)
  step('上班，排队位置：' + queueText.trim())

  // 前台派点钟（接口）
  const order = await api('POST', '/clock/order/dispatch', {
    token: d.token,
    store: d.store,
    body: { sessionId: d.session, seatId: d.seat, itemId: d.item.id, technicianId: d.techId, idempotencyKey: key('disp') }
  })
  await tp.reload()
  await tid(tp, 'current-clock').waitFor({ timeout: 15000 })
  const clockRoom = await tid(tp, 'clock-room').innerText()
  if (!clockRoom.includes(d.room.roomNo)) throw new Error('当前钟没有包房号：' + clockRoom)
  await tid(tp, 'btn-report-start').click()
  await tid(tp, 'clock-status').filter({ hasText: '上钟中' }).waitFor({ timeout: 10000 })
  step('看到当前钟（' + clockRoom.trim() + '）并报钟开始')
  await tid(tp, 'btn-request-ext').click()
  await tid(tp, 'ext-url').waitFor({ timeout: 10000 })
  const extUrl = (await tid(tp, 'ext-url').innerText()).trim()
  await shot(tp, 't1-tech-ext-qr')
  if (!/scene=[0-9A-Za-z.]{20,32}$/.test(extUrl)) throw new Error('加钟确认码内容不对：' + extUrl)
  step('发起加钟，出确认二维码（scene 短码）')

  // ========== 顾客：扫包房码进入（真实顾客会话令牌） ==========
  const cp = await ctx.newPage()
  watch(cp, 'customer')
  await cp.goto(`${FRONT}/#/pages/index/index?scene=${encodeURIComponent(d.scene)}`)
  await tid(cp, 'room-name').waitFor({ timeout: 20000 })
  const roomName = await tid(cp, 'room-name').innerText()
  if (!roomName.includes(d.room.roomNo)) throw new Error('包房名不对：' + roomName)
  const stored = await cp.evaluate(() => JSON.parse(localStorage.getItem('moozu.customer') || 'null'))
  const roomToken = stored && (stored.data || stored).roomToken
  if (!roomToken || !String(roomToken).startsWith('r.')) throw new Error('没有拿到顾客会话令牌：' + JSON.stringify(stored))
  await shot(cp, 'c1-room-home')
  step('顾客扫包房码进入（scene → 顾客会话令牌）：' + roomName.trim())

  // 会员：模拟微信登录（扫码时已静默登录）→ 手机号授权 → 自动建档
  await tid(cp, 'tile-member').click()
  await tid(cp, 'member-mobile').waitFor({ timeout: 15000 })
  const mobile = '139' + String(Math.floor(10000000 + Math.random() * 89999999))
  await fill(cp, 'member-mobile', mobile)
  await tid(cp, 'member-phone').click()
  await tid(cp, 'member-profile').waitFor({ timeout: 15000 })
  const masked = (await tid(cp, 'member-mobile-masked').innerText()).trim()
  if (masked !== mobile.slice(0, 3) + '****' + mobile.slice(-4)) throw new Error('手机号没有脱敏：' + masked)
  await shot(cp, 'c1b-member')
  step('会员：模拟微信登录 + 手机号授权建档，手机号脱敏 ' + masked)
  await cp.goBack()

  // 地图：我的包房高亮；自助找房（3 楼的包房）
  await tid(cp, 'tile-map').click()
  await tid(cp, 'floor-map').waitFor({ timeout: 15000 })
  await cp.locator('.fm-mine').first().waitFor({ timeout: 10000 })
  await fill(cp, 'find-input', d.other.roomNo)
  await tid(cp, 'find-btn').click()
  await cp.locator('.fm-target').first().waitFor({ timeout: 10000 })
  await tid(cp, 'map-guide').waitFor()
  await shot(cp, 'c2-floor-map')
  step(`楼层地图：我的包房高亮，找到 ${d.other.roomNo}（${(await tid(cp, 'map-guide').innerText()).trim()}）`)
  await cp.goBack()

  // 点歌：搜歌 → 点两首 → 已点队列 → 切歌
  await tid(cp, 'tile-karaoke').click()
  await cp.locator('.song-add').first().waitFor({ timeout: 15000 })
  await cp.locator('.song-add').nth(0).click()
  await cp.waitForTimeout(500)
  await cp.locator('.song-add').nth(1).click()
  await cp.waitForTimeout(500)
  await tid(cp, 'tab-queue').click()
  await cp.locator('.queue-item').first().waitFor({ timeout: 10000 })
  const queued = await cp.locator('.queue-item').count()
  const q = await api('GET', '/karaoke/queue/get?sessionId=' + d.session, { token: d.token, store: d.store })
  const serverCount = (q.state.items || []).length + (q.state.nowPlaying ? 1 : 0)
  if (serverCount < 2) throw new Error('后端已点队列不足 2 首：' + JSON.stringify(q.state))
  await tid(cp, 'btn-next').click()
  await cp.waitForTimeout(800)
  await shot(cp, 'c3-karaoke-queue')
  step(`点歌：已点 ${queued} 首（后端队列 ${serverCount} 首），切歌已发送`)

  // 扫加钟确认码 → 确认
  await cp.goto(extUrl)
  await tid(cp, 'ext-preview').waitFor({ timeout: 15000 })
  const amountText = await tid(cp, 'ext-amount').innerText()
  if (!amountText.includes('198')) throw new Error('加钟预览金额不对：' + amountText)
  await tid(cp, 'ext-confirm').waitFor({ timeout: 15000 })
  await shot(cp, 'c4-extension-confirm')
  await tid(cp, 'ext-confirm').click()
  await tid(cp, 'ext-result').waitFor({ timeout: 15000 })
  const extResult = await tid(cp, 'ext-result').innerText()
  await shot(cp, 'c5-extension-confirmed')
  step('顾客确认加钟：' + extResult.replace(/\s+/g, ' ').trim())

  // ========== 技师：看到已加钟 → 报钟结束 ==========
  await tp.bringToFront()
  await tp.reload()
  await tid(tp, 'current-clock').filter({ hasText: '已加 1' }).waitFor({ timeout: 15000 })
  await tid(tp, 'btn-report-finish').click()
  await tp.locator('.uni-modal__btn_primary').click()
  await tid(tp, 'no-clock').waitFor({ timeout: 15000 })
  await shot(tp, 't2-tech-finished')
  step('技师报钟结束，回到无钟状态')

  const detail = await api('GET', '/trade/session/get?id=' + d.session, { token: d.token, store: d.store })
  const svc = detail.items.filter((x) => x.itemType === 'SERVICE')
  if (svc.length !== 1 || svc[0].amount !== 19800 * 2) {
    throw new Error('账单服务明细不对：' + JSON.stringify(svc))
  }
  step('账单写入服务明细 ' + svc[0].name + ' ' + svc[0].amount / 100 + ' 元（1 个钟 + 加 1 个钟）')

  // 前台开始结账 → 顾客在线支付（模拟通道 + 模拟回调写交易收款）
  await api('POST', '/trade/bill/start-settle?sessionId=' + d.session, { token: d.token, store: d.store })
  await cp.goto(`${FRONT}/#/pages-customer/bill`)
  await cp.getByText(svc[0].name).first().waitFor({ timeout: 15000 })
  await tid(cp, 'bill-pay').waitFor({ timeout: 15000 })
  await shot(cp, 'c6-bill-settling')
  await tid(cp, 'bill-pay').click()
  await tid(cp, 'bill-paid').waitFor({ timeout: 20000 })
  await shot(cp, 'c7-bill-paid')
  const after = await api('GET', '/trade/session/get?id=' + d.session, { token: d.token, store: d.store })
  const wx = after.payments.filter((p) => p.method === 'WXPAY')
  if (after.bill.status !== 'PAID' || wx.length !== 1) throw new Error('账单没有结清：' + JSON.stringify(after.bill))
  step('顾客在线支付 ' + wx[0].amount / 100 + ' 元（模拟支付通道），账单结清')

  await browser.close()
  if (errors.length) {
    console.log('页面错误：\n' + errors.join('\n'))
    process.exit(1)
  }
  console.log('冒烟通过（order ' + order.id + '）')
}

main().catch((e) => {
  console.error('冒烟失败：', e)
  process.exit(1)
})
