/**
 * 技师端接口层：芋道账号登录 + 钟房 /clock/tech/*（门店级，需 store-id；登录用户须有技师档案）。
 */
import { getTech, setTech, techAuth } from './context'
import { ApiError, newIdempotencyKey, request, type Id, type RequestOptions } from './request'
import { clearOfflinePass, gwExtensionQr, gwFinish, gwStart, gwWorkStatus, pollMyStatus, techAction } from './staffOffline'

export async function login(tenantName: string, username: string, password: string) {
  const tenantId = await request<Id | null>('/system/tenant/get-id-by-name', { query: { name: tenantName } })
  if (tenantId === null || tenantId === undefined) throw new Error('tenant')
  const r = await request<{ accessToken: string; refreshToken: string; userId: Id }>('/system/auth/login', {
    method: 'POST',
    body: { username, password },
    auth: { tenantId }
  })
  setTech({ tenantId, accessToken: r.accessToken, refreshToken: r.refreshToken, username })
  return r
}

// ==================== 令牌续期 ====================
// 芋道访问令牌默认 30 分钟、刷新令牌 30 天（system_oauth2_client.default）。技师端（尤其手表常驻）在访问令牌过期
// （接口返回 code 401）时用刷新令牌换新令牌并重试一次；刷新令牌也过期了才需要重新登录。
// 芋道刷新会作废同一刷新令牌下的旧访问令牌，所以并发的 401 共用同一次刷新（single-flight）。
let refreshing: Promise<boolean> | null = null

export function refreshTechToken(): Promise<boolean> {
  const t = getTech()
  if (!t || !t.refreshToken) return Promise.resolve(false)
  if (!refreshing) {
    refreshing = request<{ accessToken: string; refreshToken?: string }>('/system/auth/refresh-token', {
      method: 'POST',
      query: { refreshToken: t.refreshToken },
      auth: { tenantId: t.tenantId }
    })
      .then((r) => {
        const cur = getTech()
        if (cur) setTech({ ...cur, accessToken: r.accessToken, refreshToken: r.refreshToken || cur.refreshToken })
        return true
      })
      .catch(() => false)
      .finally(() => {
        refreshing = null
      })
  }
  return refreshing
}

/** 技师端请求：带技师令牌（默认带门店）；令牌过期自动续期后重试一次 */
export async function techRequest<T>(url: string, opts: Omit<RequestOptions, 'auth'> = {}, withStore = true): Promise<T> {
  const sentToken = getTech()?.accessToken
  try {
    return await request<T>(url, { ...opts, auth: techAuth(withStore) })
  } catch (e) {
    if (!(e instanceof ApiError) || e.code !== 401) throw e
    // 另一个请求已经续过期（令牌变了）就直接重试，否则先续期
    const renewed = getTech()?.accessToken !== sentToken || (await refreshTechToken())
    if (!renewed) throw e
    return request<T>(url, { ...opts, auth: techAuth(withStore) })
  }
}

export function logout() {
  const t = getTech()
  if (t) {
    request('/system/auth/logout', { method: 'POST', auth: { tenantId: t.tenantId, token: t.accessToken } }).catch(
      () => undefined
    )
  }
  clearOfflinePass()
  setTech(null)
}

export interface StoreBrief {
  id: Id
  name: string
  code: string
  currency?: string
  timezone?: string
}

/** 我可访问的门店（技师在多家店兼职时选择） */
export function myStores() {
  return techRequest<StoreBrief[]>('/store/store/my-list', {}, false)
}

export function chooseStore(store: StoreBrief) {
  const t = getTech()
  if (!t) return
  clearOfflinePass()
  setTech({ ...t, storeId: store.id, storeName: store.name })
}

export interface CurrentClock {
  orderId: Id
  sessionId: Id
  roomId: Id
  roomNo?: string
  roomName?: string
  seatId?: Id
  itemName: string
  status: string // DISPATCHED / IN_SERVICE / ...
  dispatchType: string
  extensionUnits: number
  dispatchedAtUtc?: number
  startedAtUtc?: number
  plannedEndAtUtc?: number
  remainingSeconds?: number
  pendingExtension: boolean
}

export interface MyStatus {
  technicianId: Id
  techNo: string
  workStatus: 'IDLE' | 'BUSY' | 'RESTING' | 'OFF'
  queuePosition?: number | null
  idleCount: number
  currentClock?: CurrentClock | null
}

