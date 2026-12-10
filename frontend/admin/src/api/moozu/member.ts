import request from '@/config/axios'

// 会员：档案、等级、标签、次卡（卡种、持卡、流水；售卡 / 退卡在营销模块 /member/benefit/*）、积分、老系统导入。
// 接口见 backend/moozu-module-member 的 BrandMemberController / BrandMemberBenefitController，
// 以及 backend/moozu-module-marketing 的 MemberBenefitController（门店级，需 store-id）。

export type Id = string

export interface MemberVO {
  id: Id
  mobileMasked: string
  countryCallingCode: string
  nickname?: string
  gender?: number
  birthday?: string
  levelCode?: string
  levelName?: string
  tags: string[]
  source?: string
  homeStoreId?: Id
  status: number
  visitCount: number
  totalSpend: number
  spendCurrency?: string
  lastVisitDate?: any
  favoriteStoreId?: Id
  createTime?: number
  storeStats?: { storeId: Id; visitCount: number; totalSpend: number; currency: string; lastVisitDate: any }[]
}

export interface MemberPageReq {
  pageNo: number
  pageSize: number
  countryCallingCode?: string
  mobile?: string
  /** 昵称模糊（包含匹配）；可与手机号同时用（取交集）；结果只有脱敏手机号 */
  nickname?: string
  tag?: string
  levelCode?: string
  status?: number
}

export const getMemberPage = (params: MemberPageReq): Promise<{ list: MemberVO[]; total: number }> =>
  request.get({ url: '/member/page', params })
export const getMember = (id: Id): Promise<MemberVO> => request.get({ url: '/member/get', params: { id } })
export const findMemberByMobile = (mobile: string, countryCallingCode = '86'): Promise<MemberVO | null> =>
  request.get({ url: '/member/find-by-mobile', params: { mobile, countryCallingCode } })
/** 前台开卡（需当前门店：开卡门店） */
export const openMember = (data: {
  countryCallingCode?: string
  mobile: string
  nickname?: string
  gender?: number
  birthday?: string
  source?: string
}): Promise<{ member: MemberVO; created: boolean }> => request.post({ url: '/member/open', data })
export const updateMember = (data: {
  id: Id
  nickname?: string
  gender?: number
  birthday?: string
  levelCode?: string
  status?: number
}): Promise<MemberVO> => request.post({ url: '/member/update', data })
/** 查看手机号明文：必须填原因，写审计 */
export const viewMemberMobile = (data: { id: Id; reason: string }): Promise<{ countryCallingCode: string; mobile: string }> =>
  request.post({ url: '/member/mobile/view', data })
export const getMobileAuditList = (memberId?: Id): Promise<any[]> =>
  request.get({ url: '/member/mobile-audit/list', params: { memberId } })
export const updateMemberTags = (data: { memberId: Id; add?: string[]; remove?: string[] }): Promise<string[]> =>
  request.post({ url: '/member/tags', data })
export const getTagCounts = (): Promise<Record<string, number>> => request.get({ url: '/member/tag/list' })

// ==================== 等级 ====================

export interface LevelVO {
  id?: Id
  levelCode: string
  name: string
  levelRank: number
  thresholdSpend: number
  currency: string
  /** 折扣万分比：10000 不打折，9000 九折 */
  discountBps: number
  status?: number
}

export const getLevelList = (): Promise<LevelVO[]> => request.get({ url: '/member/level/list' })
export const saveLevel = (data: LevelVO): Promise<LevelVO> => request.post({ url: '/member/level/save', data })
export const getLevelDiscountExpression = (): Promise<string> => request.get({ url: '/member/level/discount-expression' })

// ==================== 次卡 ====================

/** 次数池按编号登记的适用项：CLOCK_ITEM 服务项目 / SVC_PRODUCT 包房服务商品（与账单明细 ref_type / ref_id 对应） */
export interface CardItemRef {
  refType: string
  refId: Id
  code?: string
  name?: string
}

export interface CardTypeVO {
  id?: Id
  code: string
  name: string
  cardKind?: string
  /** 保存时为数组；列表返回为 JSON 字符串 */
  entries: any
  validDays: number
  price: number
  currency: string
  storeIds?: any
  status?: number
}

export interface CardDetailVO {
  card: {
    id: Id
    memberId: Id
    cardTypeId: Id
    cardName: string
    status: string
    source: string
    saleStoreId?: Id
    pricePaid: number
    currency: string
    payMethod?: string
    refundAmount?: number
    expiresAtUtc?: number
    createdAtUtc?: number
  }
  balances: { id: Id; entryNo: number; items: string; totalTimes: number; remainingTimes: number }[]
  remainingTimes: number
  totalTimes: number
  suggestedRefund: number
}

export const getCardTypeList = (): Promise<CardTypeVO[]> => request.get({ url: '/member/card-type/list' })
export const saveCardType = (data: CardTypeVO): Promise<CardTypeVO> => request.post({ url: '/member/card-type/save', data })
export const getMemberCards = (memberId: Id): Promise<CardDetailVO[]> =>
  request.get({ url: '/member/card/list', params: { memberId } })
