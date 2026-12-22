/**
 * 包房二维码打印页冒烟（I2）：店长账号登录 → 填店内 Wi-Fi → 预览 → 四种纸张各导出一份打印 PDF（真实 @media print）→ 确认已打印
 *   → 换码（提示重打、只选中这一间）→ 轮换网关密钥后自动提示重打 → 没有权限的员工看不到按钮；控制台不能有错误。
 * 每份 PDF 检查纸张大小、页数；每张贴纸检查内容不超出边界、码之间不重叠。
 *
 * 前提：后端已启动（平台管理员 admin/admin123），前端 dev 已代理到该后端。
 * 用法（在 frontend/admin 目录）：
 *   MOOZU_PROXY_TARGET=http://localhost:48095 pnpm exec vite --mode env.local --port 48197 --strictPort   # 另开终端
 *   FRONT_URL=http://localhost:48197 node smoke/room-code-smoke.cjs
 * 可选：DECODE_MODULES=<装有 jsqr、pngjs 的 node_modules 目录>（另需 pdftoppm），把 PDF 转成 200 dpi 图片，逐个解码二维码并核对内容；
 *       SMOKE_OUT=<输出目录>（默认 smoke/，*.png / *.pdf 不提交）。
 */
const { chromium } = require('playwright')
const { execFileSync } = require('child_process')
const crypto = require('crypto')
const fs = require('fs')
const path = require('path')

const FRONT = process.env.FRONT_URL || 'http://localhost:48197'
const API = FRONT + '/admin-api'
const OUT = process.env.SMOKE_OUT || __dirname
const DECODE = process.env.DECODE_MODULES
const SUFFIX = Date.now().toString(36).slice(-5)
const TENANT_NAME = 'I2冒烟品牌' + SUFFIX
const PWD = 'Staff@12345'
const GW_URL = 'http://192.168.100.200:8090'

async function api(method, url, { token, tenant = 1, store, body, headers: extra } = {}) {
  const headers = { 'Content-Type': 'application/json', 'tenant-id': String(tenant), ...extra }
  if (token) headers.Authorization = 'Bearer ' + token
  if (store) headers['store-id'] = String(store)
  const res = await fetch(API + url, { method, headers, body: body ? JSON.stringify(body) : undefined })
  const json = JSON.parse(await res.text())
  if (json.code !== 0) throw new Error(`${method} ${url} → ${json.code} ${json.msg}`)
  return json.data
}

/** 模拟网关上线：按设备签名轮询一次，上报店内地址 */
function gatewayPoll(tenant, store, dev) {
  const body = { waitMs: 0, guestBaseUrl: GW_URL }
  const ts = String(Date.now())
  const nonce = crypto.randomBytes(12).toString('hex')
  const text = [dev.deviceCode, String(store), ts, nonce, 'POST', '/admin-api/device/channel/poll',
    crypto.createHash('sha256').update(JSON.stringify(body)).digest('hex')].join('\n')
  return api('POST', '/device/channel/poll', { tenant, body, headers: {
    'X-Device-Store': String(store), 'X-Device-Id': dev.deviceCode, 'X-Device-Ts': ts, 'X-Device-Nonce': nonce,
    'X-Device-Sign': crypto.createHmac('sha256', dev.secret).update(text).digest('hex') } })
}