export interface Performance {
  from: string
  to: string
  clocks: number
  requestedClocks: number
  itemAmount: number
  commission: number
  currency: string
}

/** 我的钟（断网时自动改走店内网关，见 staffOffline.ts） */
export const myStatus = () => pollMyStatus(() => techRequest<MyStatus>('/clock/tech/my', { timeout: 8000 }))

export const myPerformance = () =>
  techRequest<{ today: Performance; month: Performance }>('/clock/tech/performance')

/** IDLE 上班 / 休息回来；RESTING 休息；OFF 下班 */
export const setWorkStatus = (workStatus: 'IDLE' | 'RESTING' | 'OFF') =>
  techAction<unknown>(() => techRequest('/clock/tech/work-status', { method: 'POST', body: { workStatus } }), () => gwWorkStatus(workStatus))

export const reportStart = (orderId: Id) =>
  techAction<unknown>(() => techRequest('/clock/tech/report-start', { method: 'POST', query: { orderId } }), () => gwStart(orderId))

export const reportFinish = (orderId: Id) =>
  techAction<unknown>(() => techRequest('/clock/tech/report-finish', { method: 'POST', query: { orderId } }), () => gwFinish(orderId))

export interface ExtensionRequest {
  extension: { id: Id; orderId: Id; units: number; status: string; expiresAtUtc?: number }
  /** 一次性确认令牌，只在首次发起时返回 */
  token?: string | null
  /** 品牌关闭了顾客确认时发起即生效 */
  applied: boolean
}

export const requestExtension = (orderId: Id, units: number, idempotencyKey = newIdempotencyKey('ext')) =>
  techRequest<ExtensionRequest>('/clock/tech/request-extension', {
    method: 'POST',
    body: { orderId, units, idempotencyKey }
  })

export interface ExtensionScene {
  sceneType: string
  /** 小程序码 scene（≤32 字符）：小程序码打开入口页 ?scene=...；H5 用 h5Url */
  scene: string
  h5Url?: string | null
  /** 小程序码 PNG（base64；后端模拟实现为占位图） */
  wxacodeBase64?: string
  expiresAtUtc?: number
}

/** 用加钟一次性令牌换确认码（后端同时给本包房授权过的顾客发"加钟待确认"订阅消息） */
export const extensionScene = (extToken: string) =>
  techRequest<ExtensionScene>('/app/scene/clock-extension', { method: 'POST', body: { extToken } })

export interface ExtensionQr {
  /** 品牌关闭了顾客确认：发起即生效，不出码 */
  applied: boolean
  /** H5 确认页链接（二维码内容） */
  url?: string
  /** 有效分钟数 */
  ttl?: number
  /** 小程序码图片 data URL（小程序里显示） */
  wxacode?: string
}

/** H5 确认页链接（后端配置了 moozu.app.h5-entry-url 时用后端给的，否则按当前页面地址拼） */
function extensionH5Url(scene: string, fromBackend?: string | null) {
  if (fromBackend) return fromBackend
  let base = ''
  // #ifdef H5
  base = location.origin + location.pathname + '#/pages/index/index'
  // #endif
  return `${base}?scene=${encodeURIComponent(scene)}`
}

/**
 * 发起加钟并换确认码：拿一次性令牌 → 换加钟确认码（小程序码 scene ≤ 32 字符；后端同时给本包房授权过的顾客发"加钟待确认"订阅消息）。
 * 小程序里显示后端生成的小程序码图片；H5 显示确认页链接的二维码。
 */
export const requestExtensionQr = (orderId: Id, units: number): Promise<ExtensionQr> =>
  techAction(() => onlineExtensionQr(orderId, units), () => gwExtensionQr(orderId, units))

async function onlineExtensionQr(orderId: Id, units: number): Promise<ExtensionQr> {
  const r = await requestExtension(orderId, units)
  if (r.applied || !r.token) return { applied: r.applied }
  const s = await extensionScene(r.token)
  const ttl = s.expiresAtUtc ? Math.max(1, Math.round((s.expiresAtUtc - Date.now()) / 60000)) : 10
  return {
    applied: false,
    url: extensionH5Url(s.scene, s.h5Url),
    ttl,
    wxacode: s.wxacodeBase64 ? 'data:image/png;base64,' + s.wxacodeBase64 : undefined
  }
}
