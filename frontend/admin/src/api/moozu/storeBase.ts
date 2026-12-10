import request from '@/config/axios'

// 门店基础资料：经营主体、门店（开店向导）、楼层、包房、门店员工、配置项。
// 接口见 backend/moozu-module-store 的 LegalEntityController / StoreController / RoomController /
// StoreStaffController / StoreConfigController。编号一律按字符串处理。

export type Id = string

// ==================== 经营主体（品牌级） ====================

export interface LegalEntityVO {
  id?: Id
  name: string
  /** 主体类型：1 企业 2 个体工商户（后端只校验非空） */
  entityType: number
  creditCode?: string
  countryCode?: string
  merchantNo?: string
  status?: number
}

export const getLegalEntityList = (): Promise<LegalEntityVO[]> => request.get({ url: '/store/legal-entity/list' })
export const saveLegalEntity = (data: LegalEntityVO): Promise<Id> =>
  request.post({ url: '/store/legal-entity/save', data })
/** 启用 / 停用（0 正常 1 停用）：停用后不能开新店，已有门店照常营业 */
export const updateLegalEntityStatus = (id: Id, status: number) =>
  request.put({ url: '/store/legal-entity/update-status', data: { id, status } })
/** 删除：有门店在用时后端拒绝（只能停用） */
export const deleteLegalEntity = (id: Id) => request.delete({ url: '/store/legal-entity/delete', params: { id } })

// ==================== 门店 ====================

export interface StoreDetailVO {
  id: Id
  legalEntityId: Id
  code: string
  name: string
  status: number
  countryCode: string
  timezone: string
  currency: string
  locale: string
  businessDayCutover: any
  roomQuota?: number
  roomPricingRuleId?: string
  address?: string
  contactPhone?: string
}

export interface StoreSetupReq {
  legalEntityId: Id
  code: string
  name: string
  countryCode?: string
  timezone: string
  currency: string
  locale?: string
  businessDayCutover?: string
  roomQuota?: number
  address?: string
  contactPhone?: string
  roomNoPattern?: string
  floors: { floorNo: number; name?: string; roomGroups: { roomType: string; count: number; seatCount?: number }[] }[]
}

export interface StoreUpdateReq {
  id: Id
  name: string
  status?: number
  timezone?: string
  locale?: string
  businessDayCutover?: string
  roomQuota?: number
  roomPricingRuleId?: string
  address?: string
  contactPhone?: string
}

/** 开店向导：一次建门店 + 楼层 + 包房 + 客位 */
export const setupStore = (data: StoreSetupReq): Promise<Id> => request.post({ url: '/store/store/setup', data })
export const updateStore = (data: StoreUpdateReq) => request.put({ url: '/store/store/update', data })
export const getStore = (id: Id): Promise<StoreDetailVO> => request.get({ url: '/store/store/get', params: { id } })

/** 品牌门店列表项（只含我可访问的门店） */
export interface StoreBrandVO {
  id: Id
  legalEntityId: Id
  legalEntityName?: string
  code: string
  name: string
  status: number
  countryCode: string
  timezone: string
  currency: string
  businessDayCutover: any
  roomQuota?: number
  address?: string
  contactPhone?: string
  createTime?: number
  roomCount: number
  disabledRoomCount: number
  seatCount: number
}

export const getBrandStoreList = (params: { keyword?: string; status?: number; legalEntityId?: Id }): Promise<StoreBrandVO[]> =>
  request.get({ url: '/store/store/list', params })

// ==================== 楼层 / 包房（门店级，自动带 store-id） ====================

export interface FloorVO {
  id: Id
  floorNo: number
  name: string
  sort: number
}

export interface RoomVO {
  id?: Id
  floorId: Id
  areaId?: Id
  roomNo: string
  name?: string
  roomType: string
  seatCount?: number
  /** 0 正常 1 停用 */
  status?: number
  sort?: number
}

