import request from '@/config/axios'
import type { Id } from './index'

// 收银补全（moozu-module-pay）：支付单、团购、退款、通道对账、交班、子商户、小票打印、收银审计。
// 门店级接口由 axios 拦截器自动带 store-id；写操作带幂等键（调用方用 IdempotentAction 复用）。

export interface PayOrderVO {
  id: Id
  orderNo: string
  /** 业务收款（预订定金）没有账单 */
  billId?: Id
  /** BILL / RSV_DEPOSIT */
  bizType?: string
  bizId?: Id
  /** 业务收款整笔退款：空 / PROCESSING / SUCCESS */
  refundStatus?: string
  channel: string
  payMode: string
  amount: number
  currency: string
  status: string
  applyStatus?: string
  subMchId?: string
  channelTradeNo?: string
  codeUrl?: string
  billPaymentId?: Id
  businessDate?: string
  successAtUtc?: number
  notifyCount?: number
  lastSyncAtUtc?: number
  failReason?: string
  autoRefundNo?: string
  createdAtUtc?: number
}

/** 按营业日分页查询的公共参数 */
export interface PageQuery {
  businessDate: string
  status?: string
  pageNo?: number
  pageSize?: number
}

export interface PageVO<T> {
  list: T[]
  total: number
}

export const pageOrders = (params: PageQuery & { channel?: string }): Promise<PageVO<PayOrderVO>> =>
  request.get({ url: '/pay/order/page', params })

/** 账单列表行（交易 /trade/bill/page） */
export interface BillRowVO {
  id: Id
  sessionId: Id
  businessDate: string
  currency: string
  status: string
  amountDue: number
  paidAmount: number
  settleStartedAtUtc?: number
  paidAtUtc?: number
  roomId?: Id
  roomNo?: string
  roomName?: string
  sessionStatus?: string
  memberId?: Id
  openedAtUtc?: number
  mergedIntoSessionId?: Id
}

/** 本店按营业日列账单（可选状态、包房） */
export const pageBills = (params: PageQuery & { roomId?: Id }): Promise<PageVO<BillRowVO>> =>
  request.get({ url: '/trade/bill/page', params })

export interface PayOrderDetailVO {
  order: PayOrderVO
  notifyLogs: {
    id: Id
    channel: string
    bodySha256: string
    verified: boolean
    result: string
    receivedAtUtc: number
  }[]
  profitShares: {
    id: Id
    shareNo: string
    receiver: string
    amount: number
    status: string
    description?: string
  }[]
}

export const createPayOrder = (data: {
  billId: Id
  channel: string
  payMode: string
  amount: number
  authCode?: string
  idempotencyKey: string
}): Promise<PayOrderVO> => request.post({ url: '/pay/order/create', data })

export const syncPayOrder = (orderNo: string): Promise<PayOrderVO> =>
  request.post({ url: '/pay/order/sync?orderNo=' + encodeURIComponent(orderNo) })

export const syncPendingPay = (): Promise<{ orders: number; refunds: number; groupons: number }> =>
  request.post({ url: '/pay/order/sync-pending' })

export const closePayOrder = (orderNo: string): Promise<PayOrderVO> =>
  request.post({ url: '/pay/order/close?orderNo=' + encodeURIComponent(orderNo) })

export const getPayOrder = (orderNo: string): Promise<PayOrderDetailVO> =>
  request.get({ url: '/pay/order/get', params: { orderNo } })

export const listPayOrdersByBill = (billId: Id): Promise<PayOrderVO[]> =>
  request.get({ url: '/pay/order/list-by-bill', params: { billId } })

// ==================== 团购 ====================

export interface GrouponCouponInfo {
  platform: string
  code: string
  status: string
  dealId?: string
  dealName?: string
  amount?: number
  [k: string]: any
}

export interface GrouponVO {
  id: Id
  platform: string
  couponCode: string
  billId: Id
  dealName?: string
  amount: number
  status: string
  subMchId?: string
  billPaymentId?: Id
  businessDate?: string
  failReason?: string
  redeemedAtUtc?: number
  revokedAtUtc?: number
}

