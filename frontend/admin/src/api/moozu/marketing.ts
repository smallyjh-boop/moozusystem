import request from '@/config/axios'

// 营销自动化（品牌级，套餐功能键 marketing）：券模板、发券 / 领券、人群、活动、触达记录、效果统计、模拟通道。
// 接口见 backend/moozu-module-marketing 的 MarketingController。

export type Id = string

export interface CouponTemplateVO {
  id?: Id
  code: string
  name: string
  /** CASH 立减 / DISCOUNT 折扣 */
  couponType: string
  /** CASH：立减金额（最小货币单位）；DISCOUNT：实付万分比（8000 = 八折） */
  faceValue: number
  minSpend?: number
  maxDiscount?: number
  currency: string
  validDays: number
  storeIds?: any
  totalQuota?: number
  issuedCount?: number
  perMemberLimit?: number
  claimable?: boolean
  exchangePoints?: number
  status?: number
}

export interface CouponVO {
  id: Id
  templateId: Id
  memberId: Id
  couponNo: string
  status: string
  source: string
  campaignId?: Id
  issuedAtUtc?: number
  expiresAtUtc?: number
  usedBillId?: Id
  usedStoreId?: Id
  usedAtUtc?: number
  discountAmount?: number
}

export const getCouponTemplateList = (): Promise<CouponTemplateVO[]> =>
  request.get({ url: '/marketing/coupon-template/list' })
export const saveCouponTemplate = (data: CouponTemplateVO): Promise<CouponTemplateVO> =>
  request.post({ url: '/marketing/coupon-template/save', data })
export const issueCoupon = (data: { templateId: Id; memberId: Id; idempotencyKey: string }): Promise<CouponVO> =>
  request.post({ url: '/marketing/coupon/issue', data })
export const claimCoupon = (data: { templateId: Id; memberId: Id; idempotencyKey: string }): Promise<CouponVO> =>
  request.post({ url: '/marketing/coupon/claim', data })
export const revokeCoupon = (id: Id) => request.post({ url: '/marketing/coupon/revoke', data: { id } })
export const getMemberCoupons = (memberId: Id): Promise<CouponVO[]> =>
  request.get({ url: '/marketing/coupon/list', params: { memberId } })

/** 券记录分页项：带模板名称、会员昵称（不含手机号）；effectiveStatus 把到期未处理的"未使用"显示为"已过期" */
export interface CouponPageItemVO extends CouponVO {
  templateName?: string
  memberNickname?: string
  effectiveStatus: string
}

/** 券记录分页（全品牌）：按模板 / 状态 / 会员 / 来源 / 活动 / 核销门店 / 券码筛选 */
export const getCouponPage = (params: {
  pageNo: number
  pageSize: number
  templateId?: Id
  status?: string
  memberId?: Id
  source?: string
  campaignId?: Id
  usedStoreId?: Id
  couponNo?: string
}): Promise<{ list: CouponPageItemVO[]; total: number }> => request.get({ url: '/marketing/coupon/page', params })

// ==================== 人群 ====================

export interface SegmentConditions {
  tags?: string[]
  levels?: string[]
  minVisits?: number
  maxVisits?: number
  visitedWithinDays?: number
  notVisitedDays?: number
  birthdayMonth?: number
  minSpend?: number
  maxSpend?: number
  homeStoreIds?: Id[]
}

export interface SegmentVO {
  id: Id
  name: string
  /** JSON 字符串 */
  conditions: string
}

export const getSegmentList = (): Promise<SegmentVO[]> => request.get({ url: '/marketing/segment/list' })
export const saveSegment = (data: { id?: Id; name: string; conditions: SegmentConditions }): Promise<SegmentVO> =>
  request.post({ url: '/marketing/segment/save', data })
export const previewSegment = (
  data: SegmentConditions
): Promise<{ count: number; truncated: boolean; sample: Record<string, any>[] }> =>
  request.post({ url: '/marketing/segment/preview', data })

// ==================== 活动 ====================

export interface CampaignSave {
  id?: Id
  name: string
  campaignType: string
  segmentId?: Id
  couponTemplateId?: Id
  channel?: string
  messageTemplate?: string
  params?: {
    daysBefore?: number
    dormantDays?: number
    tiers?: { minPrincipal: number; bonus: number; couponTemplateId?: Id }[]
  }
  schedule?: string
}

export interface CampaignVO {
  id: Id
  name: string
  campaignType: string
  status: string
  segmentId?: Id
  couponTemplateId?: Id
  channel?: string
  messageTemplate?: string
  /** JSON 字符串 */
  params?: string
  schedule: string
  startAtUtc?: number
  endAtUtc?: number
  lastRunKey?: string
}

