/**
 * 顾客端接口层。
 *
 * 现状：后端还没有顾客（扫码会话）令牌和 /app-api 接口。开发 / 冒烟时打开 VITE_CUSTOMER_STAFF_BRIDGE，
 * 扫码 URL 带员工令牌 st=...，代顾客调用员工接口（TODO 顾客令牌上线后全部换成 /app-api/customer/*，见文件末尾清单）。
 * 桥接关闭时（生产构建）：已上线的免登录接口照常调用（确认加钟），其余走本地演示数据。
 *
 * 各业务归属：点单 / 呼叫 / 存酒 = 并行任务 L；支付 = M；次卡 / 积分 / 券 = N。这些先用 ./mock 模拟。
 */
import { bridgeEnabled, customerAuth, getCustomer } from './context'
import { mockDelay, newIdempotencyKey, request, type Id } from './request'
import * as mock from './mock/customer'

// ==================== 包房 ====================

export interface RoomInfo {
  roomId: Id
  roomNo: string
  roomName: string
  floorId: Id
  floorNo?: number
  floorName?: string
  baseStatus: string
  sessionId?: Id
  billId?: Id
  openMinutes?: number
  currency?: string
  /** 是否演示数据 */
  demo?: boolean
}

interface RoomStatusResp {
  rooms: Array<RoomInfo & { roomId: Id }>
}

