import request from '@/config/axios'
import type { Id } from './index'

// 门店设备（moozu-module-device）：设备注册 / 吊销 / 轮换密钥、在线、影子、通电区间与开台核对、升级批次。

export interface DeviceViewVO {
  id: Id
  deviceCode: string
  deviceType: string
  name?: string
  roomId?: Id
  parentDeviceId?: Id
  status: string
  online: boolean
  lastSeenAtUtc?: number
  lastSeenVia?: string
  firmwareVersion?: string
  secretVersion?: number
  certFingerprint?: string
  certRevoked?: boolean
  revokedAtUtc?: number
  revokeReason?: string
  desired?: Record<string, any>
  desiredVersion?: number
  reported?: Record<string, any>
  reportedVersion?: number
  inSync?: boolean
  sendCount?: number
}

export interface DeviceCredentialVO {
  id: Id
  deviceCode: string
  deviceType: string
  tenantId: Id
  storeId: Id
  secretVersion: number
  secret: string
}

export interface StoreOnlineSummaryVO {
  storeId: Id
  total: number
  online: number
  offline: number
  revoked: number
  outOfSync: number
  byType: Record<string, number[]>
}

export const registerDevice = (data: {
  deviceCode: string
  deviceType: string
  name?: string
  roomId?: Id
  parentDeviceCode?: string
  certFingerprint?: string
  certSerial?: string
}): Promise<DeviceCredentialVO> => request.post({ url: '/device/register', data })

export const revokeDevice = (data: { id: Id; reason: string }) =>
  request.post({ url: '/device/revoke', data })

export const rotateDeviceKey = (id: Id): Promise<DeviceCredentialVO> =>
  request.post({ url: '/device/rotate-key?id=' + id })

export const listDevices = (deviceType?: string, roomId?: Id): Promise<DeviceViewVO[]> =>
  request.get({
    url: '/device/list',
    params: { deviceType: deviceType || undefined, roomId: roomId || undefined }
  })

export const getDeviceSummary = (): Promise<StoreOnlineSummaryVO> =>
  request.get({ url: '/device/summary' })

export const reconcileDevices = (): Promise<{
  storeId: Id
  driftRepaired: number
  outOfSync: number
  resent: number
  offlineBacklog: number
}> => request.post({ url: '/device/reconcile' })

export interface PowerIntervalVO {
  id: Id
  deviceId: Id
  roomId: Id
  sessionId?: Id
  businessDate: string
  onAtUtc: number
  offAtUtc?: number
  durationSeconds?: number
  onDesired?: boolean
}

export interface SessionPowerCheckVO {
  sessionId: Id
  status: string
  openedAtUtc: number
  closedAtUtc?: number
  openSeconds: number
  poweredSecondsInSession: number
  poweredSecondsOutsideSession: number
  unpoweredSecondsInSession: number
  intervals: PowerIntervalVO[]
}

export const listPowerIntervals = (businessDate: string, roomId?: Id): Promise<PowerIntervalVO[]> =>
  request.get({
    url: '/device/power/intervals',
    params: { businessDate, roomId: roomId || undefined }
  })

export const checkSessionPower = (sessionId: Id): Promise<SessionPowerCheckVO> =>
  request.get({ url: '/device/power/session-check', params: { sessionId } })

// ==================== 升级 ====================

export interface UpgradeBatchVO {
  id: Id
  deviceType: string
  targetVersion: string
  packageUrl: string
  packageSha256: string
  grayPercent: number
  status: string
  note?: string
}

export const createUpgradeBatch = (data: {
  deviceType: string
  targetVersion: string
  packageUrl: string
  packageSha256: string
  grayPercent: number
  note?: string
}): Promise<UpgradeBatchVO> => request.post({ url: '/device/brand/upgrade/batch/create', data })

export const updateUpgradeBatch = (
  id: Id,
  grayPercent?: number,
  status?: string
): Promise<UpgradeBatchVO> =>
  request.post({
    url:
      `/device/brand/upgrade/batch/update?id=${id}` +
      (grayPercent !== undefined ? `&grayPercent=${grayPercent}` : '') +
      (status ? `&status=${status}` : '')
  })

export const listUpgradeBatches = (): Promise<UpgradeBatchVO[]> =>
  request.get({ url: '/device/brand/upgrade/batch/list' })

export const getOnlineSummaryAllStores = (): Promise<StoreOnlineSummaryVO[]> =>
  request.get({ url: '/device/brand/online-summary', headers: { isStore: false } })

export const dispatchUpgrade = (
  batchId: Id
): Promise<{
  batchId: Id
  storeId: Id
  storeLocalTime: string
  candidates: number
  selected: number
  dispatched: number
  alreadyAtTarget: number
  dispatchedDevices: string[]
}> => request.post({ url: '/device/upgrade/dispatch?batchId=' + batchId })

export const listUpgradeTasks = (batchId: Id): Promise<any[]> =>
  request.get({ url: '/device/upgrade/tasks', params: { batchId } })