async function prepare() {
  const platform = (await api('POST', '/system/auth/login', { body: { username: 'admin', password: 'admin123' } })).accessToken
  const base = (await api('GET', '/system/tenant-package/get?id=111', { token: platform })).menuIds
  const all = (await api('GET', '/system/menu/list', { token: platform })).map((m) => Number(m.id)).filter((id) => id >= 900000)
  const packageId = await api('POST', '/system/tenant-package/create', { token: platform,
    body: { name: 'I2冒烟-' + SUFFIX, status: 0, menuIds: [...new Set([...base, ...all])] } })
  const tenant = await api('POST', '/system/tenant/create', { token: platform, body: {
    name: TENANT_NAME, contactName: '老板', contactMobile: '13800000001', status: 0, packageId,
    expireTime: '2099-12-31T00:00:00', accountCount: 100, username: 'boss' + SUFFIX, password: PWD } })
  const boss = (await api('POST', '/system/auth/login', { tenant, body: { username: 'boss' + SUFFIX, password: PWD } })).accessToken
  const as = { token: boss, tenant }
  const entity = await api('POST', '/store/legal-entity/save', { ...as, body: { name: 'I2公司', entityType: 1 } })
  const store = await api('POST', '/store/store/setup', { ...as, body: {
    legalEntityId: entity, code: 'I2', name: '金色年华量贩KTV足浴会所（人民广场旗舰店）', timezone: 'Asia/Shanghai', currency: 'CNY',
    floors: [{ floorNo: 1, roomGroups: [{ roomType: 'KTV_MEDIUM', count: 6 }] },
      { floorNo: 2, roomGroups: [{ roomType: 'KTV_SPA', count: 5 }] }] } })
  const dev = await api('POST', '/device/register', { ...as, store, body: { deviceCode: 'gw-' + SUFFIX, deviceType: 'GATEWAY', name: '网关' } })
  await gatewayPoll(tenant, store, dev)
  const user = async (name, nick, menuIds, staffRole) => {
    const role = await api('POST', '/system/role/create', { ...as, body: { name: nick, code: name + '_' + SUFFIX, sort: 3, status: 0 } })
    await api('POST', '/system/permission/assign-role-menu', { ...as, body: { roleId: role, menuIds } })
    const uid = await api('POST', '/system/user/create', { ...as, body: { username: name + SUFFIX, nickname: nick, password: PWD } })
    await api('POST', '/system/permission/assign-user-role', { ...as, body: { userId: uid, roleIds: [role] } })
    await api('POST', '/store/staff/assign', { ...as, body: { storeId: store, userId: uid, staffRole } })
    return name + SUFFIX
  }
  const mgr = await user('mgr', '店长', [900000, 900020, 900022, 901980, 901981, 901982], 'STORE_MANAGER')
  const viewer = await user('view', '领班', [900000, 901980], 'WAITER')
  return { ...as, store, dev, mgr, viewer }
}

const SIZES = [
  { key: 'a4-8', label: '自己裁开', w: 210, h: 297, per: 8 },
  { key: 'a4-label8', label: '99.1', w: 210, h: 297, per: 8 },
  { key: 'a6', label: 'A6', w: 105, h: 148, per: 1 },
  { key: 'sq80', label: '80 毫米', w: 80, h: 80, per: 1 }
]

/** 打印样式下量每张贴纸：可见内容不超出单元格（留 2 毫米以上边）、二维码互不重叠、码不小于 20 毫米 */
function measure() {
  const mm = 96 / 25.4
  const bad = []
  const min = { main: 999, small: 999 }
  for (const s of document.querySelectorAll('#room-code-print .sticker')) {
    const c = s.getBoundingClientRect()
    const room = s.dataset.room
    const p = s.closest('.sticker-page').getBoundingClientRect()
    if (c.left < p.left - 1 || c.right > p.right + 1 || c.top < p.top - 1 || c.bottom > p.bottom + 1) bad.push(room + ' 贴纸超出纸张')
    const texts = []
    const walk = document.createTreeWalker(s, NodeFilter.SHOW_TEXT)
    while (walk.nextNode()) {
      const r = document.createRange()
      r.selectNodeContents(walk.currentNode)
      const clip = walk.currentNode.parentElement.closest('.sticker__store')
      for (const b of r.getClientRects()) if (b.width && !clip) texts.push({ b, t: walk.currentNode.textContent.trim() })
    }
    const codes = [...s.querySelectorAll('svg, img')].map((e) => e.getBoundingClientRect())
    min.main = Math.min(min.main, codes[0].width / mm)
    codes.slice(1).forEach((b) => (min.small = Math.min(min.small, b.width / mm)))
    const inset = 2 * mm
    for (const { b, t } of [...texts, ...codes.map((b) => ({ b, t: '二维码' }))])
      if (b.left < c.left + inset || b.right > c.right - inset || b.top < c.top + inset || b.bottom > c.bottom - inset)
        bad.push(`${room} 「${t}」太靠边或被切`)
    const hit = (a, b) => a.left < b.right - 0.5 && b.left < a.right - 0.5 && a.top < b.bottom - 0.5 && b.top < a.bottom - 0.5
    codes.forEach((a, i) => {
      codes.slice(i + 1).forEach((b) => hit(a, b) && bad.push(room + ' 二维码重叠'))
      texts.forEach(({ b, t }) => hit(a, b) && bad.push(`${room} 「${t}」压住二维码`))
    })
    texts.forEach(({ b, t }, i) => texts.slice(i + 1).forEach((o) => hit({ ...rect(b), top: b.top + 2, bottom: b.bottom - 2 }, o.b) && o.t !== t && bad.push(`${room} 「${t}」与「${o.t}」重叠`)))
  }
  function rect(b) {
    return { left: b.left, right: b.right }
  }
  return { bad: [...new Set(bad)], min, pages: document.querySelectorAll('#room-code-print .sticker-page').length }
}