/** 扫码进入包房：解析包房、当前会话。TODO 后端 POST /app-api/customer/room/enter（包房码 → 顾客会话令牌 + 包房信息） */
export async function enterRoom(): Promise<RoomInfo> {
  const c = getCustomer()
  if (!c) throw new Error('no customer context')
  if (!bridgeEnabled() || !c.staffToken) return mockDelay(mock.demoRoom(c.roomId))
  const resp = await request<RoomStatusResp>('/store/room-status/list', { auth: customerAuth() })
  const room = resp.rooms.find((r) => String(r.roomId) === String(c.roomId))
  if (!room) throw new Error('room not found')
  return room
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

/** 顾客版已发布地图（只含公共元素、不含任何包房状态）。TODO /app-api/customer/floor-map/published */
export async function getCustomerFloorMap(floorId: Id): Promise<CustomerFloorMap | null> {
  if (!bridgeEnabled() || !getCustomer()?.staffToken) return mockDelay(mock.demoFloorMap())
  return request<CustomerFloorMap | null>('/store/floor-map/published', {
    query: { floorId, audience: 'CUSTOMER' },
    auth: customerAuth()
  })
}

/** 门店所有楼层的顾客版地图（自助找房跨楼层） */
export async function listCustomerFloorMaps(): Promise<CustomerFloorMap[]> {
  if (!bridgeEnabled() || !getCustomer()?.staffToken) return mockDelay([mock.demoFloorMap()])
  return request<CustomerFloorMap[]>('/store/floor-map/published-list', {
    query: { audience: 'CUSTOMER' },
    auth: customerAuth()
  })
}

/** 定位码解析（走廊二维码 → 所在楼层顾客版地图 + 位置朝向）。TODO /app-api/customer/floor-map/locator/resolve */
export async function resolveLocator(code: string): Promise<{ locator: MapLocator & { floorId: Id }; map: CustomerFloorMap }> {
  if (!bridgeEnabled() || !getCustomer()?.staffToken) return mockDelay(mock.demoLocator(code))
  return request('/store/floor-map/locator/resolve', { query: { code }, auth: customerAuth() })
}

// ==================== 点歌（统一点歌层 /karaoke/*） ====================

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

// TODO 顾客令牌：点歌层目前只有员工接口（karaoke:queue:*）。顾客版需要 /app-api/karaoke/*（按扫码会话鉴权、只能操作本包房会话）

export function karaokeCapabilities(roomId: Id) {
  return request<RoomCapabilities>('/karaoke/room/capabilities', { query: { roomId }, auth: customerAuth() })
}

export function searchSongs(sessionId: Id, keyword: string, pageNo = 1, pageSize = 20) {
  return request<{ total: number; list: SongInfo[] }>('/karaoke/song/search', {
    query: { sessionId, keyword, pageNo, pageSize },
    auth: customerAuth()
  })
}

export function getQueue(sessionId: Id) {
  return request<QueueView>('/karaoke/queue/get', { query: { sessionId }, auth: customerAuth() })
}

export function addSong(sessionId: Id, songId: string) {
  return request('/karaoke/queue/add', {
    method: 'POST',
    body: { sessionId, songId, idempotencyKey: newIdempotencyKey('song') },
    auth: customerAuth()
  })
}

export function topSong(sessionId: Id, entryId: string) {
  return request('/karaoke/queue/top', {
    method: 'POST',
    body: { sessionId, entryId, idempotencyKey: newIdempotencyKey('top') },
    auth: customerAuth()
  })
}

export function removeSong(sessionId: Id, entryId: string) {
  return request('/karaoke/queue/remove', {
    method: 'POST',
    body: { sessionId, entryId, idempotencyKey: newIdempotencyKey('rm') },
    auth: customerAuth()
  })
}

export function playbackControl(sessionId: Id, action: PlaybackAction) {
  return request('/karaoke/queue/control', {
    method: 'POST',
    body: { sessionId, action, idempotencyKey: newIdempotencyKey('ctl') },
    auth: customerAuth()
  })
}

// ==================== 点单 / 呼叫 / 存酒（并行任务 L，先模拟） ====================

export type { MenuItem, WineDeposit, ServiceOrder } from './mock/customer'

/** TODO L：GET /app-api/service/menu/list（门店商品、分类、售罄） */
export const listMenu = () => mockDelay(mock.menu)
/** TODO L：POST /app-api/service/order/create { sessionId, lines[{ productId, qty }], remark, idempotencyKey } → 进账单 */
export const placeOrder = (lines: Array<{ productId: string; qty: number }>, remark?: string) =>
  mockDelay(mock.placeOrder(lines, remark, newIdempotencyKey('ord')))
/** TODO L：GET /app-api/service/order/list?sessionId= */
export const listMyOrders = () => mockDelay(mock.orders)
/** TODO L：POST /app-api/service/call { sessionId, type: WAITER|TECH|CLEAN|BILL, idempotencyKey } → 房态叠加"呼叫" */
export const callService = (type: string) => mockDelay(mock.call(type))
/** TODO L：GET /app-api/service/wine/list（会员名下存酒，按门店） */
export const listWine = () => mockDelay(mock.wines)
/** TODO L：POST /app-api/service/wine/retrieve { depositId, qty, sessionId, idempotencyKey }（店员确认后出库） */
export const retrieveWine = (depositId: string, qty: number) => mockDelay(mock.retrieveWine(depositId, qty))

// ==================== 加钟确认（钟房，已上线的免登录接口） ====================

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

/**
 * 顾客确认加钟：POST /admin-api/clock/customer/extension/confirm，@PermitAll，带 tenant-id 头 + 一次性令牌。
 * 令牌一次有效（重复确认幂等返回同一结果），超时作废。
 * TODO 后端补一个"凭令牌预览"接口（项目、加几个钟、金额、技师工号、剩余有效期），确认前展示给顾客。
 */
export function confirmExtension(tenantId: Id, token: string) {
  return request<ConfirmResult>('/clock/customer/extension/confirm', {
    method: 'POST',
    body: { token },
    auth: { tenantId }
  })
}

// ==================== 会员中心 ====================

export interface MemberProfile {
  id: Id
  nickname?: string
  mobileMasked?: string
  levelName?: string
  levelCode?: string
  visitCount?: number
  totalSpent?: number
  currency?: string
  demo?: boolean
}

export interface MemberAssets {
  storedValue: number
  points: number
  currency: string
  timesCards: Array<{ id: string; name: string; remaining: number; total: number; expireDate: string }>
  coupons: Array<{ id: string; name: string; desc: string; expireDate: string }>
}

/**
 * 会员档案：会话绑定了会员时调用已有接口 /member/get（脱敏）；否则演示数据。
 * TODO 顾客侧需要 /app-api/member/me（微信登录 → 全局账号 → 本品牌档案，服务方法已预留）
 */
export async function getMemberProfile(memberId?: Id): Promise<MemberProfile> {
  if (memberId && bridgeEnabled() && getCustomer()?.staffToken) {
    const m = await request<Record<string, unknown>>('/member/get', { query: { id: memberId }, auth: customerAuth() })
    return {
      id: memberId,
      nickname: m.nickname as string,
      mobileMasked: m.mobileMasked as string,
      levelName: m.levelName as string,
      levelCode: m.levelCode as string,
      visitCount: m.visitCount as number,
      totalSpent: m.totalSpend as number,
      currency: m.spendCurrency as string
    }
  }
  return mockDelay(mock.member)
}

/** TODO N：GET /app-api/member/assets（储值余额 = 交易 /trade/sv/account；次卡、积分、券 = N） */
export const getMemberAssets = () => mockDelay(mock.assets)

// ==================== 账单与支付 ====================

export interface BillItem {
  id: Id
  itemType: string
  name: string
  quantity: number
  unitPrice: number
  amount: number
  voided?: boolean
  reversalOf?: Id | null
}

export interface BillView {
  sessionId: Id
  billId: Id
  status: string
  currency: string
  items: BillItem[]
  totalAmount: number
  paidAmount: number
  memberId?: Id | null
  demo?: boolean
}

/** 账单查看：桥接时读 /trade/session/get（只追加明细 + 冲销）；TODO /app-api/trade/bill/my（顾客只读、隐藏成本字段） */
export async function getBill(sessionId?: Id): Promise<BillView> {
  if (!sessionId || !bridgeEnabled() || !getCustomer()?.staffToken) return mockDelay(mock.bill)
  const r = await request<{
    session: { memberId?: Id | null }
    bill: { id: Id; status: string; currency: string; amountDue?: number | null; paidAmount?: number | null }
    items: Array<Record<string, unknown>>
  }>('/trade/session/get', { query: { id: sessionId }, auth: customerAuth() })
  const items: BillItem[] = (r.items || []).map((x) => ({
    id: x.id as Id,
    itemType: x.itemType as string,
    name: x.name as string,
    quantity: (x.quantity as number) ?? 1,
    unitPrice: (x.unitPrice as number) ?? 0,
    amount: (x.amount as number) ?? 0,
    reversalOf: (x.reversesItemId as Id) ?? null
  }))
  const total = items.reduce((s, x) => s + (x.amount || 0), 0)
  return {
    sessionId,
    billId: r.bill.id,
    status: r.bill.status,
    currency: r.bill.currency || 'CNY',
    items,
    // 未开始结账时 amountDue 为空：按明细合计（房费在结账时由规则引擎生成）
    totalAmount: r.bill.amountDue ?? total,
    paidAmount: r.bill.paidAmount ?? 0,
    memberId: r.session?.memberId ?? null
  }
}

/**
 * TODO M：POST /app-api/pay/order/create { billId, channel: WXPAY_MINI|ALIPAY_H5|..., amount, idempotencyKey }
 * → 返回调起参数；回调后账单结清。当前模拟：直接返回成功。
 */
export const payBill = (billId: Id, amount: number, channel: string) =>
  mockDelay(mock.pay(billId, amount, channel, newIdempotencyKey('pay')), 400)
