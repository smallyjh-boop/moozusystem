import request from '@/config/axios'

// 钟房：服务项目、技师档案（品牌级）；排钟、看板、钟单、加钟、提成、审计（门店级，自动带 store-id）。
// 接口见 backend/moozu-module-clock 的 ClockCatalogController / ClockController。

export type Id = string

export interface ServiceItemVO {
  id?: Id
  code: string
  name: string
  category: string
  durationMinutes: number
  /** 最小货币单位 */
  price: number
  currency: string
  commissionRuleId?: string
  /** 0 启用 1 停用 */
  status?: number
  sort?: number
}

export interface TechnicianVO {
  id?: Id
  userId: Id
  techNo: string
  name: string
  level: string
  status?: number
}

export interface TechnicianView {
  technician: TechnicianVO
  skillItemIds: Id[]
}

export const getItemList = (): Promise<ServiceItemVO[]> => request.get({ url: '/clock/item/list' })
export const saveItem = (data: ServiceItemVO): Promise<ServiceItemVO> => request.post({ url: '/clock/item/save', data })

export const getTechnicianList = (): Promise<TechnicianView[]> => request.get({ url: '/clock/technician/list' })
export const saveTechnician = (data: TechnicianVO & { skillItemIds: Id[] }): Promise<TechnicianView> =>
  request.post({ url: '/clock/technician/save', data })

// ==================== 看板 / 排钟 ====================

export interface CurrentClockVO {
  orderId: Id
  sessionId: Id
  roomId: Id
  roomNo?: string
  roomName?: string
  seatId: Id
  itemName: string
  status: string
  dispatchType: string
  extensionUnits: number
  dispatchedAtUtc?: number
  startedAtUtc?: number
  plannedEndAtUtc?: number
  /** 剩余秒数（未上钟为空；超时为负） */
  remainingSeconds?: number | null
  pendingExtension: boolean
}

export interface BoardEntryVO {
  technicianId: Id
  techNo: string
  name: string
  level: string
  /** IDLE / BUSY / RESTING / OFF */
  workStatus: string
  queuePosition?: number | null
  queueAtUtc?: number
  lastEndAtUtc?: number
  currentClock?: CurrentClockVO | null
}

export const getBoard = (): Promise<BoardEntryVO[]> => request.get({ url: '/clock/board', requestKey: 'moozu-clock-board' })
export const setWorkStatus = (data: { technicianId: Id; workStatus: string }) =>
  request.post({ url: '/clock/rotation/work-status', data })

// ==================== 钟单 ====================

export interface ClockOrderVO {
  id: Id
  sessionId: Id
  roomId: Id
  seatId: Id
  technicianId: Id
  itemId: Id
  itemName: string
  itemPrice: number
  currency: string
  durationMinutes: number
  dispatchType: string
  status: string
  extensionUnits: number
  businessDate: any
  dispatchedAtUtc?: number
  startedAtUtc?: number
  plannedEndAtUtc?: number
  finishedAtUtc?: number
  cancelledAtUtc?: number
  actualMinutes?: number
  billedUnits?: number
  billAmount?: number
  cancelReason?: string
}

export interface SeatVO {
  id: Id
  roomId: Id
  seatNo: string
  name?: string
}

export const getSessionSeats = (sessionId: Id): Promise<SeatVO[]> =>
  request.get({ url: '/clock/session/seats', params: { sessionId } })
export const getOrderList = (sessionId: Id): Promise<ClockOrderVO[]> =>
  request.get({ url: '/clock/order/list', params: { sessionId } })
/** 钟单分页项（当前门店）：钟单字段 + 技师工号 / 姓名、房号 */
export interface ClockOrderPageItemVO extends ClockOrderVO {
  roomNo?: string
  techNo?: string
  technicianName?: string
}

/** 钟单分页（当前门店）：营业日区间（只填一个即单日）、技师、状态（ACTIVE = 进行中）、包房 */
export const getOrderPage = (params: {
  pageNo: number
  pageSize: number
  businessDateFrom?: string
  businessDateTo?: string
  technicianId?: Id
  status?: string
  roomId?: Id
}): Promise<{ list: ClockOrderPageItemVO[]; total: number }> => request.get({ url: '/clock/order/page', params })

export const getOrder = (id: Id): Promise<{ order: ClockOrderVO; extensions: any[]; commission: any; audits: any[] }> =>
  request.get({ url: '/clock/order/get', params: { id } })
