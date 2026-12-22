import request from '@/config/axios'
import type { Id } from './index'

// 包房服务（moozu-module-service，包 roomsvc）：点单菜单、门店菜单、点单 / 出品单、呼叫、存取酒、预订、企业挂账。

// ==================== 品牌菜单 ====================

export interface SvcCategoryVO {
  id: Id
  name: string
  sort: number
  status: number
}

export interface SvcSkuVO {
  id: Id
  productId: Id
  specName: string
  price: number
  currency: string
  sort: number
  status: number
}

export interface SvcProductViewVO {
  product: {
    id: Id
    categoryId: Id
    code: string
    name: string
    unit: string
    station: string
    imageUrl?: string
    description?: string
    sort: number
    status: number
  }
  skus: SvcSkuVO[]
}

export interface SvcSpecInput {
  specName: string
  price: number
  sort: number
  status: number
}

export const saveSvcCategory = (data: {
  id?: Id
  name: string
  sort: number
  status: number
}): Promise<SvcCategoryVO> => request.post({ url: '/service/menu/category/save', data })

export const listSvcCategories = (): Promise<SvcCategoryVO[]> =>
  request.get({ url: '/service/menu/category/list' })

export const saveSvcProduct = (data: {
  id?: Id
  categoryId: Id
  code: string
  name: string
  unit: string
  station: string
  imageUrl?: string
  description?: string
  sort: number
  status: number
  currency: string
  specs: SvcSpecInput[]
}): Promise<SvcProductViewVO> => request.post({ url: '/service/menu/product/save', data })

export const listSvcProducts = (): Promise<SvcProductViewVO[]> =>
  request.get({ url: '/service/menu/product/list' })

// ==================== 门店菜单 ====================

export interface SellableSkuVO {
  skuId: Id
  productId: Id
  categoryId: Id
  productName: string
  specName: string
  unit: string
  station: string
  imageUrl?: string
  price: number
  brandPrice: number
  currency: string
  soldOut: boolean
}

export interface MenuCategoryVO {
  categoryId: Id
  name: string
  items: SellableSkuVO[]
}

/** 门店可售菜单（品牌启用 ∩ 门店上架；含售罄） */
export const getStoreMenu = (): Promise<MenuCategoryVO[]> =>
  request.get({ url: '/service/store-menu' })

export const setStoreSku = (data: {
  skuId: Id
  onShelf?: boolean
  soldOut?: boolean
  priceOverride?: number
  clearPrice?: boolean
}) => request.post({ url: '/service/store-menu/set', data })

// ==================== 点单 / 出品单 ====================

export interface SvcOrderViewVO {
  order: {
    id: Id
    sessionId: Id
    roomId: Id
    channel: string
    status: string
    totalAmount: number
    currency: string
    businessDate: string
    placedAtUtc: number
    remark?: string
  }
  lines: {
    id: Id
    lineNo: number
    skuId: Id
    productName: string
    specName: string
    quantity: number
    unitPrice: number
    amount: number
    station: string
  }[]
  tickets: SvcTicketVO[]
}

export interface SvcTicketVO {
  id: Id
  orderId: Id
  roomId: Id
  station: string
  content: string
  status: string
  printerRef?: string
  createdAtUtc: number
  printedAtUtc?: number
  doneAtUtc?: number
}

export const placeSvcOrder = (data: {
  sessionId: Id
  lines: { skuId: Id; quantity: number }[]
  remark?: string
  idempotencyKey: string
}): Promise<SvcOrderViewVO> => request.post({ url: '/service/order/place', data })

export const listSvcOrdersBySession = (sessionId: Id): Promise<SvcOrderViewVO[]> =>
  request.get({ url: '/service/order/list-by-session', params: { sessionId } })

export const listSvcTickets = (station?: string, includeDone = false): Promise<SvcTicketVO[]> =>
  request.get({
    url: '/service/ticket/list',
    params: { station: station || undefined, includeDone }
  })

export const markTicketPrinted = (id: Id, ref?: string) =>
  request.post({
    url: `/service/ticket/printed?id=${id}` + (ref ? '&ref=' + encodeURIComponent(ref) : '')
  })

export const markTicketDone = (id: Id) => request.post({ url: '/service/ticket/done?id=' + id })

// ==================== 呼叫 ====================

export interface SvcCallVO {
  id: Id
  sessionId: Id
  roomId: Id
  callType: string
  note?: string
  channel: string
  status: string
  timedOut: boolean
  businessDate: string
  createdAtUtc: number
  acceptedAtUtc?: number
  doneAtUtc?: number
}

export const createSvcCall = (data: {
  sessionId: Id
  callType: string
  note?: string
}): Promise<SvcCallVO> => request.post({ url: '/service/call/create', data })

