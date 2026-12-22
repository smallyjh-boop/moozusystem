/**
 * 两端的本地上下文（uni 存储，H5 / 小程序通用）。
 * - 顾客端：扫码得到租户（scene 里带）→ 顾客会话令牌（room-token，只能操作本包房当前会话）；
 *   微信登录后有顾客登录令牌（member-token，品牌级）。
 * - 技师端：芋道账号登录令牌 + 当前门店。
 */
import type { Id, RequestAuth } from './request'

export interface CustomerContext {
  tenantId: Id
  /** 顾客会话令牌（扫包房码换取） */
  roomToken?: string
  roomExpiresAt?: number
  /** 定位码（扫走廊定位码进入时带上，地图显示"你在这里"） */
  locator?: string
  /**
   * 断网点单凭证（扫包房码时云端用本店网关设备密钥签发，只对本包房本次消费有效；门店没装网关时没有）。
   * 门店断网时连店内 Wi-Fi 在网关点单要带上（请求头 X-Guest-Pass），见 customer.ts placeOrderOffline
   */
  offlinePass?: string
  /**
   * 签发凭证的店内网关地址（G2，私网，如 http://192.168.1.2:8090）：扫包房码时云端下发，会话级保存；
   * 在线点单因门店断网失败时自动改走它（顾客不做任何设置）
   */
  offlineGatewayUrl?: string
  /** 只能断网点单（G2）：门店网关离线、云端没有该包房会话（断网后才开台），没有 roomToken */
  offlineOnly?: boolean
  /** 进入时的包房（断网点单要带上） */
  roomId?: Id
}

export interface MemberContext {
  tenantId: Id
  memberToken: string
  needPhone: boolean
  registered: boolean
}

export interface TechContext {
  tenantId: Id
  storeId?: Id
  storeName?: string
  accessToken: string
  refreshToken?: string
  username?: string
}

const K_CUSTOMER = 'moozu.customer'
const K_MEMBER = 'moozu.member'
const K_TECH = 'moozu.tech'
const K_BRAND = 'moozu.brand'

export function getCustomer(): CustomerContext | null {
  const v = uni.getStorageSync(K_CUSTOMER)
  return v ? (v as CustomerContext) : null
}

export function setCustomer(ctx: CustomerContext | null) {
  if (ctx) uni.setStorageSync(K_CUSTOMER, ctx)
  else uni.removeStorageSync(K_CUSTOMER)
}

/**
 * 当前品牌（租户）：不在包房里也能用的页面（预订）靠它。来源：预订入口参数 brand、扫过的包房码（最近一次为准）→
 * 已有的包房 / 登录上下文 → 构建时的 VITE_BRAND_TENANT（单品牌小程序）。都没有返回 undefined
 */
export function getBrand(): Id | undefined {
  const v = uni.getStorageSync(K_BRAND) as string
  return v || getCustomer()?.tenantId || getMember()?.tenantId || import.meta.env.VITE_BRAND_TENANT || undefined
}

export function setBrand(tenantId: Id) {
  uni.setStorageSync(K_BRAND, String(tenantId))
}

export function getMember(): MemberContext | null {
  const v = uni.getStorageSync(K_MEMBER)
  return v ? (v as MemberContext) : null
}

export function setMember(ctx: MemberContext | null) {
  if (ctx) uni.setStorageSync(K_MEMBER, ctx)
  else uni.removeStorageSync(K_MEMBER)
}

/** 顾客会话请求：tenant-id + room-token */
export function roomAuth(): RequestAuth {
  const c = getCustomer()
  if (!c || !c.roomToken) throw new Error('no room token')
  return { tenantId: c.tenantId, headers: { 'room-token': c.roomToken } }
}

/** 在包房内、以会员身份的请求：tenant-id + room-token + member-token */
export function roomMemberAuth(): RequestAuth {
  const r = roomAuth()
  const m = getMember()
  const headers: Record<string, string> = { ...(r.headers || {}) }
  if (m && String(m.tenantId) === String(r.tenantId)) headers['member-token'] = m.memberToken
  return { tenantId: r.tenantId, headers }
}

/** 登录相关请求：tenant-id + member-token（未登录时只带租户） */
export function memberAuth(tenantId?: Id): RequestAuth {
  const m = getMember()
  const tenant = tenantId ?? m?.tenantId ?? getCustomer()?.tenantId
  const headers: Record<string, string> = {}
  if (m && String(m.tenantId) === String(tenant)) headers['member-token'] = m.memberToken
  return { tenantId: tenant, headers }
}

export function getTech(): TechContext | null {
  const v = uni.getStorageSync(K_TECH)
  return v ? (v as TechContext) : null
}

export function setTech(ctx: TechContext | null) {
  if (ctx) uni.setStorageSync(K_TECH, ctx)
  else uni.removeStorageSync(K_TECH)
}

export function techAuth(withStore = true): RequestAuth {
  const t = getTech()
  if (!t) throw new Error('not logged in')
  return { tenantId: t.tenantId, storeId: withStore ? t.storeId : undefined, token: t.accessToken }
}
