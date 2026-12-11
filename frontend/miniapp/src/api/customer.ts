/**
 * 顾客端接口层（/app-api，后端 moozu-module-app）。
 *
 * 鉴权：扫码 → 小程序码 scene（≤32 字符，里面带租户）→ /customer/room/enter 换顾客会话令牌（room-token 头），
 * 只能操作本包房当前会话，结账 / 取消 / 并房后失效；会话编号一律由后端从令牌取，不由前端传。
 * 微信登录（member-token 头）见 ./wx.ts。
 *
 * 点单 / 呼叫走包房服务模块（/admin-api/service/guest/*，同一个 room-token 鉴权）；
 * 我的资产 / 存酒 / 绑定会员 / 用券走 /app-api/customer/*（member-token + room-token）；
 * 小程序支付走收银模块的统一支付通道（JSAPI 支付单，/app-api/wx-pay/*）。
 */
import { getCustomer, getMember, memberAuth, roomAuth, roomMemberAuth, setCustomer } from './context'
import { newIdempotencyKey, request, sceneTenant, type Id } from './request'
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
  /** 门店时区（IANA 名）：加钟后的预计结束时间按门店时区显示，不按顾客手机时区 */
  timezone?: string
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
  const r = await request<{ roomToken: string; expiresAtUtc: number; room: RoomInfo; offlinePass?: string }>('/customer/room/enter', {
    method: 'POST',
    body: { scene },
    auth: memberAuth(tenantId),
    api: 'app'
  })
  // 断网点单凭证随本次进入保存，重新扫码 / 会话失效（room-cache 清空上下文）时一并替换或清掉
  setCustomer({ tenantId, roomToken: r.roomToken, roomExpiresAt: r.expiresAtUtc, locator, offlinePass: r.offlinePass || undefined })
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

/** 当前顾客能否切歌 / 删歌 / 置顶 / 控制播放（门店配置 karaoke.guest.controlPermission：ALL / BOUND_MEMBER） */
export const karaokeControlPermission = () =>
  request<boolean>('/karaoke/control-permission', { auth: roomAuth(), api: 'app' })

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

// ==================== 点单 / 呼叫（包房服务模块，room-token 鉴权） ====================

export interface MenuSku {
  skuId: Id
  productId: Id
  categoryId: Id
  productName: string
  specName?: string
  unit?: string
  imageUrl?: string
  price: number
  currency: string
  soldOut: boolean
}

export interface MenuCategory {
  categoryId: Id
  name: string
  items: MenuSku[]
}

export interface GuestOrder {
  orderId: Id
  channel: string
  totalAmount: number
  currency: string
  placedAtUtc: string | number
  lines: Array<{ productName: string; specName?: string; quantity: number; unitPrice: number; amount: number }>
}

export type CallType = 'WATER' | 'BILL' | 'WAITER' | 'TECHNICIAN' | 'OTHER'

export interface GuestCall {
  callId: Id
  callType: CallType
  status: 'PENDING' | 'ACCEPTED' | 'DONE' | 'CANCELLED'
  timedOut: boolean
  createdAtUtc: string | number
}

/** 本店可售菜单（品牌启用 ∩ 本店上架，门店价优先，售罄保留并标记） */
export const listMenu = () => request<MenuCategory[]>('/service/guest/menu', { auth: roomAuth() })

/** 下单写入当前账单（结账开始后被拒）；同一次提交重试复用同一幂等键 */
export const placeOrder = (lines: Array<{ skuId: Id; quantity: number }>, remark: string | undefined, idempotencyKey: string) =>
  request<GuestOrder>('/service/guest/order', { method: 'POST', body: { lines, remark, idempotencyKey }, auth: roomAuth() })

/**
 * 店内网关地址（门店装了网关时，店内 Wi-Fi 下的网关，如 http://192.168.1.2:8090）：本地存储 moozu.gatewayBase；
 * 未设置返回空（不提供断网点单）
 */