export const getCardLedger = (cardId: Id): Promise<any[]> => request.get({ url: '/member/card/ledger', params: { cardId } })
/** 售卡（门店级）：现金登记 / 储值扣款，幂等 */
export const sellCard = (data: {
  memberId: Id
  cardTypeId: Id
  payMethod?: string
  payRef?: string
  idempotencyKey: string
}): Promise<any> => request.post({ url: '/member/benefit/card/sell', data })
/** 退卡（门店级）：次数清零 + 退款，金额不超过实收，幂等 */
export const refundCard = (data: {
  cardId: Id
  refundAmount: number
  refundMethod: string
  reason?: string
  idempotencyKey: string
}): Promise<any> => request.post({ url: '/member/benefit/card/refund', data })

// ==================== 积分 ====================

export interface PointsSummaryVO {
  memberId: Id
  balance: number
  available: number
  totalEarned: number
  totalUsed: number
  totalExpired: number
  nextExpiringPoints?: number
  nextExpiringOn?: any
}

export const getPointsSummary = (memberId: Id): Promise<PointsSummaryVO> =>
  request.get({ url: '/member/points/summary', params: { memberId } })
export const getPointsLedger = (memberId: Id): Promise<any[]> =>
  request.get({ url: '/member/points/ledger', params: { memberId } })
export const adjustPoints = (data: { memberId: Id; delta: number; reason: string; idempotencyKey: string }) =>
  request.post({ url: '/member/points/adjust', data })

// ==================== 导入 ====================

export interface ImportBatchVO {
  id: Id
  fileName: string
  targetStoreId: Id
  currency: string
  status: string
  totalRows: number
  validRows: number
  errorRows: number
  duplicateRows: number
  existingRows: number
  importedRows: number
  failedRows: number
  totalPrincipal: number
  totalBonus: number
  precheckedAtUtc?: number
  confirmedAtUtc?: number
  finishedAtUtc?: number
  lastError?: string
}

export interface ImportReportVO {
  batch: ImportBatchVO
  problems: any[]
  unknownHeaders: string[]
}

/** 预检（当前门店为目标门店）：CSV 文本 */
export const precheckImport = (data: { fileName: string; csvText: string }): Promise<ImportReportVO> =>
  request.post({ url: '/member/import/precheck', data })
export const confirmImport = (batchId: Id): Promise<ImportBatchVO> =>
  request.post({ url: '/member/import/confirm', data: { batchId } })
/** 执行导入（断点续传，每次最多 maxRows 行；须在批次目标门店下调用） */
export const runImport = (batchId: Id, maxRows = 500): Promise<ImportBatchVO> =>
  request.post({ url: '/member/import/run', data: { batchId, maxRows } })
export const retryFailedImport = (batchId: Id): Promise<ImportBatchVO> =>
  request.post({ url: '/member/import/retry-failed', data: { batchId } })
export const cancelImport = (batchId: Id): Promise<ImportBatchVO> =>
  request.post({ url: '/member/import/cancel', data: { batchId } })
export const getImportReport = (batchId: Id): Promise<ImportReportVO> =>
  request.get({ url: '/member/import/get', params: { batchId } })
export const getImportRows = (batchId: Id, status?: string): Promise<any[]> =>
  request.get({ url: '/member/import/rows', params: { batchId, status } })
export const getImportBatchList = (): Promise<ImportBatchVO[]> => request.get({ url: '/member/import/list' })

export const CARD_STATUS: Record<string, string> = {
  ACTIVE: '有效',
  USED_UP: '已用完',
  REFUNDED: '已退卡',
  EXPIRED: '已过期'
}

export const CARD_LEDGER_TYPES: Record<string, string> = {
  PURCHASE: '购卡',
  IMPORT: '导入',
  REDEEM: '核销',
  RELEASE: '归还',
  REFUND: '退卡',
  EXPIRE: '过期'
}

export const POINTS_LEDGER_TYPES: Record<string, string> = {
  EARN: '消费获得',
  REDEEM: '抵现',
  RELEASE: '归还',
  EXCHANGE: '兑换',
  EXPIRE: '过期',
  IMPORT: '导入',
  ADJUST: '手工调整'
}

export const IMPORT_BATCH_STATUS: Record<string, string> = {
  PRECHECKED: '已预检',
  IMPORTING: '导入中',
  DONE: '已完成',
  CANCELLED: '已作废'
}

export const IMPORT_ROW_STATUS: Record<string, string> = {
  ERROR: '格式错误',
  DUPLICATE: '文件内重复',
  EXISTING: '本品牌已存在',
  VALID: '待导入',
  IMPORTING: '导入中',
  IMPORTED: '已导入',
  FAILED: '失败'
}

export const MEMBER_SOURCES: Record<string, string> = {
  FRONT_DESK: '前台开卡',
  MINI_APP: '小程序',
  GROUP_BUY: '团购',
  MIGRATION: '老系统导入'
}