export const prepareGroupon = (data: {
  platform: string
  code: string
}): Promise<GrouponCouponInfo> => request.post({ url: '/pay/groupon/prepare', data })

export const redeemGroupon = (data: {
  billId: Id
  platform: string
  code: string
  idempotencyKey: string
}): Promise<GrouponVO> => request.post({ url: '/pay/groupon/redeem', data })

export const revokeGroupon = (data: { grouponId: Id; reason: string; idempotencyKey: string }) =>
  request.post({ url: '/pay/groupon/revoke', data })

export const listGrouponsByBill = (billId: Id): Promise<GrouponVO[]> =>
  request.get({ url: '/pay/groupon/list-by-bill', params: { billId } })

export const pageGroupons = (
  params: PageQuery & { platform?: string }
): Promise<PageVO<GrouponVO>> => request.get({ url: '/pay/groupon/page', params })

// ==================== 退款 ====================

export interface RefundVO {
  id: Id
  refundNo: string
  billId: Id
  paymentId: Id
  method: string
  amount: number
  refundMode: string
  status: string
  reason: string
  failReason?: string
  businessDate?: string
  refundedAtUtc?: number
  createdAtUtc?: number
}

export interface RefundableVO {
  id?: Id
  paymentId: Id
  billId: Id
  method: string
  paidAmount: number
  refundedAmount: number
}

export const createRefund = (data: {
  billId: Id
  paymentId?: Id
  amount?: number
  reason: string
  idempotencyKey: string
}): Promise<RefundVO[]> => request.post({ url: '/pay/refund/create', data })

export const pageRefunds = (params: PageQuery & { method?: string }): Promise<PageVO<RefundVO>> =>
  request.get({ url: '/pay/refund/page', params })

/** 账单每笔收款的可退余额：后端按收款记录即时计算，从未退过款的收款也会返回（id 为空） */
export const listRefundable = (billId: Id): Promise<RefundableVO[]> =>
  request.get({ url: '/pay/refund/refundable', params: { billId } })

export const listRefundsByBill = (
  billId: Id
): Promise<{ refunds: RefundVO[]; refundable: RefundableVO[] }> =>
  request.get({ url: '/pay/refund/list-by-bill', params: { billId } })

// ==================== 通道对账 / 审计 ====================

export interface StatementReportVO {
  channel: string
  businessDate: string
  subMchId?: string
  platformLines: number
  platformAmount: number
  localLines: number
  localAmount: number
  balanced: boolean
  diffs: {
    type: string
    kind: string
    refNo: string
    subNo?: string
    platformAmount?: number
    localAmount?: number
  }[]
  /** 拉取的通道账单自然日（营业日跨零点时为相邻两天） */
  statementDates?: string[]
  /** 通道账单里属于相邻营业日（跨零点）而不计入本营业日的行数 */
  crossDayExcluded?: number
}

export const getPayStatement = (
  channel: string,
  businessDate: string
): Promise<StatementReportVO> =>
  request.get({ url: '/pay/reconcile/statement', params: { channel, businessDate } })

export const listPayAudits = (action?: string): Promise<any[]> =>
  request.get({ url: '/pay/audit/list', params: { action: action || undefined } })

// ==================== 交班 ====================

export interface MethodLine {
  method: string
  name: string
  payCount: number
  collected: number
  refundCount: number
  refunded: number
  net: number
}

export interface ShiftVO {
  id: Id
  cashierUserId: Id
  cashierName: string
  status: string
  businessDate: string
  currency: string
  openingFloat: number
  expectedCash?: number
  countedCash?: number
  cashDiff?: number
  diffReason?: string
  openedAtUtc: number
  closedAtUtc?: number
}

export interface ShiftViewVO {
  shift: ShiftVO
  summary: {
    methods: MethodLine[]
    collectedTotal: number
    refundedTotal: number
    netTotal: number
    openingFloat: number
    cashNet: number
    expectedCash: number
  }
}