export function offlineGatewayBase(): string {
  try {
    const v = uni.getStorageSync('moozu.gatewayBase')
    return typeof v === 'string' ? v.replace(/\/+$/, '') : ''
  } catch {
    return ''
  }
}

/** 是否可以断网点单：有店内网关地址、有本次进入时拿到的断网点单凭证 */
export function canOrderOffline(): boolean {
  return !!offlineGatewayBase() && !!getCustomer()?.offlinePass
}

/**
 * 断网点单（门店网关离线营业时，顾客手机连店内 Wi-Fi）：POST <网关>/local/guest/order，请求头 X-Guest-Pass = 断网点单凭证，
 * 网关验签、过期、门店、包房与当前消费一致后记本地账单、恢复后重放云端。凭证只能给自己的包房点单。
 * 目前只有接口层：顾客端点单页在线点单失败（门店离线营业中 1_102_000_000）时可改调本函数（界面未接，见 HANDOVER G1）。
 */
export function placeOrderOffline(roomId: Id, lines: Array<{ skuId: Id; quantity: number }>, remark: string | undefined,
  idempotencyKey: string) {
  const c = getCustomer()
  const base = offlineGatewayBase()
  if (!c?.offlinePass || !base) return Promise.reject(new Error('no offline pass'))
  return request<{ mode: string; order: GuestOrder }>('/local/guest/order', {
    method: 'POST',
    body: { roomId, lines, remark, idempotencyKey },
    auth: { headers: { 'X-Guest-Pass': c.offlinePass } },
    baseUrl: base
  })
}

export const listMyOrders = () => request<GuestOrder[]>('/service/guest/orders', { auth: roomAuth() })

/** 呼叫服务（连按返回同一条） */
export const callService = (callType: CallType, note?: string) =>
  request<GuestCall>('/service/guest/call', { method: 'POST', body: { callType, note }, auth: roomAuth() })

export const listCalls = () => request<GuestCall[]>('/service/guest/calls', { auth: roomAuth() })

export const cancelCall = (callId: Id) =>
  request<GuestCall>('/service/guest/call/cancel', { method: 'POST', query: { callId: String(callId) }, auth: roomAuth() })

// ==================== 存酒（我的，需登录） ====================

export interface WineDeposit {
  id: Id
  depositNo: string
  productName: string
  unit?: string
  quantity: number
  remaining: number
  expireDate: string
  status: string
}

/** 我在本店寄存的酒 */
export const listWine = () => request<WineDeposit[]>('/customer/wine/list', { auth: roomMemberAuth(), api: 'app' })

/** 取酒：呼叫服务员（类型 OTHER，备注写明酒和寄存单号），由店员在后台出库 */
export const retrieveWine = (w: WineDeposit) => callService('OTHER', `取酒：${w.productName}（${w.depositNo}）`)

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

/** 系统发起的超时加钟邀请（不含令牌） */
export interface OvertimeOffer {
  extensionId: Id
  orderId: Id
  itemName: string
  techNo?: string | null
  units: number
  minutes: number
  amount: number
  currency: string
  expiresAtUtc: number
  plannedEndAtUtc?: number | null
  timezone?: string | null
}

export const overtimeOffers = () =>
  request<OvertimeOffer[]>('/customer/clock/overtime/pending', { auth: roomAuth(), api: 'app' })

export const confirmOvertime = (extensionId: Id) =>
  request<ConfirmResult>('/customer/clock/overtime/confirm', {
    method: 'POST',
    body: { extensionId },
    auth: roomAuth(),
    api: 'app'
  })

export function confirmExtension(tenantId: Id, extToken: string) {
  return request<ConfirmResult>('/customer/clock/extension/confirm', {
    method: 'POST',
    body: { extToken },
    auth: { tenantId },
    api: 'app'
  })
}

// ==================== 我的资产 / 绑定会员 / 用券 ====================

