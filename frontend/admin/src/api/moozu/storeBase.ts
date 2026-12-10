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
export const getRoomList = (floorId?: Id): Promise<RoomVO[]> =>
  request.get({ url: '/store/room/list', params: { floorId } })
export const createRoom = (data: RoomVO): Promise<Id> => request.post({ url: '/store/room/create', data })
export const updateRoom = (data: RoomVO) => request.put({ url: '/store/room/update', data })
export const deleteRoom = (id: Id) => request.delete({ url: '/store/room/delete', params: { id } })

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
