import request from '@/config/axios'
import type { Id } from './index'

// 收银台用：结账时次卡 / 券 / 积分抵扣（moozu-module-marketing 的 /member/benefit，账单须在结账中且未收款）。

export interface BenefitOptionsVO {
  memberId?: Id
  cards?: {
    card: { id: Id; cardName: string; status: string; expiresAtUtc: number }
    balances: {
      id: Id
      itemName?: string
      serviceName?: string
      remainingTimes?: number
      [k: string]: any
    }[]
    remainingTimes: number
    totalTimes: number
  }[]
  coupons?: { id: Id; couponNo: string; templateId: Id; status: string; expiresAtUtc: number }[]
  points?: { memberId: Id; balance: number; available: number }
}

export const getBenefitOptions = (sessionId: Id): Promise<BenefitOptionsVO> =>
  request.get({ url: '/member/benefit/options', params: { sessionId } })

export const redeemCard = (data: {
  sessionId: Id
  cardId: Id
  billItemId: Id
  idempotencyKey: string
}) => request.post({ url: '/member/benefit/redeem-card', data })

export const redeemCoupon = (data: { sessionId: Id; couponId: Id; idempotencyKey: string }) =>
  request.post({ url: '/member/benefit/redeem-coupon', data })

export const redeemPoints = (data: { sessionId: Id; points: number; idempotencyKey: string }) =>
  request.post({ url: '/member/benefit/redeem-points', data })

export const revokeBenefit = (benefitItemId: Id) =>
  request.post({ url: '/member/benefit/revoke', data: { benefitItemId } })
