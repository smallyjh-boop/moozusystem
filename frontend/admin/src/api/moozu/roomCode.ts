import request from '@/config/axios'
import type { Id } from './storeBase'

// 包房二维码打印（moozu-module-app RoomStickerController）：包房码 + 断网码 + 店内 Wi-Fi 印在一张贴纸上。

export type CodeType = 'WXACODE' | 'H5' | 'NONE'
export type OfflineState = 'READY' | 'NO_GATEWAY' | 'REVOKED' | 'NO_ADDRESS' | 'NOT_CONFIGURED'
export type ReprintReason =
  | 'NEVER_PRINTED'
  | 'ROOM_CODE_CHANGED'
  | 'ROOM_NO_CHANGED'
  | 'OFFLINE_CODE_MISSING'
  | 'GATEWAY_KEY_CHANGED'
  | 'GATEWAY_ADDRESS_CHANGED'
  | 'GATEWAY_REVOKED'
  | 'WIFI_CHANGED'

export interface WifiVO {
  ssid: string
  security: 'WPA' | 'OPEN'
  hidden: boolean
  hasPassword: boolean
  revision: number
}

export interface RoomCodeRoomVO {
  roomId: Id
  roomNo: string
  name?: string
  floorId: Id
  status: number
  printedAtUtc?: number
  reasons: ReprintReason[]
}

export interface RoomCodeOverviewVO {
  storeName: string
  codeType: CodeType
  h5Unreachable: boolean
  offlineState: OfflineState
  gatewayCode?: string
  gatewayCount: number
  wifi: WifiVO
  floors: { floorId: Id; floorNo: number; name?: string }[]
  rooms: RoomCodeRoomVO[]
}

/** 贴纸内容版本：打印后原样回传，后端据此判断以后要不要重打 */
export interface StickerVersionVO {
  roomId: Id
  sceneId: Id
  roomNo: string
  gatewayCode?: string
  gatewaySecretVersion?: number
  gatewayUrl?: string
  wifiRevision: number
}

export interface StickerVO {
  roomId: Id
  roomNo: string
  roomName?: string
  codeType: CodeType
  image?: string
  text?: string
  fallback: boolean
  offlineText?: string
  version: StickerVersionVO
}

export interface StickerSheetVO {
  storeName: string
  wifiSsid?: string
  wifiPassword?: string
  wifiText?: string
  stickers: StickerVO[]
}

export const getRoomCodeOverview = (): Promise<RoomCodeOverviewVO> =>
  request.get({ url: '/app/room-code/overview' })
/** 一次最多 20 间 */
export const getStickerSheet = (roomIds: Id[]): Promise<StickerSheetVO> =>
  request.post({ url: '/app/room-code/sheet', data: { roomIds } })
export const markStickersPrinted = (versions: StickerVersionVO[]) =>
  request.post({ url: '/app/room-code/printed', data: { versions } })
export const rotateRoomCode = (roomId: Id) =>
  request.post({ url: '/app/room-code/rotate', data: { roomId } })
/** password 不传 = 不改原密码 */
export const saveGuestWifi = (data: {
  ssid: string
  security: string
  password?: string
  hidden: boolean
}): Promise<WifiVO> => request.post({ url: '/app/room-code/wifi', data })
