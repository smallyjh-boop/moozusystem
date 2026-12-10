/**
 * 管理后台冒烟（A1：门店基础 / 钟房 / 会员 / 营销页面），用品牌老板账号走一遍：
 *   开店向导建店 → 批量加包房 → 加员工 → 改配置项 → 建服务项目和技师 → 看板签到看到技师 → 派钟、上钟、下钟
 *   → 开会员卡（查看明文手机号、打标签）→ 建等级 → 建卡种、售次卡 → 调积分 → 导入 3 行 CSV
 *   → 建优惠券 → 人群预览 → 跑一个人群发券活动 → 触达记录 / 效果统计；每个新页面至少打开一次，控制台不能有错误。
 * B1 补的接口：经营主体有门店在用不能删 / 停用 / 启用、品牌门店列表（主体名称、包房数）、包房批量新增（房号冲突整体失败）、
 *   楼层新增 / 删除（有包房不能删）、客位加 / 删、钟单按营业日查询、会员按昵称搜索、券记录页。
 *
 * 前提：后端已启动（平台管理员 admin/admin123，租户「芋道源码」），前端 dev 已启动并代理到该后端；
 *       登录时显式填写租户 / 账号 / 密码（租户开关等公共配置在已提交的 .env.<mode> 里，不依赖本地 .env）。
 * 用法（在 frontend/admin 目录）：
 *   MOOZU_PROXY_TARGET=http://localhost:48085 pnpm exec vite --mode env.local --port 48197 --strictPort   # 另开终端
 *   FRONT_URL=http://localhost:48197 node smoke/admin-a1-smoke.cjs
 * 脚本先用平台管理员接口开通一个品牌（套餐含门店 / 营业 / 钟房 / 会员 / 营销菜单），其余全部走界面。截图写到 smoke/a1-*.png（不提交）。
 */
const { chromium } = require('playwright')
const path = require('path')

const FRONT = process.env.FRONT_URL || 'http://localhost:48197'
const API = FRONT + '/admin-api'
const OUT = __dirname
const SUFFIX = Date.now().toString(36).slice(-5)
const TENANT_NAME = 'A1冒烟品牌' + SUFFIX
const BOSS = 'boss' + SUFFIX
const BOSS_PWD = 'Boss@12345'
const MOBILE = '139' + String(Date.now()).slice(-8)

async function api(method, url, { token, tenant = 1, store, body } = {}) {
  const headers = { 'Content-Type': 'application/json', 'tenant-id': String(tenant) }
  if (token) headers.Authorization = 'Bearer ' + token
  if (store) headers['store-id'] = String(store)
  const res = await fetch(API + url, { method, headers, body: body ? JSON.stringify(body) : undefined })
  const json = JSON.parse(await res.text())
  if (json.code !== 0) throw new Error(`${method} ${url} → ${json.code} ${json.msg}`)
  return json.data
}

const inRanges = (id) =>
  (id >= 900000 && id < 900200) ||
  (id >= 900300 && id < 900500) ||
  (id >= 900600 && id < 900700) ||
  (id >= 901200 && id < 901300) ||
  (id >= 901650 && id < 901700)

/** 平台管理员：建套餐（基础套餐 + moozu 门店 / 营业 / 前台 / 钟房 / 会员 / 营销菜单）+ 开通品牌（老板账号） */
async function prepare() {
  const { accessToken: platform } = await api('POST', '/system/auth/login', {
    body: { username: 'admin', password: 'admin123' }
  })
  const base = (await api('GET', '/system/tenant-package/get?id=111', { token: platform })).menuIds
  const all = (await api('GET', '/system/menu/list', { token: platform })).map((m) => Number(m.id))
  const packageId = await api('POST', '/system/tenant-package/create', {
    token: platform,
    body: { name: 'A1冒烟-' + SUFFIX, status: 0, menuIds: [...new Set([...base, ...all.filter(inRanges)])] }
  })
  const tenant = await api('POST', '/system/tenant/create', {
    token: platform,
    body: {
      name: TENANT_NAME,
      contactName: '老板',
      contactMobile: '13800000001',
      status: 0,
      packageId,
      expireTime: '2099-12-31T00:00:00',
      accountCount: 100,
      username: BOSS,
      password: BOSS_PWD
    }
  })
  return { tenant }
}

let page

