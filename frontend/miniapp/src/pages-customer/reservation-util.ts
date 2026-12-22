/** 预订页与「我的预订」共用 */
import { getBrand } from '@/api/context'
import { depositOrder, mockPayDeposit, prepayDeposit } from '@/api/reservation'
import { ApiError, type Id } from '@/api/request'
import { ensureLogin, requestPayment } from '@/api/wx'
import { t } from '@/locale'

/** 预订成功 / 即将到店 / 取消：一次授权弹窗同时勾选（一次性订阅，每种各发一条） */
export const RESERVATION_TEMPLATES = ['RESERVATION_SUCCESS', 'RESERVATION_REMIND', 'RESERVATION_CANCELLED']

/** 门店当地时间字符串 2026-12-24T19:00 → 19:00（不经手机时区换算） */
export const timeLabel = (local: string) => local.slice(11, 16)

/** 今天 / 明天不标：以门店营业日为准的日期列表里直接看星期与日期 */
export const weekLabel = (iso: string) => t('reserve.week.' + new Date(iso.slice(0, 10) + 'T00:00:00Z').getUTCDay())

export const dateTimeLabel = (local: string) =>
  `${local.slice(5, 10).replace('-', '/')} ${weekLabel(local)} ${timeLabel(local)}`

/** 登录令牌没带 / 过期 */
export const loginGone = (e: unknown) => e instanceof ApiError && [1_114_000_003, 1_114_000_004].includes(e.code)

export async function relogin() {
  const brand = getBrand()
  if (brand) await ensureLogin(brand, true)
}

export type PayResult = 'PAID' | 'REFUNDED' | 'FAILED' | 'PENDING'

/**
 * 付定金：下单 → 调起微信支付（模拟通道直接触发模拟回调）→ 等结果。
 * REFUNDED = 付款时预订已释放且没房了，钱已原路退回；PENDING = 微信还没返回结果，系统会自动确认，稍后再看。
 * 顾客在微信里点了取消会抛错。
 */
export async function payDeposit(reservationId: Id): Promise<PayResult> {
  const r = await prepayDeposit(reservationId)
  if (r.params?.mock === 'true') await mockPayDeposit(reservationId)
  else if (r.params) await requestPayment(r.params)
  for (let i = 0; i < 10; i++) {
    const o = await depositOrder(reservationId)
    if (o?.applyStatus === 'REJECTED') return 'REFUNDED'
    if (o?.applied) return 'PAID'
    if (o?.status === 'CLOSED' || o?.status === 'FAILED') return 'FAILED'
    await new Promise((done) => setTimeout(done, 1500))
  }
  return 'PENDING'
}
