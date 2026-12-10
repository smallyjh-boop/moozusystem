import request from '@/config/axios'
import type { Id } from './index'
import type { DeviceCredentialVO } from './device'

/** 代理商门户：登记设备（E4，后端 /platform/agent-portal/device/*；平台租户账号，不带门店头） */
const noStore = { isStore: false }

export interface AgentStoreVO {
  id: Id
  code: string
  name: string
  status: number
  timezone?: string
}

export interface AgentRoomVO {
  id: Id
  roomNo: string
  name?: string
  roomType?: string
}

export interface AgentDeviceVO {
  id: Id
  deviceCode: string
  deviceType: string
  name: string
  roomId?: Id
  status: string
  online: boolean
  lastSeenAtUtc?: number
  firmwareVersion?: string
}

export const listAgentStores = (brandTenantId: Id): Promise<AgentStoreVO[]> =>
  request.get({
    url: '/platform/agent-portal/device/stores',
    params: { brandTenantId },
    headers: noStore
  })

export const listAgentRooms = (brandTenantId: Id, storeId: Id): Promise<AgentRoomVO[]> =>
  request.get({
    url: '/platform/agent-portal/device/rooms',
    params: { brandTenantId, storeId },
    headers: noStore
  })

export const listAgentDevices = (brandTenantId: Id, storeId: Id): Promise<AgentDeviceVO[]> =>
  request.get({
    url: '/platform/agent-portal/device/list',
    params: { brandTenantId, storeId },
    headers: noStore
  })

export const registerAgentDevice = (data: {
  brandTenantId: Id
  storeId: Id
  device: {
    deviceCode?: string
    deviceType: string
    name?: string
    roomId?: Id
    parentDeviceCode?: string
  }
}): Promise<DeviceCredentialVO> =>
  request.post({ url: '/platform/agent-portal/device/register', data, headers: noStore })