export interface MemberAssets {
  memberId: Id
  /** 在包房内时按本店币种的储值账户；没有账户或不在包房时为空 */
  storedValue: { currency: string; principal: number; bonus: number; total: number } | null
  cards: Array<{ id: Id; name: string; status: string; remainingTimes: number; totalTimes: number; expiresAtUtc?: string | number }>
  points: { balance: number; available: number; nextExpiringPoints?: number | null; nextExpiringOn?: string | null }
  coupons: Array<{
    id: Id
    couponNo: string
    name: string
    couponType: string
    faceValue?: number
    minSpend?: number
    currency?: string
    status: 'UNUSED' | 'USED' | 'EXPIRED' | 'REVOKED' | string
    expiresAtUtc?: string | number
  }>
}

/** 储值、次卡、积分、券（营销 / 会员 / 交易真实数据；在包房内时带上 room-token 才有储值） */
export const getMemberAssets = () =>
  request<MemberAssets>('/customer/member/assets', { auth: getCustomer()?.roomToken ? roomMemberAuth() : memberAuth(), api: 'app' })

/** 把我（登录会员）绑到本包房当前消费：结账按会员价、可用券 / 次卡；已绑他人时被拒 */
export const bindMemberToRoom = () =>
  request<{ sessionId: Id; memberId: Id }>('/customer/room/bind-member', { method: 'POST', auth: roomMemberAuth(), api: 'app' })

/** 结账中用券（账单须已开始结账、我须是本单绑定的会员） */
export const redeemCoupon = (couponId: Id, idempotencyKey: string) =>
  request<BillItem>('/customer/bill/redeem-coupon', {
    method: 'POST',
    body: { couponId, idempotencyKey },
    auth: roomMemberAuth(),
    api: 'app'
  })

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
  /** 门店开启了顾客自助结账（trade.selfCheckout.enabled） */
  selfCheckoutEnabled?: boolean
}

export const myBill = () => request<MyBill>('/trade/bill/my', { auth: roomAuth(), api: 'app' })

export interface SelfCheckoutResult {
  /** true = 本次开始了结账；false = 已在结账中（幂等） */
  started: boolean
  /** 待付 = 应收 − 已付 */
  toPay: number
  bill: MyBill
}

/** 顾客自助结账：与店员开始结账同一套计价，之后用 prepay 付款（门店须开启） */
export const selfCheckout = () =>
  request<SelfCheckoutResult>('/trade/bill/self-checkout', { method: 'POST', auth: roomAuth(), api: 'app' })

export interface PrepayResult {
  orderNo: string
  amount: number
  currency: string
  status: PayOrder['status']
  /** wx.requestPayment 参数；模拟通道带 mock = 'true'；支付单已不在支付中时为空 */
  params: PayParams | null
}

export interface PayOrder {
  orderNo: string
  amount: number
  currency: string
  status: 'PAYING' | 'SUCCESS' | 'CLOSED' | 'FAILED'
  /** NONE / PENDING 待入账 / APPLIED 已入账 / REJECTED 账单已不能入账、已原路退款 */
  applyStatus: 'NONE' | 'PENDING' | 'APPLIED' | 'REJECTED'
  applied: boolean
  autoRefundNo?: string | null
}

/** 下单（收银支付单 JSAPI，金额由后端按应收 − 已付 − 支付中计算）；同一次付款重试复用同一幂等键 */
export const prepay = (idempotencyKey: string) =>
  request<PrepayResult>('/wx-pay/prepay', { method: 'POST', body: { idempotencyKey }, auth: roomAuth(), api: 'app' })

export const payOrder = (orderNo: string) =>
  request<PayOrder>('/wx-pay/order', { query: { orderNo }, auth: roomAuth(), api: 'app' })

/** 模拟付款成功（仅后端开了 moozu.debug.app-pay-enabled 且收银模块为模拟通道时可用） */
export const mockPayNotify = (orderNo: string) =>
  request<PayOrder>('/wx-pay/mock/notify', { method: 'POST', body: { orderNo }, auth: roomAuth(), api: 'app' })