export const listActiveCalls = (): Promise<SvcCallVO[]> =>
  request.get({ url: '/service/call/active' })

export const listCalls = (businessDate: string): Promise<SvcCallVO[]> =>
  request.get({ url: '/service/call/list', params: { businessDate } })

export const acceptCall = (id: Id) => request.post({ url: '/service/call/accept?id=' + id })

export const doneCall = (id: Id) => request.post({ url: '/service/call/done?id=' + id })

// ==================== 存取酒 ====================

export interface WineVO {
  wine: {
    id: Id
    depositNo: string
    memberId?: Id
    productName: string
    unit: string
    quantity: number
    remaining: number
    expireDate: string
    photoUrl?: string
    status: string
    businessDate: string
    depositedAtUtc: number
    remark?: string
  }
  mobileMasked?: string
  logs: WineLogVO[]
}

export interface WineLogVO {
  id: Id
  wineId: Id
  action: string
  quantity: number
  remainingAfter: number
  sessionId?: Id
  businessDate: string
  occurredAtUtc: number
  detail?: string
}

export const depositWine = (data: {
  memberId?: Id
  countryCode?: string
  mobile?: string
  productName: string
  unit: string
  quantity: number
  expireDate?: string
  remark?: string
  idempotencyKey: string
}): Promise<WineVO> => request.post({ url: '/service/wine/deposit', data })

export const takeWine = (data: {
  wineId: Id
  quantity: number
  sessionId?: Id
  idempotencyKey: string
}): Promise<WineVO> => request.post({ url: '/service/wine/take', data })

export const extendWine = (data: { wineId: Id; expireDate: string }): Promise<WineVO> =>
  request.post({ url: '/service/wine/extend', data })

export const disposeWine = (data: { wineId: Id; reason: string }): Promise<WineVO> =>
  request.post({ url: '/service/wine/dispose', data })

export const processExpiredWine = (): Promise<number> =>
  request.post({ url: '/service/wine/process-expired' })

export const searchWine = (params: {
  memberId?: Id
  countryCode?: string
  mobile?: string
  status?: string
}): Promise<WineVO[]> => request.get({ url: '/service/wine/search', params })

export const getWineLedger = (businessDate: string): Promise<WineLogVO[]> =>
  request.get({ url: '/service/wine/ledger', params: { businessDate } })

// ==================== 预订 ====================

export interface ReservationViewVO {
  reservation: {
    id: Id
    reservationNo: string
    roomId?: Id
    roomType?: string
    memberId?: Id
    guestName: string
    guestCount: number
    businessDate: string
    startUtc: number
    endUtc: number
    holdUntilUtc: number
    status: string
    depositAmount: number
    currency: string
    depositStatus: string
    depositMethod?: string
    depositPaymentRef?: string
    /** STAFF 店员登记 / MINI_APP 顾客小程序自助 */
    source?: string
    /** 包房由系统到店前自动分配 */
    roomAutoAssigned?: boolean
    sessionId?: Id
    releaseReason?: string
    remark?: string
  }
  roomNo?: string
  mobileMasked?: string
  startLocal: string
  endLocal: string
}

export const createReservation = (data: {
  roomId?: Id
  roomType?: string
  startLocal: string
  endLocal: string
  guestName: string
  guestCount: number
  countryCode?: string
  mobile?: string
  memberId?: Id
  depositAmount: number
  remark?: string
  idempotencyKey: string
}): Promise<ReservationViewVO> => request.post({ url: '/service/reservation/create', data })

export const arriveReservation = (data: {
  reservationId: Id
  roomId?: Id
  guestCount?: number
}): Promise<ReservationViewVO> => request.post({ url: '/service/reservation/arrive', data })

export const cancelReservation = (data: {
  reservationId: Id
  reason: string
  refundDeposit: boolean
}): Promise<ReservationViewVO> => request.post({ url: '/service/reservation/cancel', data })

export const collectReservationDeposit = (data: {
  reservationId: Id
  method: string
}): Promise<{ reservation: ReservationViewVO; paymentRef?: string; payUrl?: string }> =>
  request.post({ url: '/service/reservation/deposit/collect', data })

export const applyReservationDeposit = (data: {
  reservationId: Id
  billId: Id
  idempotencyKey: string
}) => request.post({ url: '/service/reservation/deposit/apply', data })

export const listReservations = (params: {
  businessDate?: string
  status?: string
  countryCode?: string
  mobile?: string
}): Promise<ReservationViewVO[]> => request.get({ url: '/service/reservation/list', params })

/** 手动标记爽约：必填原因；未过保留时间需 force（经理权限）；定金按门店配置没收或退回 */
export const markReservationNoShow = (data: {
  reservationId: Id
  reason: string
  force?: boolean
}): Promise<ReservationViewVO> => request.post({ url: '/service/reservation/no-show', data })