async function main() {
  const { tenant } = await prepare()
  console.log('准备完成：品牌', TENANT_NAME, '老板', BOSS)
  const browser = await chromium.launch()
  page = await browser.newPage({ viewport: { width: 1440, height: 900 } })
  const consoleErrors = []
  page.on('console', (m) => {
    // 芋道 V1 基线和其他模块（A2 范围）的菜单在本前端可能还没有页面，"未找到视图组件"的提示忽略
    if (m.type() === 'error' && !m.text().includes('[菜单路由]')) consoleErrors.push(m.text().slice(0, 300))
  })
  page.on('pageerror', (e) => consoleErrors.push('pageerror: ' + e.message))
  const shot = (name) => page.screenshot({ path: path.join(OUT, 'a1-' + name + '.png'), fullPage: true })
  const step = (s) => console.log('  ✓', s)
  const tid = (id) => page.locator(`[data-testid="${id}"]`)
  // el-input 把 data-testid 透传到内部 input，el-input-number 留在外层 div：两种都兼容
  const fill = async (id, value) => {
    const inner = page.locator(`[data-testid="${id}"] input, [data-testid="${id}"] textarea`)
    const target = (await inner.count()) > 0 ? inner.first() : tid(id)
    await target.fill(String(value))
  }
  /** 点开 el-select 后选可见的下拉项 */
  const choose = async (id, text) => {
    await tid(id).click()
    await page.locator('.el-select-dropdown__item:visible', { hasText: text }).first().click()
  }
  /** 远程搜索会员（MemberPicker）：输入完整手机号精确查找 */
  const pickMember = async (id) => {
    await tid(id).click()
    await page.keyboard.type(MOBILE)
    await page.locator('.el-select-dropdown__item:visible', { hasText: '****' }).first().click()
  }
  const toast = (text) => page.locator('.el-message', { hasText: text }).first().waitFor({ timeout: 15000 })
  /** 接口业务错误（axios 拦截器用 ElNotification 弹出） */
  const notify = (text) => page.locator('.el-notification', { hasText: text }).first().waitFor({ timeout: 15000 })
  const visit = async (route, readyTestId) => {
    await page.goto(FRONT + route)
    await tid(readyTestId).first().waitFor({ timeout: 30000 })
  }
  const dialogBtn = (text) => page.locator('.el-dialog:visible .el-button', { hasText: text }).last()

  // 1. 登录（品牌老板）：等登录页加载出租户输入框，再显式填写租户 / 账号 / 密码
  await page.goto(FRONT + '/login')
  await page.getByPlaceholder('请输入租户名称').first().waitFor({ timeout: 60000 })
  await page.getByPlaceholder('请输入租户名称').first().fill(TENANT_NAME)
  await page.getByPlaceholder('请输入用户名').first().fill(BOSS)
  await page.getByPlaceholder('请输入密码').first().fill(BOSS_PWD)
  await page.getByRole('button', { name: /登\s*录/ }).first().click()
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 90000 })
  step('品牌老板登录')

  // 2. 经营主体
  await visit('/moozu-store/legal-entity', 'entity-table')
  await tid('entity-add').click()
  await fill('entity-name', 'A1冒烟公司' + SUFFIX)
  await tid('entity-save').click()
  await toast('已保存')
  step('新建经营主体')

  // 3. 开店向导：1F 4 间 K歌中包；2F 3 间足疗房
  await visit('/moozu-store/store', 'store-table')
  await tid('store-wizard-open').click()
  await choose('wizard-entity', 'A1冒烟公司' + SUFFIX)
  await fill('wizard-code', 'A1' + SUFFIX.toUpperCase())
  await fill('wizard-name', 'A1冒烟店')
  await tid('wizard-next').click()
  await tid('wizard-add-floor').click()
  await choose('wizard-type-1-0', '足疗房')
  await fill('wizard-count-1-0', 3)
  await tid('wizard-next').click()
  await tid('wizard-summary').getByText('7', { exact: true }).first().waitFor()
  await shot('1-wizard')
  await tid('wizard-submit').click()
  await toast('开店成功')
  await tid('store-switch').waitFor({ timeout: 30000 })
  step('开店向导建店（2 层 7 间）')

  // 3b. 品牌门店列表：主体名称、包房数
  const storeRow = page.locator('[data-testid="store-table"] .el-table__row', { hasText: 'A1冒烟店' })
  await storeRow.getByText('A1冒烟公司' + SUFFIX).waitFor({ timeout: 15000 })
  await storeRow.locator('td', { hasText: /^7$/ }).first().waitFor()
  step('品牌门店列表显示主体名称、包房 7 间')

  // 3c. 经营主体：有门店在用不能删 → 停用 → 启用
  await visit('/moozu-store/legal-entity', 'entity-table')
  const entityRow = page.locator('[data-testid="entity-table"] .el-table__row', { hasText: 'A1冒烟公司' + SUFFIX })
  await entityRow.getByRole('button', { name: '删除' }).click()
  await page.locator('.el-message-box .el-button--primary').click()
  await notify('不能删除，只能停用')
  await entityRow.getByRole('button', { name: '停用' }).click()
  await page.locator('.el-message-box .el-button--primary').click()
  await toast('已停用')
  await entityRow.getByText('停用', { exact: true }).first().waitFor()
  await entityRow.getByRole('button', { name: '启用' }).click()
  await toast('已启用')
  await entityRow.getByText('正常', { exact: true }).first().waitFor()
  step('经营主体：在用不能删、停用、启用')

  // 4. 包房：批量新增 2 间
  await visit('/moozu-store/room', 'room-table')
  await page.locator('[data-testid="room-table"] .el-table__row').nth(6).waitFor()
  await tid('room-batch-open').click()
  await fill('batch-count', 2)
  await tid('batch-confirm').click()
  await toast('已新增 2 间')
  await page.locator('[data-testid="room-table"] .el-table__row').nth(8).waitFor()
  // 房号冲突（从 1 号起与已有 V101 冲突）：整体失败，一间都不建
  await tid('room-batch-open').click()
  await fill('batch-start', 1)
  await fill('batch-count', 3)
  await tid('batch-confirm').click()
  await notify('房号已存在')
  await dialogBtn('取消').click()
  await page.waitForTimeout(500)
  const roomRows = await page.locator('[data-testid="room-table"] .el-table__row').count()
  if (roomRows !== 9) throw new Error('批量新增冲突后包房数应仍为 9，实际 ' + roomRows)
  step('包房批量新增 2 间；房号冲突整体失败')

  // 4b. 楼层：新增 3F → 有包房的 1F 不能删 → 删除空的 3F
  await page.getByRole('tab', { name: '楼层' }).click()
  await tid('floor-table').locator('.el-table__row').nth(1).waitFor()
  await tid('floor-add').click()
  await fill('floor-name', '三楼')
  await tid('floor-save').click()
  await toast('已保存')
  await tid('floor-table').getByText('三楼').first().waitFor()
  await tid('floor-delete-1').click()
  await page.locator('.el-message-box .el-button--primary').click()
  await notify('不能删除')
  await tid('floor-delete-3').click()
  await page.locator('.el-message-box .el-button--primary').click()
  await toast('已删除')
  await tid('floor-table').getByText('三楼').waitFor({ state: 'detached' })
  step('楼层：新增 3F、有包房的 1F 不能删、删除空楼层')

  // 4c. 客位：足疗房 V201 加一个客位（3号床）→ 删除
  await page.getByRole('tab', { name: '客位' }).click()
  await tid('seat-table').getByText('2号床').first().waitFor()
  await tid('seat-add-V201').click()
  await toast('已加客位')
  await tid('seat-tag-V201-3').waitFor()
  await tid('seat-tag-V201-3').locator('.el-tag__close').click()
  await page.locator('.el-message-box .el-button--primary').click()
  await toast('已删除')
  await tid('seat-tag-V201-3').waitFor({ state: 'detached' })
  step('客位：加客位、删客位')
  const { accessToken: boss } = await api('POST', '/system/auth/login', {
    tenant,
    body: { username: BOSS, password: BOSS_PWD }
  })
  const store = (await api('GET', '/store/store/my-list', { token: boss, tenant }))[0].id

  // 5. 门店员工：新建账号 + 分配为服务员
  await visit('/moozu-store/staff', 'staff-table')
  await tid('staff-assign-open').click()
  await tid('staff-new-user').click()
  await fill('quick-user-username', 'w' + SUFFIX)
  await fill('quick-user-nickname', '服务员小王')
  await fill('quick-user-password', 'Staff@12345')
  await tid('quick-user-save').click()
  await toast('账号已创建')
  await tid('staff-role').getByText('服务员').click()
  await tid('staff-assign-confirm').click()
  await toast('已分配')
  await tid('staff-table').getByText('服务员小王').first().waitFor()
  step('加员工（服务员）')

  // 6. 配置项：门店层覆盖一个整数配置
  const cfgItems = await api('GET', '/store/config/list', { token: boss, tenant, store })
  const cfg = cfgItems.find((c) => c.type === 'INT' && c.overridableAt.includes('STORE'))
  const newValue = String(Math.min(Number(cfg.max ?? 1000), Number(cfg.effectiveValue) + 1))
  await visit('/moozu-store/config', 'config-table')
  await tid('config-edit-' + cfg.key).click()
  await tid('config-level').getByText('当前门店').click()
  await fill('config-value', newValue)
  await tid('config-save').click()
  await toast('已保存')
  const row = page.locator('[data-testid="config-table"] .el-table__row', { hasText: cfg.key })
  await row.locator('.el-tag', { hasText: '门店' }).waitFor()
  step(`配置项 ${cfg.key} 门店层改为 ${newValue}`)

  // 7. 服务项目
  await visit('/moozu-clock/item', 'item-table')
  await tid('item-add').click()
  await fill('item-code', 'FOOT60')
  await fill('item-name', '足疗60分钟')
  await fill('item-price', '198')
  await tid('item-save').click()
  await toast('已保存')
  await tid('item-table').getByText('足疗60分钟').first().waitFor()
  step('建服务项目')

  // 8. 技师（新建账号、技能、同时分配到本店）
  await visit('/moozu-clock/technician', 'tech-table')
  await tid('tech-add').click()
  await tid('tech-new-user').click()
  await fill('quick-user-username', 't' + SUFFIX)
  await fill('quick-user-nickname', '技师一号')
  await fill('quick-user-password', 'Tech@12345')
  await tid('quick-user-save').click()
  await toast('账号已创建')
  await fill('tech-no', '001')
  await tid('tech-skills').getByText('足疗60分钟').click()
  await tid('tech-save').click()
  await toast('已保存')
  await tid('tech-table').getByText('技师一号').first().waitFor()
  step('建技师（技能、分配到本店）')

  // 9. 看板：签到上班
  await visit('/moozu-clock/board', 'board')
  await choose('board-checkin-select', '001')
  await tid('board-checkin').click()
  await tid('board-tech-001').getByText('空闲排队').first().waitFor({ timeout: 15000 })
  await shot('2-board')
  step('看板看到技师 001 空闲排队')

  // 10. 开台（接口）→ 钟单：派钟（轮钟）→ 上钟 → 下钟
  const spaRoom = (await api('GET', '/store/room/list', { token: boss, tenant, store })).find((r) => r.roomType === 'SPA')
  await api('POST', '/trade/session/open', {
    token: boss,
    tenant,
    store,
    body: { roomId: spaRoom.id, guestCount: 2, idempotencyKey: 'a1' + SUFFIX }
  })
  await page.reload()
  await tid('board').waitFor()
  await page.getByRole('tab', { name: '钟单' }).click()
  await tid('order-table').waitFor({ timeout: 15000 })
  await tid('order-dispatch-open').click()
  await tid('dispatch-confirm').click()
  await toast('已派钟给 001')
  await tid('order-table').getByText('已派钟').first().waitFor()
  await tid('order-table').getByRole('button', { name: '上钟' }).click()
  await toast('已上钟')
  await tid('order-table').getByText('上钟中').first().waitFor()
  await tid('order-table').getByRole('button', { name: '下钟' }).click()
  await toast('已下钟')
  await tid('order-table').getByText('已下钟').first().waitFor()
  await shot('3-orders')
  step('派钟（轮钟）→ 上钟 → 下钟')

  // 10b. 钟单按营业日查询：按营业日（默认门店当前营业日）、状态"已下钟"
  await page.getByRole('tab', { name: '按营业日查询' }).click()
  await tid('oq-table').getByText('已下钟').first().waitFor({ timeout: 15000 })
  await choose('oq-status', '进行中')
  await tid('oq-search').click()
  await tid('oq-table').getByText('暂无数据').first().waitFor({ timeout: 15000 })
  await choose('oq-status', '已下钟')
  await tid('oq-search').click()
  await tid('oq-table').getByText('足疗60分钟').first().waitFor({ timeout: 15000 })
  step('钟单查询：按营业日、按状态')

  // 11. 钟房审计 / 提成
  await visit('/moozu-clock/audit', 'clock-audit-table')
  await tid('clock-audit-table').getByText('提前下钟').first().waitFor({ timeout: 15000 })
  await visit('/moozu-clock/commission', 'commission-table')
  step('钟房审计看到提前下钟；提成页')

  // 12. 会员：开卡 → 详情查看明文（填原因）→ 打标签
  await visit('/moozu-member/member', 'member-table')
  await tid('member-open-btn').click()
  await fill('open-mobile', MOBILE)
  await fill('open-nickname', '冒烟会员')
  await tid('open-confirm').click()
  await toast('开卡成功')
  await tid('view-mobile').click()
  await page.locator('.el-message-box input').fill('冒烟核对身份')
  await page.locator('.el-message-box .el-button--primary').click()
  await tid('detail-mobile').getByText(MOBILE).first().waitFor()
  await fill('detail-tag-input', 'VIP')
  await tid('detail-tag-add').click()
  await page.locator('.el-drawer .el-tag', { hasText: 'VIP' }).waitFor()
  await page.keyboard.press('Escape')
  step('开会员卡、查看明文（写审计）、打标签 VIP')
  // 昵称模糊搜索
  await fill('member-q-nickname', '烟会')
  await tid('member-search').click()
  await tid('member-table').getByText('冒烟会员').first().waitFor({ timeout: 15000 })
  await fill('member-q-nickname', '不存在的昵称')
  await tid('member-search').click()
  await tid('member-table').getByText('暂无数据').first().waitFor({ timeout: 15000 })
  await fill('member-q-nickname', '')
  step('会员按昵称模糊搜索')
  await page.getByRole('tab', { name: '标签' }).click()
  await tid('tag-table').getByText('VIP').first().waitFor()

  // 13. 等级
  await visit('/moozu-member/level', 'level-table')
  await tid('level-add').click()
  await fill('level-code', 'GOLD')
  await fill('level-name', '金卡')
  await fill('level-threshold', '1000')
  await fill('level-discount', 9000)
  await tid('level-save').click()
  await toast('已保存')
  await tid('level-table').getByText('金卡').first().waitFor()
  step('建等级 金卡')

  // 14. 卡种 + 售次卡（现金）
  await visit('/moozu-member/card-type', 'cardtype-table')
  await tid('cardtype-add').click()
  await fill('cardtype-code', 'FOOT10')
  await fill('cardtype-name', '足疗10次卡')
  await choose('cardtype-items-0', '足疗60分钟')
  await page.keyboard.press('Escape')
  await fill('cardtype-price', '1500')
  await tid('cardtype-save').click()
  await toast('已保存')
  await tid('cardtype-table').getByText('足疗10次卡').first().waitFor()
  await visit('/moozu-member/card', 'card-member')
  await pickMember('card-member')
  await tid('card-table').waitFor()
  await tid('card-sell-open').click()
  await tid('sell-confirm').click()
  await toast('售卡成功')
  await tid('card-table').getByText('足疗10次卡').first().waitFor()
  await tid('card-table').getByRole('button', { name: '流水' }).click()
  await tid('card-ledger').getByText('购卡').first().waitFor()
  await page.keyboard.press('Escape')
  step('建卡种、售次卡、看流水')

  // 15. 积分调整
  await visit('/moozu-member/points', 'points-member')
  await pickMember('points-member')
  await tid('points-adjust-open').click()
  await fill('points-delta', 100)
  await fill('points-reason', '冒烟补发')
  await tid('points-adjust-confirm').click()
  await toast('已调整')
  await tid('points-ledger').getByText('手工调整').first().waitFor()
  step('积分调整 +100')

  // 16. 老系统导入：3 行 CSV → 预检 → 确认 → 结果
  const csv = [
    '手机号,姓名,储值余额,积分',
    `137${SUFFIX.length}${String(Date.now()).slice(-7)},老会员甲,100.00,10`,
    `136${SUFFIX.length}${String(Date.now()).slice(-7)},老会员乙,0,20`,
    `135${SUFFIX.length}${String(Date.now()).slice(-7)},老会员丙,50.5,0`
  ].join('\n')
  await visit('/moozu-member/import', 'import-batches')
  await fill('import-text', csv)
  await tid('import-precheck').click()
  await tid('import-report').waitFor({ timeout: 30000 })
  await shot('4-import-report')
  await tid('import-confirm').click()
  await tid('import-result').getByText('导入 3 行').first().waitFor({ timeout: 60000 })
  step('导入 3 行 CSV（预检 → 确认 → 完成）')

  // 17. 优惠券模板
  await visit('/moozu-marketing/coupon', 'coupon-tpl-table')
  await tid('coupon-tpl-add').click()
  await fill('coupon-code', 'BACK20')
  await fill('coupon-name', '回店礼20元')
  await fill('coupon-face', '20')
  await tid('coupon-save').click()
  await toast('已保存')
  await tid('coupon-tpl-table').getByText('回店礼20元').first().waitFor()
  await page.getByRole('tab', { name: '发券 / 领券记录' }).click()
  step('建优惠券模板')

  // 18. 人群：标签 VIP → 预览 → 保存
  await visit('/moozu-marketing/segment', 'segment-name')
  await fill('segment-name', 'VIP 会员')
  await choose('segment-tags', 'VIP')
  await page.keyboard.press('Escape')
  await tid('segment-preview').click()
  await tid('segment-count').waitFor()
  const count = await tid('segment-count').innerText()
  if (Number(count) < 1) throw new Error('人群预览人数为 ' + count)
  await tid('segment-save').click()
  await toast('已保存')
  step('人群预览 ' + count + ' 人并保存')

  // 19. 活动：人群发券（模拟短信）→ 启用 → 立即执行
  await visit('/moozu-marketing/campaign', 'campaign-table')
  await tid('campaign-add').click()
  await fill('campaign-name', 'VIP 回店礼')
  await choose('campaign-segment', 'VIP 会员')
  await choose('campaign-coupon', '回店礼20元')
  await tid('campaign-save').click()
  await toast('已保存')
  const campaignRow = page.locator('[data-testid="campaign-table"] .el-table__row', { hasText: 'VIP 回店礼' })
  await campaignRow.getByRole('button', { name: '启用' }).click()
  await toast('已更新')
  await campaignRow.getByRole('button', { name: '立即执行' }).click()
  await tid('campaign-run-result').waitFor()
  await shot('5-campaign-run')
  await dialogBtn('知道了').click()
  step('跑人群发券活动')

  // 20. 触达记录（模拟通道内容）/ 效果统计
  await visit('/moozu-marketing/touch', 'touch-table')
  await tid('touch-table').getByText('已发送').first().waitFor({ timeout: 15000 })
  await page.getByRole('tab', { name: '模拟通道发件箱' }).click()
  await tid('mock-table').getByText('回店礼20元').first().waitFor({ timeout: 15000 })
  await visit('/moozu-marketing/stats', 'stats-kpis')
  step('触达记录、模拟通道发件箱、效果统计')

  // 20b. 券记录页（全品牌）：活动发的券，按状态"未使用"筛
  await visit('/moozu-marketing/coupon-record', 'cr-table')
  await tid('cr-table').getByText('回店礼20元').first().waitFor({ timeout: 15000 })
  await choose('cr-status', '未使用')
  await tid('cr-search').click()
  await tid('cr-table').getByText('冒烟会员').first().waitFor({ timeout: 15000 })
  await choose('cr-status', '已作废')
  await tid('cr-search').click()
  await tid('cr-table').getByText('暂无数据').first().waitFor({ timeout: 15000 })
  step('券记录页：全品牌券、按状态筛')

  // 21. 手机号查看审计
  await visit('/moozu-member/pii-audit', 'pii-audit-table')
  await tid('pii-audit-table').getByText('冒烟核对身份').first().waitFor({ timeout: 15000 })
  step('手机号查看审计看到本次查看')

  await browser.close()
  if (consoleErrors.length) {
    console.error('控制台错误：\n' + consoleErrors.join('\n'))
    process.exit(1)
  }
  console.log('冒烟通过（控制台无错误），截图在', OUT)
}

main().catch(async (e) => {
  console.error('冒烟失败：', e)
  if (page) {
    console.error('当前页面：', page.url())
    await page.screenshot({ path: path.join(OUT, 'a1-fail.png'), fullPage: true }).catch(() => {})
  }
  process.exit(1)
})
