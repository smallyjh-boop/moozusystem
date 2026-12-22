/**
 * 技师端断网自动切换（H2，技师不用做任何设置）：
 * - 在线时静默获取员工断网凭证（云端签、网关验），定期续签；门店没有网关时返回空，什么都不做；
 * - "我的钟"持续约 10 秒拉不到（或后端返回门店由网关营业）→ 切换：
 *   小程序：直接请求店内网关（微信局域网通信：同网段 IP 可用 http），每个请求用本人 key 签名，key 不发送；
 *   H5（含手表页）：https 页面不能请求店内 http 网关（混合内容），顶层跳到网关自带的员工页，网络恢复后它自动跳回来；
 * - 小程序恢复：网关说已联网且全部同步，再试一次在线接口，通了就切回。
 */
import { getTech, techAuth } from './context'
import { ApiError, newIdempotencyKey, request, type Id } from './request'
import type { ExtensionQr, MyStatus } from './tech'
import { OutageTracker } from '@/utils/outage'
import { signRequest } from '@/utils/staffSign'
import { roundScreen, saveOfflineEntry } from '@/utils/watch'

const K = 'moozu.tech.offlinePass'
const K_JUMP = 'moozu.tech.offlineJumpAt'
const RENEW_MS = 30 * 60_000
const RETRY_MS = 5 * 60_000
/** 跳到网关页后又回来：这段时间内不再自动跳，避免来回跳 */
const REJUMP_AFTER_MS = 120_000
const STORE_LEASE_HELD_BY_GATEWAY = 1_102_000_000

interface OfflinePass {
  pass: string
  key: string
  gatewayUrl: string
  /** 与网关同一外网出口（人在店里）：H5 只有这时才自动跳；手表固定在店里，不看这个 */
  onSite?: boolean
  expiresAtMs: number
  storeId: string
  username: string
}

