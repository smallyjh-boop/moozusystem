/**
 * 顾客端接口层（/app-api，后端 moozu-module-app）。
 *
 * 鉴权：扫码 → 小程序码 scene（≤32 字符，里面带租户）→ /customer/room/enter 换顾客会话令牌（room-token 头），
 * 只能操作本包房当前会话，结账 / 取消 / 并房后失效；会话编号一律由后端从令牌取，不由前端传。
 * 微信登录（member-token 头）见 ./wx.ts。
 *
 * 仍为本地模拟（等并行任务合入后接）：点单 / 呼叫 / 存酒（L）、次卡 / 积分 / 券（N），见 ./mock。
 */
import { getCustomer, getMember, memberAuth, roomAuth, setCustomer } from './context'
import { mockDelay, newIdempotencyKey, request, sceneTenant, type Id } from './request'
import * as mock from './mock/customer'
import type { PayParams } from './wx'

// ==================== 扫码 / 进包房 ====================

export interface RoomInfo {
  storeId: Id
  storeName?: string
  currency?: string
  timezone?: string
  roomId: Id
  roomNo: string
  roomName: string
  floorId: Id
  floorNo?: number
  floorName?: string
  sessionId: Id
  openMinutes?: number
  member: boolean
}

export interface ExtensionPreview {
  extensionId: Id
  orderId: Id
  roomId: Id
  itemName: string
  techNo?: string
  units: number
  minutes: number
  amount: number
  currency: string
  status: string
  expiresAtUtc?: number
  plannedEndAtUtc?: number
}

export interface SceneResult {
  sceneType: 'ROOM' | 'CLOCK_EXT'
  extToken?: string
  extension?: ExtensionPreview
}

/** 解析扫到的 scene（租户取自 scene 本身） */
export function resolveScene(scene: string) {
  const tenantId = sceneTenant(scene)
  if (!tenantId) return Promise.reject(new Error('invalid scene'))
  return request<SceneResult>('/customer/scene/resolve', { query: { scene }, auth: { tenantId }, api: 'app' })
}

/** 扫包房码进入：换顾客会话令牌（已登录时带 member-token，关联会员） */
export async function enterRoom(scene: string, locator?: string): Promise<RoomInfo> {
  const tenantId = sceneTenant(scene)
  if (!tenantId) throw new Error('invalid scene')
  const r = await request<{ roomToken: string; expiresAtUtc: number; room: RoomInfo }>('/customer/room/enter', {
    method: 'POST',
    body: { scene },
    auth: memberAuth(tenantId),
    api: 'app'
  })
  setCustomer({ tenantId, roomToken: r.roomToken, roomExpiresAt: r.expiresAtUtc, locator })
  return r.room
}

export function roomInfo() {
  return request<RoomInfo>('/customer/room/info', { auth: roomAuth(), api: 'app' })
}

export function hasRoomToken(): boolean {
  return !!getCustomer()?.roomToken
}

// ==================== 楼层地图（顾客版） ====================

export interface MapElement {
  id: string
  type: string
  shape?: string
  x: number
  y: number
  width?: number
  height?: number
  rotation?: number
  label?: string
  roomId?: string
  roomNo?: string
  roomName?: string
  guide?: string
}

export interface MapLocator {
  code: string
  name?: string
  x: number
  y: number
  headingDeg?: number
}

export interface CustomerFloorMap {
  audience: string
  floorId: string
  floorNo?: number
  floorName?: string
  version?: number
  canvas: { width: number; height: number; backgroundUrl?: string }
  elements: MapElement[]
  locators: MapLocator[]
}

export function listCustomerFloorMaps() {
  return request<CustomerFloorMap[]>('/customer/floor-map/list', { auth: roomAuth(), api: 'app' })
}

export function resolveLocator(code: string) {
  return request<MapLocator & { floorId: Id; map: CustomerFloorMap }>('/customer/floor-map/locator/resolve', {
    query: { code },
    auth: roomAuth(),
    api: 'app'
  })
}

// ==================== 点歌（/app-api/karaoke/*） ====================

export interface RoomCapabilities {
  roomId: Id
  mode: string
  providerCode: string
  providerName: string
  capabilities: string[]
}

export interface SongInfo {
  provider: string
  songId: string
  title: string
  artist: string
  language: string
  hot: number
  durationSec: number
}

export interface QueueEntry {
  entryId: string
  songId: string
  title: string
  artist: string
}

export interface QueueView {
  sessionId: Id
  seq: number
  version: number
  pendingCount: number
  unchanged: boolean
  state: { nowPlaying: QueueEntry | null; items: QueueEntry[]; paused: boolean; vocal: string; pitch: number } | null
}

export type PlaybackAction =
  | 'PLAY'
  | 'PAUSE'
  | 'NEXT'
  | 'REPLAY'
  | 'VOCAL_ORIGINAL'
  | 'VOCAL_ACCOMPANIMENT'
  | 'PITCH_UP'
  | 'PITCH_DOWN'

const k = (p: string) => newIdempotencyKey(p).slice(0, 40)

export const karaokeCapabilities = () =>
  request<RoomCapabilities>('/karaoke/capabilities', { auth: roomAuth(), api: 'app' })

export const searchSongs = (keyword: string, pageNo = 1, pageSize = 20) =>
  request<{ total: number; list: SongInfo[] }>('/karaoke/song/search', {
    query: { keyword, pageNo, pageSize },
    auth: roomAuth(),
    api: 'app'
  })