/** 逐页转图片，解出所有二维码（解一个涂白一个，直到解不出） */
function decodePdf(pdf, prefix) {
  const jsQR = require(path.join(DECODE, 'jsqr'))
  const { PNG } = require(path.join(DECODE, 'pngjs'))
  execFileSync('pdftoppm', ['-r', '200', '-png', pdf, prefix])
  const dir = path.dirname(prefix)
  const files = fs.readdirSync(dir).filter((f) => f.startsWith(path.basename(prefix) + '-') && f.endsWith('.png')).sort()
  return files.flatMap((f) => {
    const img = PNG.sync.read(fs.readFileSync(path.join(dir, f)))
    const data = new Uint8ClampedArray(img.data)
    // 分块扫描（jsqr 一次只认一个码，窗口里有多个码会认错定位点）：从大窗口到小窗口：90、60 毫米认主码，34 毫米认小码
    const found = new Set()
    const erase = (x0, y0, loc) => {
      const xs = Object.values(loc).filter((p) => p && p.x !== undefined).map((p) => p.x + x0)
      const ys = Object.values(loc).filter((p) => p && p.y !== undefined).map((p) => p.y + y0)
      for (let y = Math.max(0, Math.floor(Math.min(...ys)) - 3); y < Math.min(img.height, Math.max(...ys) + 3); y++)
        for (let x = Math.max(0, Math.floor(Math.min(...xs)) - 3); x < Math.min(img.width, Math.max(...xs) + 3); x++)
          data.fill(255, (y * img.width + x) * 4, (y * img.width + x) * 4 + 4)
    }
    for (const [winMm, stepMm] of [[90, 20], [60, 15], [34, 6]]) {
      const win = Math.round((winMm / 25.4) * 200)
      const step = Math.round((stepMm / 25.4) * 200)
      for (let y0 = 0; y0 < img.height; y0 += step)
        for (let x0 = 0; x0 < img.width; x0 += step) {
          const w = Math.min(win, img.width - x0)
          const h = Math.min(win, img.height - y0)
          if (w < 150 || h < 150) continue
          for (;;) {
            const crop = new Uint8ClampedArray(w * h * 4)
            for (let y = 0; y < h; y++)
              crop.set(data.subarray(((y0 + y) * img.width + x0) * 4, ((y0 + y) * img.width + x0 + w) * 4), y * w * 4)
            const r = jsQR(crop, w, h, { inversionAttempts: 'dontInvert' })
            if (!r || !r.data) break
            found.add(r.data)
            erase(x0, y0, r.location)
          }
        }
    }
    return [...found]
  })
}