export interface CampaignRunVO {
  id: Id
  campaignId: Id
  runKey: string
  status: string
  targeted: number
  sent: number
  skipped: number
  failed: number
  couponsIssued: number
  startedAtUtc?: number
  finishedAtUtc?: number
}

export interface CampaignStatsVO {
  campaignId: Id
  name: string
  campaignType: string
  touches: number
  sent: number
  failed: number
  skippedFreq: number
  skippedUnsub: number
  skippedNoContact: number
  couponOnly: number
  couponsIssued: number
  couponsUsed: number
  couponDiscount: number
  visits: number
  revenue: number
  recharges: number
  rechargePrincipal: number
  rechargeBonus: number
  runs: CampaignRunVO[]
}

export const getCampaignList = (): Promise<CampaignVO[]> => request.get({ url: '/marketing/campaign/list' })
export const saveCampaign = (data: CampaignSave): Promise<CampaignVO> => request.post({ url: '/marketing/campaign/save', data })
/** action：activate / pause / end */
export const changeCampaignStatus = (id: Id, action: string): Promise<CampaignVO> =>
  request.post({ url: '/marketing/campaign/status', data: { id, action } })
export const executeCampaign = (id: Id): Promise<CampaignRunVO> =>
  request.post({ url: '/marketing/campaign/execute', data: { id } })
export const getCampaignStats = (id: Id): Promise<CampaignStatsVO> =>
  request.get({ url: '/marketing/campaign/stats', params: { id } })
export const runMarketingJob = (): Promise<any> => request.post({ url: '/marketing/job/run' })

// ==================== 触达 / 退订 / 模拟通道 / 充值送 ====================

export interface TouchVO {
  id: Id
  campaignId?: Id
  runKey?: string
  memberId: Id
  channel: string
  recipientMasked?: string
  content?: string
  status: string
  providerMsgId?: string
  failReason?: string
  couponId?: Id
  touchedAtUtc?: number
  convertedBillId?: Id
  convertedAmount?: number
  convertedAtUtc?: number
}

export const getTouchList = (params: { campaignId?: Id; memberId?: Id }): Promise<TouchVO[]> =>
  request.get({ url: '/marketing/touch/list', params })
export const getMockMessages = (): Promise<
  { tenantId: Id; channel: string; recipientMasked: string; content: string; msgId: string; at: any }[]
> => request.get({ url: '/marketing/mock-channel/messages' })
export const unsubscribe = (data: { memberId: Id; channel: string; reason?: string }) =>
  request.post({ url: '/marketing/unsubscribe', data })
export const resubscribe = (data: { memberId: Id; channel: string }) =>
  request.post({ url: '/marketing/resubscribe', data })
export const getUnsubscribeList = (memberId: Id): Promise<any[]> =>
  request.get({ url: '/marketing/unsubscribe/list', params: { memberId } })
/** 储值充值（命中充值送活动按档位送赠送金 / 券；门店级，幂等） */
export const rechargeWithBonus = (data: { memberId: Id; principal: number; idempotencyKey: string }): Promise<any> =>
  request.post({ url: '/marketing/recharge', data })

export const CAMPAIGN_TYPES: Record<string, string> = {
  COUPON_PUSH: '人群发券',
  BIRTHDAY: '生日关怀',
  DORMANT: '沉睡唤醒',
  RECHARGE_BONUS: '充值送'
}

export const CAMPAIGN_STATUS: Record<string, { label: string; type: 'info' | 'success' | 'warning' | 'danger' }> = {
  DRAFT: { label: '草稿', type: 'info' },
  ACTIVE: { label: '进行中', type: 'success' },
  PAUSED: { label: '已暂停', type: 'warning' },
  ENDED: { label: '已结束', type: 'danger' }
}

export const CHANNELS: Record<string, string> = { SMS: '短信', WECOM: '企业微信', MINI_APP: '小程序订阅消息' }

export const TOUCH_STATUS: Record<string, string> = {
  SENDING: '发送中',
  SENT: '已发送',
  FAILED: '失败',
  SKIPPED_FREQ: '频控跳过',
  SKIPPED_UNSUB: '已退订跳过',
  SKIPPED_NO_CONTACT: '无联系方式',
  COUPON_ONLY: '仅发券'
}

export const COUPON_STATUS: Record<string, string> = {
  UNUSED: '未使用',
  USED: '已使用',
  EXPIRED: '已过期',
  REVOKED: '已作废'
}

export const COUPON_SOURCES: Record<string, string> = {
  CAMPAIGN: '活动',
  CLAIM: '领取',
  POINTS: '积分兑换',
  RECHARGE: '充值送',
  MANUAL: '手工发放'
}