export const getQueue = () => request<QueueView>('/karaoke/queue/get', { auth: roomAuth(), api: 'app' })

export const addSong = (songId: string) =>
  request('/karaoke/queue/add', { method: 'POST', body: { songId, idempotencyKey: k('song') }, auth: roomAuth(), api: 'app' })

export const topSong = (entryId: string) =>
  request('/karaoke/queue/top', { method: 'POST', body: { entryId, idempotencyKey: k('top') }, auth: roomAuth(), api: 'app' })

export const removeSong = (entryId: string) =>
  request('/karaoke/queue/remove', { method: 'POST', body: { entryId, idempotencyKey: k('rm') }, auth: roomAuth(), api: 'app' })

export const playbackControl = (action: PlaybackAction) =>
  request('/karaoke/queue/control', { method: 'POST', body: { action, idempotencyKey: k('ctl') }, auth: roomAuth(), api: 'app' })

// ==================== 点单 / 呼叫 / 存酒（并行任务 L，先模拟） ====================

export type { MenuItem, WineDeposit, ServiceOrder } from './mock/customer'

/** TODO L：GET /app-api/service/menu/list（门店商品、分类、售罄） */
export const listMenu = () => mockDelay(mock.menu)
/** TODO L：POST /app-api/service/order/create { lines[{ productId, qty }], remark, idempotencyKey }（会话取自 room-token）→ 进账单 */
export const placeOrder = (lines: Array<{ productId: string; qty: number }>, remark?: string) =>
  mockDelay(mock.placeOrder(lines, remark, newIdempotencyKey('ord')))
/** TODO L：GET /app-api/service/order/list */
export const listMyOrders = () => mockDelay(mock.orders)
/** TODO L：POST /app-api/service/call { type: WAITER|TECH|CLEAN|BILL, idempotencyKey } → 房态叠加"呼叫" */
export const callService = (type: string) => mockDelay(mock.call(type))
/** TODO L：GET /app-api/service/wine/list（会员名下存酒，按门店；需 member-token） */
export const listWine = () => mockDelay(mock.wines)
/** TODO L：POST /app-api/service/wine/retrieve { depositId, qty, idempotencyKey }（店员确认后出库） */
export const retrieveWine = (depositId: string, qty: number) => mockDelay(mock.retrieveWine(depositId, qty))

// ==================== 加钟确认（钟房，免登录，凭一次性令牌） ====================

export interface ConfirmResult {
  extensionId: Id
  orderId: Id
  itemName: string
  units: number
  minutes: number
  amount: number
  status: string
  plannedEndAtUtc: number | null
}

export function previewExtension(tenantId: Id, extToken: string) {
  return request<ExtensionPreview>('/customer/clock/extension/preview', {
    method: 'POST',
    body: { extToken },
    auth: { tenantId },
    api: 'app'
  })
}

export function confirmExtension(tenantId: Id, extToken: string) {
  return request<ConfirmResult>('/customer/clock/extension/confirm', {
    method: 'POST',
    body: { extToken },
    auth: { tenantId },
    api: 'app'
  })
}

// ==================== 会员资产（N 在做，先模拟） ====================

export interface MemberAssets {
  storedValue: number
  points: number
  currency: string
  timesCards: Array<{ id: string; name: string; remaining: number; total: number; expireDate: string }>
  coupons: Array<{ id: string; name: string; desc: string; expireDate: string }>
}

/** TODO N：GET /app-api/member/assets（储值余额 = 交易储值账户；次卡、积分、券 = N） */
export const getMemberAssets = () => mockDelay(mock.assets)

export function isLoggedIn(): boolean {
  return !!getMember()
}

// ==================== 账单与支付 ====================

export interface BillItem {
  id: Id
  itemType: string
  name: string
  quantity: number
  unitPrice: number
  amount: number
  reversesItemId?: Id | null
}

export interface MyBill {
  sessionId: Id
  billId: Id
  status: string
  currency: string
  amountDue: number | null
  itemsTotal: number
  paidAmount: number
  memberBound: boolean
  items: BillItem[]
  paymentCount: number
}

export const myBill = () => request<MyBill>('/trade/bill/my', { auth: roomAuth(), api: 'app' })

export interface PrepayResult {
  outTradeNo: string
  amount: number
  currency: string
  params: PayParams
}

export interface PayOrder {
  outTradeNo: string
  amount: number
  currency: string
  status: 'CREATED' | 'PAID' | 'CLOSED'
  applied: boolean
  applyError?: string | null
}

/** 下单（金额由后端按应收 − 已付计算）；同一次付款重试复用同一幂等键 */
export const prepay = (idempotencyKey: string) =>
  request<PrepayResult>('/wx-pay/prepay', { method: 'POST', body: { idempotencyKey }, auth: roomAuth(), api: 'app' })

export const payOrder = (outTradeNo: string) =>
  request<PayOrder>('/wx-pay/order', { query: { outTradeNo }, auth: roomAuth(), api: 'app' })

/** 模拟支付成功（仅后端开了 moozu.debug.app-pay-enabled 且支付通道为 MOCK 时可用） */
export const mockPayNotify = (outTradeNo: string) =>
  request<PayOrder>('/wx-pay/mock/notify', { method: 'POST', body: { outTradeNo }, auth: roomAuth(), api: 'app' })