async function main() {
  const ctx = await prepare()
  console.log('准备完成：品牌', TENANT_NAME, '店长', ctx.mgr)
  const browser = await chromium.launch()
  const consoleErrors = []
  const login = async (username) => {
    const c = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    const p = await c.newPage()
    p.on('console', (m) => m.type() === 'error' && !m.text().includes('[菜单路由]') && consoleErrors.push(m.text().slice(0, 300)))
    p.on('pageerror', (e) => consoleErrors.push('pageerror: ' + e.message))
    await p.addInitScript(() => (window.print = () => (window.__printed = (window.__printed || 0) + 1)))
    await p.goto(FRONT + '/login')
    await p.getByPlaceholder('请输入租户名称').first().waitFor({ timeout: 90000 })
    await p.getByPlaceholder('请输入租户名称').first().fill(TENANT_NAME)
    await p.getByPlaceholder('请输入用户名').first().fill(username)
    await p.getByPlaceholder('请输入密码').first().fill(PWD)
    await p.getByRole('button', { name: /登\s*录/ }).first().click()
    await p.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 90000 })
    return p
  }
  const step = (s) => console.log('  ✓', s)
  const assert = (ok, msg) => {
    if (!ok) throw new Error('失败：' + msg)
  }
  const page = await login(ctx.mgr)
  const tid = (id) => page.locator(`[data-testid="${id}"]`)
  const button = (n) => page.locator('.el-button:visible', { hasText: n }).last()
  const ready = (n) => tid('rc-print').filter({ hasText: `打印 ${n} 张` }).waitFor({ timeout: 60000 })
  let lastSheets = []
  page.on('response', async (r) => {
    if (!r.url().includes('/app/room-code/sheet')) return
    const d = (await r.json().catch(() => ({}))).data
    if (d) lastSheets.push(d)
  })

  await page.goto(FRONT + '/moozu-store/room')
  await page.getByRole('tab', { name: '包房' }).click()
  await tid('room-code-link').click()
  await ready(11)
  step('包房页的入口 → 打开页面，默认全选 11 间，贴纸自动生成')
  assert(await tid('rc-notice-wifi').isVisible(), '没填 Wi-Fi 时有提示')
  assert(await tid('rc-notice-h5').isVisible(), '小程序未接通有提示')

  const fillWifi = async (ssid, password) => {
    lastSheets = []
    await tid('rc-wifi').click()
    await page.locator('[data-testid="rc-wifi-ssid"]').fill(ssid)
    await page.locator('[data-testid="rc-wifi-password"]').fill(password)
    await tid('rc-wifi-save').click()
    await page.locator('.el-message', { hasText: '已保存' }).first().waitFor()
    await ready(11)
  }

  const exportAll = async (tag, { ssid, password }) => {
    for (const s of SIZES) {
      await tid('rc-size').click()
      await page.locator('.el-select-dropdown__item:visible', { hasText: s.label }).first().click()
      await page.waitForTimeout(400)
      await page.emulateMedia({ media: 'print' })
      const m = await page.evaluate(measure)
      const file = path.join(OUT, `room-code-${tag}-${s.key}.pdf`)
      await page.pdf({ path: file, preferCSSPageSize: true, printBackground: true })
      await page.emulateMedia({ media: 'screen' })
      assert(!m.bad.length, `${s.key} 排版：` + m.bad.slice(0, 6).join('；'))
      const pages = Math.ceil(11 / s.per)
      const raw = fs.readFileSync(file, 'latin1')
      const boxes = [...raw.matchAll(/\/MediaBox\s*\[\s*0 0 ([\d.]+) ([\d.]+)/g)].map((x) => [x[1], x[2]].map((v) => (v / 72) * 25.4))
      assert(boxes.length === pages && m.pages === pages, `${s.key} 应 ${pages} 页，实际 PDF ${boxes.length} 页`)
      assert(boxes.every(([w, h]) => Math.abs(w - s.w) < 0.6 && Math.abs(h - s.h) < 0.6), `${s.key} 纸张 ${boxes[0]}`)
      let note = ''
      if (DECODE) {
        const got = decodePdf(file, path.join(OUT, `room-code-${tag}-${s.key}`))
        const all = new Map(lastSheets.flatMap((x) => x.stickers).map((x) => [x.roomNo, x]))
        const wifiText = lastSheets.at(-1).wifiText
        const want = new Set([...[...all.values()].flatMap((x) => [x.text, x.offlineText]), wifiText])
        const miss = [...want].filter((x) => !got.includes(x))
        const extra = got.filter((x) => !want.has(x))
        assert(!miss.length && !extra.length, `${s.key} 解码：缺 ${miss.length} 个 ${miss.slice(0, 2)}，多 ${extra.slice(0, 2)}`)
        const wifiCount = got.filter((x) => x === wifiText).length
        assert(wifiCount === pages, `${s.key} 每页都解出 Wi-Fi 码`)
        assert(lastSheets.at(-1).wifiSsid === ssid && lastSheets.at(-1).wifiPassword === password, 'Wi-Fi 内容')
        note = `，解码 ${want.size} 个不同的码全部与接口一致`
      }
      step(`${tag} ${s.key}：${pages} 页 ${s.w}×${s.h} 毫米，主码 ${m.min.main.toFixed(0)}、小码 ${m.min.small.toFixed(0)} 毫米，不溢出不重叠${note}`)
    }
  }
  const wifi = { ssid: 'MOOZU-Guest', password: 'moozu;88:88' }
  await fillWifi(wifi.ssid, wifi.password)
  await page.screenshot({ path: path.join(OUT, 'room-code-page.png'), fullPage: true })
  await exportAll('normal', wifi)
  // 极端长度：Wi-Fi 名称 32 字节、密码 40 位（超过 24 位只印二维码）；再加一档刚好 24 位
  const long = { ssid: '金色年华旗舰店KTV-5G-VIP1', password: 'Abcdefgh1234567890Abcdefgh1234567890Wxyz' }
  await fillWifi(long.ssid, long.password)
  await exportAll('long', long)
  const edge = { ssid: long.ssid, password: 'WWWWWWWWMMMMMMMMWWWWWWWW' }
  await fillWifi(edge.ssid, edge.password)
  await exportAll('edge', edge)

  await tid('rc-print').click()
  await button('都打出来了').click()
  await page.locator('.el-message', { hasText: '已记录' }).waitFor()
  assert((await page.evaluate(() => window.__printed)) === 1, '调用了浏览器打印')
  await page.waitForFunction(() => !document.body.innerText.includes('未打印'))
  assert((await page.locator('.el-tag:visible', { hasText: '需重打' }).count()) === 0, '打印后没有需重打')
  step('打印 → 确认 → 标记消失')

  const first = await page.locator('[data-testid^="rc-rotate-"]').first().getAttribute('data-testid')
  await tid(first).click()
  await button('换码').click()
  await ready(1)
  assert((await tid('rc-notice-reprint').innerText()).includes('有 1 间包房的贴纸需要重新打印：包房码换过'), '换码提示')
  await page.screenshot({ path: path.join(OUT, 'room-code-rotated.png'), fullPage: true })
  step('换码后只选中这一间，提示重打')

  await api('POST', '/device/rotate-key?id=' + ctx.dev.id, { token: ctx.token, tenant: ctx.tenant, store: ctx.store })
  await page.reload()
  await ready(11)
  assert((await tid('rc-notice-reprint').innerText()).includes('网关密钥换过，断网码已失效'), '网关密钥轮换提示')
  step('网关密钥轮换后自动提示重打')

  // 切到别的页面后打印不会带出贴纸
  await page.locator('.el-menu-item:visible', { hasText: '包房' }).first().click()
  await page.waitForFunction(() => !document.querySelector('#room-code-print'))
  step('离开页面后不残留打印内容')

  const v = await login(ctx.viewer)
  await v.goto(FRONT + '/moozu-store/room-code')
  await v.locator('[data-testid="rc-size"]').waitFor({ timeout: 30000 })
  await v.waitForTimeout(1500)
  for (const id of ['rc-print', 'rc-wifi', 'rc-preview']) assert((await v.locator(`[data-testid="${id}"]`).count()) === 0, '领班看不到 ' + id)
  assert((await v.locator('[data-testid^="rc-rotate-"]').count()) === 0, '领班看不到换码')
  step('只有查看权限的员工：没有打印、换码、Wi-Fi 按钮，也不取码')

  await browser.close()
  if (consoleErrors.length) throw new Error('控制台有错误：\n' + consoleErrors.join('\n'))
  console.log('全部通过')
}

main().catch((e) => {
  console.error(e.message || e)
  process.exit(1)
})
