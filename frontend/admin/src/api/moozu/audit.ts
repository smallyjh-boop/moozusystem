import request from '@/config/axios'
import type { Id } from './index'

// 防飞单与报表（moozu-module-audit）：经理授权、敏感操作审计、异常事件、营业日报、多门店汇总、AI 日报。

export interface AuthGrantVO {
  id: Id
  grantType: string
  opTypes: string
  maxAmount?: number
  status: string
  issuerUserId?: Id
  requesterUserId?: Id
  refType?: string
  refId?: Id
  requestedAmount?: number
  reason?: string
  note?: string
  businessDate: string
  createdAtUtc: number
  expiresAtUtc?: number
  decidedAtUtc?: number
  usedAtUtc?: number
  usedByUserId?: Id
  usedOpType?: string
  usedAmount?: number
}

export interface GeneratedCodeVO {
  grantId: Id
  code: string
  opTypes: string
  maxAmount: number
  expiresAtUtc: number
}

export interface SensitiveOpLogVO {
  id: Id
  businessDate: string
  occurredAtUtc: number
  opType: string
  amount?: number
  sessionId?: Id
  billId?: Id
  itemType?: string
  itemName?: string
  operatorUserId?: Id
  authorizerUserId?: Id
  authMethod: string
  grantId?: Id
  result: string
  denyReason?: string
  reason?: string
  origin?: string
}

export const generateAuthCode = (data: {
  opTypes: string[]
  maxAmount: number
  ttlMinutes?: number
  refType?: string
  refId?: Id
  note?: string
}): Promise<GeneratedCodeVO> => request.post({ url: '/audit/auth/code/generate', data })

export const revokeAuthCode = (id: Id) => request.post({ url: '/audit/auth/code/revoke?id=' + id })

export const requestRemoteAuth = (data: {
  opType: string
  amount: number
  refType?: string
  refId?: Id
  reason: string
}): Promise<AuthGrantVO> => request.post({ url: '/audit/auth/remote/request', data })

export const listPendingRemoteAuth = (): Promise<AuthGrantVO[]> =>
  request.get({ url: '/audit/auth/remote/pending' })

export const decideRemoteAuth = (data: {
  id: Id
  approve: boolean
  maxAmount?: number
  note?: string
}): Promise<AuthGrantVO> => request.post({ url: '/audit/auth/remote/decide', data })

export const listAuthGrants = (businessDate: string): Promise<AuthGrantVO[]> =>
  request.get({ url: '/audit/auth/grant/list', params: { businessDate } })

export const listSensitiveOps = (businessDate: string): Promise<SensitiveOpLogVO[]> =>
  request.get({ url: '/audit/auth/op-log/list', params: { businessDate } })

// ==================== 异常事件 ====================

export interface AnomalyVO {
  id: Id
  businessDate: string
  anomalyType: string
  level: string
  roomId?: Id
  sessionId?: Id
  refType?: string
  refId?: Id
  title: string
  evidence?: string
  amount?: number
  minutes?: number
  status: string
  detectedAtUtc: number
  lastDetectedAtUtc?: number
  handledAtUtc?: number
  handleNote?: string
}

export const runAnomalyDetection = (businessDate: string): Promise<any> =>
  request.post({ url: '/audit/anomaly/run?businessDate=' + businessDate })

export const listAnomalies = (
  businessDate: string,
  type?: string,
  status?: string
): Promise<AnomalyVO[]> =>
  request.get({
    url: '/audit/anomaly/list',
    params: { businessDate, type: type || undefined, status: status || undefined }
  })

export const handleAnomaly = (data: {
  id: Id
  status: string
  note?: string
}): Promise<AnomalyVO> => request.post({ url: '/audit/anomaly/handle', data })

// ==================== 营业日报 ====================

export interface StoreDailyReportVO {
  id: Id
  businessDate: string
  currency: string
  revenue: number
  paidAmount: number
  paidBillCount: number
  unpaidBillCount: number
  sessionCount: number
  cancelledSessionCount: number
  guestCount: number
  avgBill: number
  discountAmount: number
  voidAmount: number
  giftCount: number
  memberBillCount: number
  memberRevenue: number
  memberCount: number
  roomCount: number
  roomOccupiedMinutes: number
  roomUtilizationBps: number
  clockCount: number
  clockRevenue: number
  commissionAmount: number
  songCount: number
  anomalyCount: number
  anomalyHighCount: number
  authCount: number
  authDeniedCount: number
  cancelOverrideCount: number
  generation: number
  generatedAtUtc: number
}

