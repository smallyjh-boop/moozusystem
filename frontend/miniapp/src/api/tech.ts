/**
 * 技师端接口层：芋道账号登录 + 钟房 /clock/tech/*（门店级，需 store-id；登录用户须有技师档案）。
 */
import { getTech, setTech, techAuth } from './context'
import { newIdempotencyKey, request, type Id } from './request'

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

export function logout() {
  const t = getTech()
  if (t) {
    request('/system/auth/logout', { method: 'POST', auth: { tenantId: t.tenantId, token: t.accessToken } }).catch(
      () => undefined
    )
  }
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
  return request<StoreBrief[]>('/store/store/my-list', { auth: techAuth(false) })
}

export function chooseStore(store: StoreBrief) {
  const t = getTech()
  if (!t) return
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

export const myStatus = () => request<MyStatus>('/clock/tech/my', { auth: techAuth() })

export const myPerformance = () =>
  request<{ today: Performance; month: Performance }>('/clock/tech/performance', { auth: techAuth() })

/** IDLE 上班 / 休息回来；RESTING 休息；OFF 下班 */
export const setWorkStatus = (workStatus: 'IDLE' | 'RESTING' | 'OFF') =>
  request('/clock/tech/work-status', { method: 'POST', body: { workStatus }, auth: techAuth() })

export const reportStart = (orderId: Id) =>
  request('/clock/tech/report-start', { method: 'POST', query: { orderId }, auth: techAuth() })

export const reportFinish = (orderId: Id) =>
  request('/clock/tech/report-finish', { method: 'POST', query: { orderId }, auth: techAuth() })

export interface ExtensionRequest {
  extension: { id: Id; orderId: Id; units: number; status: string; expiresAtUtc?: number }
  /** 一次性确认令牌，只在首次发起时返回 */
  token?: string | null
  /** 品牌关闭了顾客确认时发起即生效 */
  applied: boolean
}

export const requestExtension = (orderId: Id, units: number, idempotencyKey = newIdempotencyKey('ext')) =>
  request<ExtensionRequest>('/clock/tech/request-extension', {
    method: 'POST',
    body: { orderId, units, idempotencyKey },
    auth: techAuth()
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
  request<ExtensionScene>('/app/scene/clock-extension', { method: 'POST', body: { extToken }, auth: techAuth() })
