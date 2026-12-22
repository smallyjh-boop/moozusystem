/**
 * 顾客自助预订（/app-api/reservation/*，tenant-id + member-token，不需要在包房里）。
 * 品牌（租户）：预订入口链接 / 小程序码参数 brand、扫过的包房码、已登录的品牌，取最近一次（见 context.ts getBrand）。
 */
import { getBrand, memberAuth } from './context'
import type { PrepayResult, PayOrder } from './customer'
import { request, type Id } from './request'

export interface ReservationStore {
  storeId: Id
  name: string
  address?: string
  phone?: string
  timezone?: string
  currency?: string
}

export type Level = 'AVAILABLE' | 'FEW' | 'FULL'

export interface Availability {
  store: ReservationStore
  date: string | number[]
  firstDate: string | number[]
  lastDate: string | number[]
  types: Array<{ roomType: string; maxGuests?: number | null; depositAmount: number }>
  slots: Array<{ startLocal: string; endLocal: string; levels: Record<string, Level> }>
  holdMinutes: number
  freeCancelMinutes: number
  unpaidHoldMinutes: number
  forfeitOnNoShow: boolean
}

export interface MyReservation {
  id: Id
  reservationNo: string
  store: ReservationStore
  roomType: string
  roomNo?: string | null
  startLocal: string
  endLocal: string
  holdUntilLocal: string
  guestCount: number
  guestName: string
  remark?: string | null
  status: 'BOOKED' | 'ARRIVED' | 'COMPLETED' | 'CANCELLED' | 'NO_SHOW'
  cancelType?: 'CUSTOMER' | 'STAFF' | 'UNPAID' | 'STORE_CLOSED' | null
  depositAmount: number
  currency: string
  depositStatus: 'NONE' | 'PENDING' | 'PAID' | 'APPLIED' | 'REFUNDED' | 'FORFEITED'
  /** 付定金剩余秒数 */
  payRemainingSeconds?: number | null
  cancellable: boolean
  refundIfCancel: boolean
  freeCancelUntilLocal?: string | null
  forfeitOnNoShow: boolean
}

const auth = () => memberAuth(getBrand())
const get = <T>(path: string, query?: Record<string, string | number>) =>
  request<T>('/reservation' + path, { query, auth: auth(), api: 'app' })
const post = <T>(path: string, body: unknown) =>
  request<T>('/reservation' + path, { method: 'POST', body, auth: auth(), api: 'app' })

export const reservationStores = () => get<ReservationStore[]>('/stores')

export const reservationAvailability = (storeId: Id, date: string | undefined, guests: number) =>
  get<Availability>('/availability', date ? { storeId, date, guests } : { storeId, guests })

/** 系统自动确认；同一次提交（含失败重试）复用同一幂等键 */
export const createReservation = (body: {
  storeId: Id
  roomType: string
  startLocal: string
  guestCount: number
  guestName?: string
  remark?: string
  idempotencyKey: string
}) => post<MyReservation>('/create', body)

export const myReservations = () => get<MyReservation[]>('/mine')
export const cancelReservation = (reservationId: Id) => post<MyReservation>('/cancel', { reservationId })
/** 授权订阅后触发「预订成功」通知（没有可发的就什么都不做） */
export const notifyReservation = (reservationId: Id) => post<boolean>('/notify', { reservationId })

export const prepayDeposit = (reservationId: Id) => post<PrepayResult>('/deposit/prepay', { reservationId })
/** 后端会主动向支付通道查单，不只等回调 */
export const depositOrder = (reservationId: Id) => get<PayOrder | null>('/deposit/order', { reservationId })
/** 模拟付款成功（仅后端开了调试开关且为模拟通道时可用） */
export const mockPayDeposit = (reservationId: Id) =>
  request<PayOrder>('/wx-pay/mock/deposit', { method: 'POST', body: { reservationId }, auth: auth(), api: 'app' })

/** 后端 LocalDate（字符串或 [年,月,日]）→ yyyy-mm-dd */
export function isoDate(v: string | number[]): string {
  if (typeof v === 'string') return v.slice(0, 10)
  return v.slice(0, 3).map((x, i) => (i ? String(x).padStart(2, '0') : String(x))).join('-')
}