export const getFloorList = (): Promise<FloorVO[]> => request.get({ url: '/store/room/floor-list' })
export const createFloor = (data: { floorNo: number; name?: string; sort?: number }): Promise<Id> =>
  request.post({ url: '/store/room/floor-create', data })
export const updateFloor = (data: { id: Id; floorNo: number; name?: string; sort?: number }) =>
  request.put({ url: '/store/room/floor-update', data })
/** 删除楼层：楼层下还有包房时后端拒绝 */
export const deleteFloor = (id: Id) => request.delete({ url: '/store/room/floor-delete', params: { id } })
export const getRoomList = (floorId?: Id): Promise<RoomVO[]> =>
  request.get({ url: '/store/room/list', params: { floorId } })
export const createRoom = (data: RoomVO): Promise<Id> => request.post({ url: '/store/room/create', data })
/** 批量新增：一次事务，房号冲突整体失败（一间都不建），一次最多 200 间 */
export const batchCreateRooms = (rooms: RoomVO[]): Promise<Id[]> =>
  request.post({ url: '/store/room/batch-create', data: { rooms } })
/** 修改包房：seatCount 与现有客位数不同时增减客位（减少从最大号删起，在用的客位不能删） */
export const updateRoom = (data: RoomVO) => request.put({ url: '/store/room/update', data })
export const deleteRoom = (id: Id) => request.delete({ url: '/store/room/delete', params: { id } })

// ==================== 客位（门店级） ====================

export interface SeatVO {
  id: Id
  roomId: Id
  seatNo: number
  name: string
}

/** 客位列表：不传 roomId 返回本店全部客位 */
export const getSeatList = (roomId?: Id): Promise<SeatVO[]> =>
  request.get({ url: '/store/room/seat-list', params: { roomId } })
export const createSeat = (data: { roomId: Id; name?: string }): Promise<Id> =>
  request.post({ url: '/store/room/seat-create', data })
export const updateSeat = (data: { id: Id; name: string }) => request.put({ url: '/store/room/seat-update', data })
/** 删除客位：有进行中的钟、或包房正在开台时后端拒绝 */
export const deleteSeat = (id: Id) => request.delete({ url: '/store/room/seat-delete', params: { id } })

// ==================== 门店员工 ====================

export interface StoreStaffVO {
  id: Id
  storeId: Id
  userId: Id
  staffRole: string
  validFrom?: number
  validTo?: number
  status: number
}

export const STAFF_ROLES: Record<string, string> = {
  STORE_MANAGER: '店长',
  CASHIER: '收银',
  WAITER: '服务员',
  TECHNICIAN: '技师',
  CLEANER: '保洁'
}

export const getStaffList = (storeId: Id): Promise<StoreStaffVO[]> =>
  request.get({ url: '/store/staff/list', params: { storeId } })
export const assignStaff = (data: { storeId: Id; userId: Id; staffRole: string }): Promise<Id> =>
  request.post({ url: '/store/staff/assign', data })
export const removeStaff = (storeId: Id, id: Id) =>
  request.delete({ url: '/store/staff/remove', params: { storeId, id } })

// ==================== 配置项（品牌层 / 门店层） ====================

export interface ConfigItemVO {
  key: string
  type: string
  defaultValue: string
  overridableAt: string[]
  enumValues?: string[]
  min?: number
  max?: number
  owner: string
  description: string
  brandValue?: string | null
  storeValue?: string | null
  effectiveValue: string
  source: 'PLATFORM' | 'BRAND' | 'STORE' | string
}

export const getConfigList = (): Promise<ConfigItemVO[]> => request.get({ url: '/store/config/list' })
export const setConfig = (data: { key: string; level: 'BRAND' | 'STORE'; value: string }) =>
  request.post({ url: '/store/config/set', data })
export const deleteConfig = (key: string, level: 'BRAND' | 'STORE') =>
  request.delete({ url: '/store/config/delete', params: { key, level } })