const LAN = /^https?:\/\/(10\.\d{1,3}|192\.168|172\.(1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}(:\d{1,5})?$/

const tracker = new OutageTracker()
let offline = false
let lastAskAt = 0
let lastAskFor = ''
let skew: number | null = null
let goodPolls = 0

function readPass(): OfflinePass | null {
  const p = uni.getStorageSync(K) as OfflinePass | ''
  const t = getTech()
  if (!p || !t || p.expiresAtMs <= Date.now() || p.storeId !== String(t.storeId) || p.username !== t.username || !LAN.test(p.gatewayUrl)) return null
  return p
}

/** 退出登录 / 换门店 / 登录失效时清掉 */
export function clearOfflinePass() {
  uni.removeStorageSync(K)
  offline = false
  tracker.ok()
  lastAskFor = ''
  saveOfflineEntry('')
}

/** 小程序当前是否经店内网关工作（界面提示用） */
export const isGatewayMode = () => offline

function pageOrigin(): string {
  let o = ''
  // #ifdef H5
  o = location.origin
  // #endif
  return o
}

/** 网关员工页地址：凭证、key、返回地址放 # 片段（不发给服务器），页面读完立即从地址栏去掉 */
function pageUrl(p: OfflinePass, reason: 'net' | 'lease'): string {
  let back = ''
  let watch = false
  // #ifdef H5
  back = location.href
  watch = location.hash.includes('pages-tech/watch')
  // #endif
  const q = [`pass=${encodeURIComponent(p.pass)}`, `key=${encodeURIComponent(p.key)}`, `back=${encodeURIComponent(back)}`, `reason=${reason}`]
  if (watch) q.push('watch=1')
  if (watch && roundScreen()) q.push('round=1')
  return `${p.gatewayUrl}/staff/#${q.join('&')}`
}

/** 静默获取 / 续签；失败不提示 */
async function renew() {
  const t = getTech()
  if (!t?.storeId || !t.accessToken) return
  const who = `${t.username}@${t.storeId}`
  if (who === lastAskFor && Date.now() - lastAskAt < (readPass() ? RENEW_MS : RETRY_MS)) return
  lastAskAt = Date.now()
  lastAskFor = who
  try {
    const r = await request<{ pass: string; key: string; gatewayUrl: string; expiresAtMs: number; onSite?: boolean } | null>(
      '/device/staff-offline-pass/issue', { method: 'POST', body: { returnOrigin: pageOrigin() || undefined }, auth: techAuth(), timeout: 8000 })
    const cur = getTech()
    if (!cur || `${cur.username}@${cur.storeId}` !== who) return
    if (!r) {
      clearOfflinePass()
      lastAskFor = who
      return
    }
    const p: OfflinePass = { pass: r.pass, key: r.key, gatewayUrl: r.gatewayUrl, expiresAtMs: Number(r.expiresAtMs), storeId: String(t.storeId),
      username: t.username || '', onSite: r.onSite === true }
    uni.setStorageSync(K, p)
    // 手表外壳：把入口存进 App，页面整个打不开时由外壳直接打开网关页
    if (LAN.test(p.gatewayUrl)) saveOfflineEntry(pageUrl(p, 'net'))
  } catch {
    lastAskAt = Date.now() - RETRY_MS + 30_000 // 半分钟后再试
  }
}

// ==================== 小程序直连网关 ====================

async function gw<T>(method: 'GET' | 'POST', path: string, body?: object, retried = false): Promise<T> {
  const p = readPass()
  if (!p) throw new ApiError(-1, 'no offline pass')
  if (skew === null) {
    const t0 = Date.now()
    const r = await request<{ nowMs: number }>('/local/staff/time', { baseUrl: p.gatewayUrl, timeout: 8000 })
    skew = r.nowMs - (t0 + Date.now()) / 2
  }
  // 签名对的是实际发出的字节：自己序列化后按字符串发送
  const text = body ? JSON.stringify(body) : ''
  const ts = String(Math.round(Date.now() + skew))
  const nonce = newIdempotencyKey('n')
  try {
    return await request<T>(path, {
      method,
      body: body ? text : undefined,
      baseUrl: p.gatewayUrl,
      timeout: 10000,
      errorBody: true,
      auth: { headers: { 'X-Staff-Pass': p.pass, 'X-Staff-Ts': ts, 'X-Staff-Nonce': nonce, 'X-Staff-Sign': signRequest(p.key, method, path, ts, nonce, text) } }
    })
  } catch (e) {
    if (e instanceof ApiError && e.code === 4011 && !retried) {
      skew = null
      return gw(method, path, body, true)
    }
    throw e
  }
}

const post = <T>(path: string, body: object) => gw<T>('POST', path, { idempotencyKey: newIdempotencyKey('st'), ...body })

export const gwWorkStatus = (workStatus: string) => post('/local/staff/clock/work', { workStatus })
export const gwStart = (orderId: Id) => post('/local/staff/clock/start', { orderId: String(orderId) })
export const gwFinish = (orderId: Id) => post('/local/staff/clock/finish', { orderId: String(orderId) })

export async function gwExtensionQr(orderId: Id, units: number): Promise<ExtensionQr> {
  const r = await post<{ applied: boolean; confirmUrl?: string; extension: { expiresAtUtc: number; requestedAtUtc: number } }>(
    '/local/staff/clock/extend', { orderId: String(orderId), units })
  return { applied: r.applied, url: r.confirmUrl, ttl: Math.max(1, Math.round((r.extension.expiresAtUtc - r.extension.requestedAtUtc) / 60000)) }
}

// ==================== 切换 ====================

const isOutage = (e: unknown) => e instanceof ApiError && (e.code === -1 || (e.code >= 502 && e.code <= 504))
const isLease = (e: unknown) => e instanceof ApiError && e.code === STORE_LEASE_HELD_BY_GATEWAY

/** 进入断网工作方式；返回 true = 小程序已切到网关（调用方改走网关），H5 则已开始跳转 */
function enter(reason: 'net' | 'lease'): boolean {
  const p = readPass()
  if (!p) return false
  let gateway = true
  // #ifdef H5
  gateway = false
  const last = Number(uni.getStorageSync(K_JUMP) || 0)
  if (Date.now() - last > REJUMP_AFTER_MS && (p.onSite || location.hash.includes('pages-tech/watch'))) {
    uni.setStorageSync(K_JUMP, Date.now())
    location.assign(pageUrl(p, reason))
  }
  // #endif
  offline = gateway
  goodPolls = 0
  return gateway
}

/** "我的钟"：在线优先；断网时小程序改从网关取，网关恢复联网并同步完后自动切回 */
export async function pollMyStatus(online: () => Promise<MyStatus>): Promise<MyStatus> {
  if (offline && readPass()) {
    const s = await gw<{ online: boolean; pending: number; my?: MyStatus }>('GET', '/local/staff/state').catch((e) => {
      offline = false // 网关也连不上（离开店内 Wi-Fi 等）：退回在线方式，由在线结果决定显示
      throw e
    })
    goodPolls = s.online && s.pending === 0 ? goodPolls + 1 : 0
    if (goodPolls >= 2) {
      try {
        const r = await online()
        offline = false
        tracker.ok()
        return r
      } catch (e) {
        if (!isOutage(e)) throw e
        goodPolls = 0
      }
    }
    if (s.my) return s.my
  }
  try {
    const r = await online()
    tracker.ok()
    renew()
    return r
  } catch (e) {
    if (isOutage(e)) {
      if (tracker.fail(Date.now()) && enter('net')) return pollMyStatus(online)
    } else tracker.ok()
    throw e
  }
}

/**
 * 写操作（上钟 / 下钟 / 加钟 / 上下班）：已切到网关就走网关；在线被告知"门店由网关营业"时立即切换并改走网关。
 * 在线请求网络失败时不自动改走网关重做（可能其实已成功），由"我的钟"轮询决定是否切换
 */
export async function techAction<T>(online: () => Promise<T>, viaGateway: () => Promise<T>): Promise<T> {
  if (offline && readPass()) return viaGateway()
  try {
    return await online()
  } catch (e) {
    if (isLease(e) && enter('lease')) return viaGateway()
    if (isOutage(e)) tracker.fail(Date.now())
    throw e
  }
}
