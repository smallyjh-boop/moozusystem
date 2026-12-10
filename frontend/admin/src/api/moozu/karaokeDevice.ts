import request from '@/config/axios'
import type { Id } from './index'

// 点歌播放盒（moozu-module-karaoke）：登记 / 轮换密钥 / 停用 / 列表。
// 登记、轮换返回设备密钥和登记二维码内容 bindUri（moozubox://bind?...，含密钥），只返回这一次。

export interface KaraokeDeviceVO {
  deviceCode: string
  roomId: Id
  roomNo?: string
  secretVersion: number
  /** 0 启用 1 停用 */
  status: number
  lastSeenAtUtc?: number
}

export interface KaraokeDeviceSecretVO {
  deviceCode: string
  roomId: Id
  secretVersion: number
  secret: string
  tenantId: Id
  storeId: Id
  roomNo?: string
  /** 写进二维码的云端地址（后端配置 moozu.karaoke.device-base-url，否则为本次请求地址） */
  baseUrl?: string
  bindUri: string
}

export const listKaraokeDevices = (): Promise<KaraokeDeviceVO[]> =>
  request.get({ url: '/karaoke/device/list' })

export const registerKaraokeDevice = (data: {
  roomId: Id
  deviceCode: string
}): Promise<KaraokeDeviceSecretVO> => request.post({ url: '/karaoke/device/register', data })

export const rotateKaraokeDeviceKey = (deviceCode: string): Promise<KaraokeDeviceSecretVO> =>
  request.post({ url: '/karaoke/device/rotate-key', params: { deviceCode } })

export const disableKaraokeDevice = (deviceCode: string): Promise<boolean> =>
  request.post({ url: '/karaoke/device/disable', params: { deviceCode } })

/** 登记二维码内容（与后端 KaraokeDeviceService.bindUri、外壳 BoxConfig.parseBindCode 同一格式；改云端地址后前端重算） */
export const buildBindUri = (c: {
  baseUrl?: string
  tenantId: Id
  storeId: Id
  deviceCode: string
  secret: string
  roomNo?: string
}) => {
  const params: [string, string | undefined][] = [
    ['base', c.baseUrl?.trim().replace(/\/+$/, '')],
    ['tenant', String(c.tenantId)],
    ['store', String(c.storeId)],
    ['device', c.deviceCode],
    ['secret', c.secret],
    ['room', c.roomNo]
  ]
  return (
    'moozubox://bind?' +
    params
      .filter(([, v]) => v && v.trim())
      .map(([k, v]) => `${k}=${encodeURIComponent(v as string)}`)
      .join('&')
  )
}