/** 派钟：不带 technicianId 为轮钟，带则为点钟 */
export const dispatchOrder = (data: {
  sessionId: Id
  seatId: Id
  itemId: Id
  technicianId?: Id
  idempotencyKey: string
}): Promise<ClockOrderVO> => request.post({ url: '/clock/order/dispatch', data })
export const startOrder = (orderId: Id): Promise<ClockOrderVO> =>
  request.post({ url: '/clock/order/start?orderId=' + orderId })
export const finishOrder = (orderId: Id): Promise<ClockOrderVO> =>
  request.post({ url: '/clock/order/finish?orderId=' + orderId })
export const cancelOrder = (data: { orderId: Id; reason?: string }): Promise<ClockOrderVO> =>
  request.post({ url: '/clock/order/cancel', data })
export const requestExtension = (data: {
  orderId: Id
  units: number
  idempotencyKey: string
}): Promise<{ extension: any; token?: string; applied: boolean }> =>
  request.post({ url: '/clock/extension/request', data })
export const cancelExtension = (extensionId: Id) =>
  request.post({ url: '/clock/extension/cancel?extensionId=' + extensionId })

// ==================== 提成 / 审计 ====================

export const getCommissionList = (businessDate: string): Promise<any[]> =>
  request.get({ url: '/clock/commission/list', params: { businessDate } })
export const getPerformance = (params: { technicianId: Id; from: string; to: string }): Promise<any> =>
  request.get({ url: '/clock/commission/performance', params })
export const getClockAuditList = (businessDate: string): Promise<any[]> =>
  request.get({ url: '/clock/audit/list', params: { businessDate } })

export const WORK_STATUS: Record<string, { label: string; type: 'success' | 'primary' | 'warning' | 'info' }> = {
  IDLE: { label: '空闲排队', type: 'success' },
  BUSY: { label: '上钟中', type: 'primary' },
  RESTING: { label: '休息', type: 'warning' },
  OFF: { label: '下班', type: 'info' }
}

export const ORDER_STATUS: Record<string, string> = {
  DISPATCHED: '已派钟',
  IN_SERVICE: '上钟中',
  FINISHED: '已下钟',
  CANCELLED: '已退钟'
}

export const DISPATCH_TYPES: Record<string, string> = { ROTATION: '轮钟', REQUESTED: '点钟' }

export const CLOCK_AUDIT_EVENTS: Record<string, string> = {
  EXTENSION_REQUESTED: '发起加钟',
  EXTENSION_CONFIRMED: '加钟已确认',
  EXTENSION_EXPIRED: '加钟超时作废',
  EXTENSION_CANCELLED: '加钟撤回',
  ORDER_CANCELLED: '退钟',
  ORDER_CANCELLED_OVERRIDE: '授权退钟',
  OVERTIME_UNCONFIRMED: '超时未确认',
  EARLY_FINISH: '提前下钟'
}

// ==================== 技师自助（登录用户本人，接口 /clock/tech/*，需技师档案） ====================

export interface TechMyStatusVO {
  technicianId: Id
  techNo: string
  /** IDLE / BUSY / RESTING / OFF */
  workStatus: string
  /** 空闲排队时的位置（从 1 开始） */
  queuePosition?: number | null
  /** 当前空闲排队人数 */
  idleCount: number
  currentClock?: CurrentClockVO | null
}

export interface TechPerformanceVO {
  from: any
  to: any
  clocks: number
  requestedClocks: number
  itemAmount: number
  commission: number
  currency: string
}

export const getTechMy = (): Promise<TechMyStatusVO> => request.get({ url: '/clock/tech/my' })
export const getTechPerformance = (): Promise<{ today: TechPerformanceVO; month: TechPerformanceVO }> =>
  request.get({ url: '/clock/tech/performance' })
/** IDLE 上班签到 / 休息回来；RESTING 休息；OFF 下班 */
export const setTechWorkStatus = (workStatus: string) =>
  request.post({ url: '/clock/tech/work-status', data: { workStatus } })
export const techReportStart = (orderId: Id): Promise<ClockOrderVO> =>
  request.post({ url: '/clock/tech/report-start?orderId=' + orderId })
export const techReportFinish = (orderId: Id): Promise<ClockOrderVO> =>
  request.post({ url: '/clock/tech/report-finish?orderId=' + orderId })
export const techRequestExtension = (data: {
  orderId: Id
  units: number
  idempotencyKey: string
}): Promise<{ extension: any; token?: string; applied: boolean }> =>
  request.post({ url: '/clock/tech/request-extension', data })