export interface ReservationAuditVO {
  id: Id
  reservationId: Id
  reservationNo: string
  action: string
  forced: boolean
  reason: string
  statusBefore: string
  depositStatusBefore?: string
  depositStatusAfter?: string
  depositAmount: number
  businessDate: string
  occurredAtUtc: number
  operatorUserId?: Id
}

export const listReservationAudits = (params: {
  reservationId?: Id
  businessDate?: string
}): Promise<ReservationAuditVO[]> => request.get({ url: '/service/reservation/audit/list', params })

export const getNoShowCount = (mobile: string, countryCode?: string): Promise<number> =>
  request.get({ url: '/service/reservation/no-show-count', params: { mobile, countryCode } })

/** 爽约次数：本店 + 本品牌所有门店（按全局账号统计） */
export interface NoShowStatsVO {
  storeCount: number
  brandCount: number
}
export const getNoShowStats = (mobile: string, countryCode?: string): Promise<NoShowStatsVO> =>
  request.get({ url: '/service/reservation/no-show-stats', params: { mobile, countryCode } })

// ==================== 企业挂账 ====================

export interface CorpCustomerViewVO {
  customer: {
    id: Id
    code: string
    name: string
    creditLimit: number
    usedAmount: number
    currency: string
    termDays: number
    contactName?: string
    status: number
    remark?: string
  }
  available: number
  contactMobileMasked?: string
  signers: { id: Id; name: string; mobileMasked?: string; status: number }[]
}

export interface CorpChargeVO {
  id: Id
  customerId: Id
  signerId?: Id
  occurredStoreId: Id
  billId: Id
  amount: number
  settledAmount: number
  currency: string
  businessDate: string
  chargedAtUtc: number
  statementId?: Id
}

export interface CorpStatementVO {
  id: Id
  customerId: Id
  period: string
  periodStart: string
  periodEnd: string
  chargeCount: number
  chargeAmount: number
  settledAmount: number
  currency: string
  dueDate: string
  status: string
  generatedAtUtc: number
}

export const saveCorpCustomer = (data: {
  id?: Id
  code: string
  name: string
  creditLimit: number
  currency: string
  termDays: number
  contactName?: string
  contactCountryCode?: string
  contactMobile?: string
  status: number
  remark?: string
}): Promise<CorpCustomerViewVO> => request.post({ url: '/service/corp/customer/save', data })

export const listCorpCustomers = (): Promise<CorpCustomerViewVO[]> =>
  request.get({ url: '/service/corp/customer/list' })

export const getCorpCustomer = (id: Id): Promise<CorpCustomerViewVO> =>
  request.get({ url: '/service/corp/customer/get', params: { id } })

export const saveCorpSigner = (data: {
  id?: Id
  customerId: Id
  name: string
  countryCode?: string
  mobile?: string
  status: number
}) => request.post({ url: '/service/corp/signer/save', data })

export const listCorpCharges = (
  customerId: Id,
  from?: string,
  to?: string
): Promise<CorpChargeVO[]> =>
  request.get({ url: '/service/corp/charge/list', params: { customerId, from, to } })

export const generateCorpStatement = (
  customerId: Id,
  period: string
): Promise<{ statement: CorpStatementVO; charges: CorpChargeVO[] }> =>
  request.post({
    url: `/service/corp/statement/generate?customerId=${customerId}&period=${period}`
  })

export const listCorpStatements = (customerId: Id): Promise<CorpStatementVO[]> =>
  request.get({ url: '/service/corp/statement/list', params: { customerId } })

export const getCorpStatement = (
  id: Id
): Promise<{ statement: CorpStatementVO; charges: CorpChargeVO[] }> =>
  request.get({ url: '/service/corp/statement/get', params: { id } })

export const repayCorp = (data: {
  customerId: Id
  amount: number
  method: string
  reference?: string
  remark?: string
  idempotencyKey: string
}) => request.post({ url: '/service/corp/repay', data })

export const listCorpRepayments = (customerId: Id): Promise<any[]> =>
  request.get({ url: '/service/corp/repayment/list', params: { customerId } })

/** 收银台：企业挂账收款（账单须在结账中） */
export const chargeCorpBill = (data: {
  billId: Id
  customerId: Id
  signerId?: Id
  amount: number
  idempotencyKey: string
}) => request.post({ url: '/service/corp/charge-bill', data })

/** 顾客自助预订入口（品牌级）：H5 链接（未配置 H5 地址时为空）、小程序页面路径 */
export const getReservationEntry = (): Promise<{ h5Url?: string; miniPath: string }> =>
  request.get({ url: '/app/reservation/entry' })
