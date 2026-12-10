/**
 * 两端的本地上下文（uni 存储，H5 / 小程序通用）。
 * - 顾客端：扫包房码得到 租户 / 门店 / 包房 + 包房码令牌；
 * - 技师端：芋道账号登录令牌 + 当前门店。
 */
import type { Id, RequestAuth } from './request'

export interface CustomerContext {
  tenantId: Id
  storeId: Id
  roomId: Id
  /** 包房二维码里的令牌（TODO 后端提供 /app-api 顾客扫码会话接口后换成顾客会话令牌） */
  roomCode?: string
  /** 开发桥接：员工令牌（仅 VITE_CUSTOMER_STAFF_BRIDGE=true 时使用） */
  staffToken?: string
  /** 定位码（扫到的是走廊里的定位码时带上，地图显示"你在这里"） */
  locator?: string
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
const K_TECH = 'moozu.tech'

export function bridgeEnabled(): boolean {
  return import.meta.env.VITE_CUSTOMER_STAFF_BRIDGE === 'true'
}

export function getCustomer(): CustomerContext | null {
  const v = uni.getStorageSync(K_CUSTOMER)
  return v ? (v as CustomerContext) : null
}

export function setCustomer(ctx: CustomerContext) {
  uni.setStorageSync(K_CUSTOMER, ctx)
}

export function customerAuth(): RequestAuth {
  const c = getCustomer()
  if (!c) throw new Error('no customer context')
  return { tenantId: c.tenantId, storeId: c.storeId, token: bridgeEnabled() ? c.staffToken : undefined }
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
