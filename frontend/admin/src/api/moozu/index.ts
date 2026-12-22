import request from '@/config/axios'

// moozu 门店、房态、营业、楼层地图接口。编号一律按字符串处理（后端雪花 ID 超出 JS 安全整数时序列化为字符串）。
// 门店级接口由 axios 拦截器自动带 store-id 请求头（见 src/config/axios/service.ts）。

export type Id = string

// ==================== 门店 ====================

export interface StoreVO {
  id: Id
  code: string
  name: string
  status: number
  timezone: string
  currency: string
}

/** 我可访问的门店（登录后选择门店） */
export const getMyStoreList = (): Promise<StoreVO[]> => request.get({ url: '/store/store/my-list' })

export interface FloorVO {
  id: Id
  floorNo: number
  name: string
  sort: number
}

export const getFloorList = (): Promise<FloorVO[]> => request.get({ url: '/store/room/floor-list' })

export interface RoomVO {
  id: Id
  floorId: Id
  roomNo: string
  name: string
  roomType: string
  seatCount: number
  status: number
}

export const getRoomList = (floorId?: Id): Promise<RoomVO[]> =>
  request.get({ url: '/store/room/list', params: { floorId } })

// ==================== 房态 ====================

export interface RoomStatusVO {
  roomId: Id
  roomNo: string
  roomName: string
  roomType: string
  seatCount: number
  floorId: Id
  floorNo?: number
  floorName?: string
  baseStatus: string
  overlays: string[]
  sessionId?: Id
  occupyingSessionId?: Id
  sessionStatus?: string
  billId?: Id
  guestCount?: number
  openedAt?: number
  openMinutes?: number
  estimatedDue?: number
  paidAmount?: number
  currency?: string
}

export interface StoreRoomStatusVO {
  serverTime: number
  overtimeMinutes: number
  settleStaleMinutes: number
  summary: Record<string, number>
  rooms: RoomStatusVO[]
}

export const getRoomStatus = (): Promise<StoreRoomStatusVO> =>
  request.get({ url: '/store/room-status/list', requestKey: 'moozu-room-status' })

// ==================== 营业（写操作都带幂等键，重试时复用） ====================

export const openSession = (data: { roomId: Id; guestCount: number; idempotencyKey: string }): Promise<Id> =>
  request.post({ url: '/trade/session/open', data })

export const transferSession = (data: { sessionId: Id; toRoomId: Id }) =>
  request.post({ url: '/trade/session/transfer', data })

export const mergeSession = (data: { targetSessionId: Id; sourceSessionId: Id }) =>
  request.post({ url: '/trade/session/merge', data })

export const cancelSession = (data: { sessionId: Id; reason?: string; idempotencyKey: string }) =>
  request.post({ url: '/trade/session/cancel', data })

export interface BillVO {
  id: Id
  sessionId: Id
  /** 营业日 yyyy-MM-dd */
  businessDate?: string
  status: string
  currency: string
  amountDue: number
  paidAmount: number
}

export interface BillItemVO {
  id: Id
  billId: Id
  seq: number
  itemType: string
  name: string
  quantity: number
  unitPrice: number
  amount: number
  reversesItemId?: Id
}

export interface PaymentVO {
  id: Id
  method: string
  amount: number
  status: string
  paidAtUtc?: number
}

export interface SessionDetailVO {
  session: { id: Id; status: string; guestCount: number; openedAtUtc: number; mergedIntoSessionId?: Id }
  occupancies: { id: Id; roomId: Id; roomType: string; startAtUtc: number; endAtUtc?: number }[]
  bill: BillVO
  items: BillItemVO[]
  payments: PaymentVO[]
}

export const getSession = (id: Id): Promise<SessionDetailVO> =>
  request.get({ url: '/trade/session/get', params: { id } })

export const addBillItem = (data: {
  sessionId: Id
  itemType: string
  name: string
  quantity: number
  unitPrice: number
  idempotencyKey: string
}) => request.post({ url: '/trade/bill/add-item', data })

export const voidBillItem = (data: { itemId: Id; idempotencyKey: string }) =>
  request.post({ url: '/trade/bill/void-item', data })

export const startSettle = (sessionId: Id): Promise<BillVO> =>
  request.post({ url: '/trade/bill/start-settle?sessionId=' + sessionId })

export const cancelSettle = (billId: Id) => request.post({ url: '/trade/bill/cancel-settle?billId=' + billId })

export const payBill = (data: {
  billId: Id
  method: string
  amount: number
  svAccountId?: Id
  idempotencyKey: string
}): Promise<PaymentVO> => request.post({ url: '/trade/bill/pay', data })

export const getSvAccount = (memberId: Id) => request.get({ url: '/trade/sv/account', params: { memberId } })

// ==================== 楼层地图 ====================

export interface MapElement {
  id: string
  type: string
  shape?: string
  x: number
  y: number
  width?: number
  height?: number
  rotation?: number
  points?: number[]
  label?: string
  roomId?: Id
  guide?: string
  staffOnly?: boolean
  staffNote?: string
  // 已发布版附带
  roomNo?: string
  roomName?: string
  roomType?: string
}

export interface FloorMapSummaryVO {
  floorId: Id
  floorNo: number
  floorName: string
  roomCount: number
  hasDraft: boolean
  draftRevision?: number
  draftBaseVersion?: number
  publishedVersion?: number
  publishedAtUtc?: number
}

export interface FloorMapDraftVO {
  id: Id
  floorId: Id
  version: number
  revision: number
  canvasWidth: number
  canvasHeight: number
  backgroundUrl?: string
  elements: MapElement[]
}

export interface PublishedFloorMapVO {
  audience: string
  floorId: Id
  floorNo: number
  floorName: string
  version: number
  publishedAt: number
  canvas: { width: number; height: number; backgroundUrl?: string }
  elements: MapElement[]
  locators: { code: string; name: string; x: number; y: number; headingDeg: number }[]
}

export const getFloorMapSummary = (): Promise<FloorMapSummaryVO[]> =>
  request.get({ url: '/store/floor-map/floor-list' })

export const getFloorMapDraft = (floorId: Id): Promise<FloorMapDraftVO | null> =>
  request.get({ url: '/store/floor-map/draft', params: { floorId } })

export const saveFloorMapDraft = (data: {
  floorId: Id
  revision?: number
  canvasWidth: number
  canvasHeight: number
  backgroundUrl?: string
  elements: MapElement[]
}): Promise<number> => request.put({ url: '/store/floor-map/save-draft', data })

export const generateFloorMapDraft = (data: { floorId?: Id; overwrite: boolean }): Promise<Id[]> =>
  request.post({ url: '/store/floor-map/generate-draft', data })

export const publishFloorMap = (floorId: Id): Promise<{ version: number; warnings: string[] }> =>
  request.post({ url: '/store/floor-map/publish?floorId=' + floorId })

export const getPublishedFloorMaps = (audience = 'STAFF'): Promise<PublishedFloorMapVO[]> =>
  request.get({ url: '/store/floor-map/published-list', params: { audience } })