export interface ShiftDailyVO {
  businessDate: string
  shifts: ShiftViewVO[]
  shiftTotals: MethodLine[]
  dayTotals: MethodLine[]
  uncoveredPayments: string[]
  uncoveredAmount: number
  consistent: boolean
  reconcileBalanced: boolean
  reconcileMismatches: string[]
}

export const openShift = (openingFloat: number): Promise<ShiftVO> =>
  request.post({ url: '/pay/shift/open', data: { openingFloat } })

export const getCurrentShift = (): Promise<ShiftViewVO | null> =>
  request.get({ url: '/pay/shift/current' })

export const getShift = (id: Id): Promise<ShiftViewVO> =>
  request.get({ url: '/pay/shift/get', params: { id } })

export const closeShift = (data: {
  shiftId: Id
  countedCash: number
  diffReason?: string
}): Promise<ShiftViewVO> => request.post({ url: '/pay/shift/close', data })

export const adjustShiftCash = (data: {
  shiftId: Id
  countedCash: number
  reason: string
}): Promise<ShiftVO> => request.post({ url: '/pay/shift/adjust-cash', data })

export const listShifts = (businessDate: string): Promise<ShiftVO[]> =>
  request.get({ url: '/pay/shift/list', params: { businessDate } })

export const getShiftDaily = (businessDate: string): Promise<ShiftDailyVO> =>
  request.get({ url: '/pay/shift/daily', params: { businessDate } })

// ==================== 子商户 ====================

export interface MerchantVO {
  id: Id
  channel: string
  scopeStoreId: Id
  subMchId: string
  subAppId?: string
  hasSecret: boolean
  secretHint?: string
  status: number
  remark?: string
}

export const listMerchants = (): Promise<MerchantVO[]> => request.get({ url: '/pay/merchant/list' })

export const saveMerchant = (data: {
  channel: string
  scopeStoreId: Id | number
  subMchId: string
  subAppId?: string
  secret?: string
  status: number
  remark?: string
}): Promise<MerchantVO> => request.post({ url: '/pay/merchant/save', data })

// ==================== 小票打印 ====================

export interface PrintTemplateVO {
  templateType: string
  content: string
  custom: boolean
}

export interface PrintRenderedVO {
  templateType: string
  refId: Id
  title: string
  lines: string[]
}

export interface PrintJobVO {
  id: Id
  templateType: string
  refId: Id
  deviceId?: Id
  msgId?: string
  status: string
  content?: string
  sendCount?: number
  resultDetail?: string
  createdAtUtc?: number
  doneAtUtc?: number
}

export const listPrintTemplates = (): Promise<PrintTemplateVO[]> =>
  request.get({ url: '/pay/print/template/list' })

export const savePrintTemplate = (data: {
  templateType: string
  content: string
}): Promise<PrintTemplateVO> => request.post({ url: '/pay/print/template/save', data })

export const previewPrint = (templateType: string, refId: Id): Promise<PrintRenderedVO> =>
  request.get({ url: '/pay/print/preview', params: { templateType, refId } })

export const printReceipt = (data: {
  templateType: string
  refId: Id
  deviceId?: Id
}): Promise<PrintJobVO> => request.post({ url: '/pay/print/print', data })

export const resendPrint = (jobId: Id): Promise<PrintJobVO> =>
  request.post({ url: '/pay/print/resend?jobId=' + jobId })

export const getPrintJob = (id: Id): Promise<PrintJobVO> =>
  request.get({ url: '/pay/print/job/get', params: { id } })

// ==================== 模拟平台调试接口（仅 moozu.debug.pay-mock-enabled=true、平台超管） ====================

export const debugMockPaySuccess = (data: {
  tenantId: Id
  storeId: Id
  orderNo: string
  deliver?: boolean
}): Promise<Record<string, any>> => request.post({ url: '/pay/debug/mock/pay-success', data })

export const debugIssueGroupon = (data: {
  platform: string
  subMchId: string
  dealName: string
  amount: number
  count?: number
}): Promise<string[]> => request.post({ url: '/pay/debug/mock/groupon/issue', data })