export interface StoreDailyDimVO {
  id: Id
  dimType: string
  dimCode: string
  dimName: string
  amount: number
  qty: number
  minutes?: number
  extraAmount?: number
  ratioBps?: number
}

export const generateDailyReport = (businessDate: string): Promise<StoreDailyReportVO> =>
  request.post({ url: '/report/daily/generate?businessDate=' + businessDate })

export const runDayEnd = (businessDate: string): Promise<any> =>
  request.post({ url: '/report/daily/day-end/run?businessDate=' + businessDate })

export const getDailyReport = (
  businessDate: string,
  dimType?: string
): Promise<{ report: StoreDailyReportVO | null; dims: StoreDailyDimVO[] } | null> =>
  request.get({ url: '/report/daily/get', params: { businessDate, dimType: dimType || undefined } })

export const listDailyReports = (from: string, to: string): Promise<StoreDailyReportVO[]> =>
  request.get({ url: '/report/daily/list', params: { from, to } })

export interface BrandSummaryVO {
  from: string
  to: string
  stores: {
    storeId: Id
    storeName: string
    currency: string
    days: number
    revenue: number
    paidBillCount: number
    guestCount: number
    sessionCount: number
    discountAmount: number
    memberRevenue: number
    clockCount: number
    clockRevenue: number
    commissionAmount: number
    roomUtilizationBps: number
    anomalyCount: number
    anomalyHighCount: number
    authDeniedCount: number
  }[]
  totals: {
    currency: string
    storeCount: number
    revenue: number
    paidBillCount: number
    guestCount: number
    memberRevenue: number
    clockRevenue: number
    anomalyCount: number
    anomalyHighCount: number
  }[]
  daily: (StoreDailyReportVO & { storeId: Id })[]
}

/** 多门店汇总（品牌级，不需要 store-id） */
export const getBrandSummary = (
  from: string,
  to: string,
  storeIds?: Id[]
): Promise<BrandSummaryVO> =>
  request.get({
    url: '/report/brand/summary',
    params: { from, to, storeIds: storeIds && storeIds.length ? storeIds.join(',') : undefined },
    headers: { isStore: false }
  })

// ==================== AI 日报 ====================

export interface AiDailyReportVO {
  id: Id
  businessDate: string
  generator: string
  title: string
  content: string
  highlights?: string
  anomalies?: string
  suggestions?: string
  generatedAtUtc: number
  pushChannel?: string
  pushStatus?: string
  pushTarget?: string
  pushCount?: number
  pushedAtUtc?: number
  /** TEMPLATE 规则模板 / LLM 大模型 / LLM_FALLBACK 大模型回退模板；空 = 旧数据 */
  generationMode?: string
  fallbackReason?: string
  aiModel?: string
  inputTokens?: number
  outputTokens?: number
  cacheReadTokens?: number
  cacheCreationTokens?: number
}

export const AI_GENERATION_MODES: Record<string, string> = {
  TEMPLATE: '规则模板',
  LLM: '大模型',
  LLM_FALLBACK: '大模型回退规则模板'
}

/** AI 日报大模型用量（按门店 × 营业日 / 按门店 / 合计） */
export interface AiUsageRowVO {
  storeId?: Id
  storeName?: string
  businessDate?: string
  attempts: number
  llmCount: number
  fallbackCount: number
  apiCalls: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheCreationTokens: number
  lastFallbackReason?: string
}

/** 品牌级：我可访问的门店（可再按门店筛选）区间内的大模型用量，最多 92 天 */
export const getAiUsageSummary = (
  from: string,
  to: string,
  storeIds?: Id[]
): Promise<{ from: string; to: string; days: AiUsageRowVO[]; stores: AiUsageRowVO[]; total: AiUsageRowVO }> =>
  request.get({
    url: '/report/ai-usage/summary',
    params: { from, to, storeIds: storeIds && storeIds.length ? storeIds.join(',') : undefined },
    headers: { isStore: false }
  })

export const generateAiReport = (businessDate: string): Promise<AiDailyReportVO> =>
  request.post({ url: '/report/ai/generate?businessDate=' + businessDate })

export const pushAiReport = (businessDate: string): Promise<AiDailyReportVO> =>
  request.post({ url: '/report/ai/push?businessDate=' + businessDate })

export const getAiReport = (businessDate: string): Promise<AiDailyReportVO | null> =>
  request.get({ url: '/report/ai/get', params: { businessDate } })

export const listAiReports = (from: string, to: string): Promise<AiDailyReportVO[]> =>
  request.get({ url: '/report/ai/list', params: { from, to } })
