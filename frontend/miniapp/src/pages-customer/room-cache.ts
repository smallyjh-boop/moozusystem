/** 顾客端分包内共享：最近一次进入的包房信息（首页加载后写入，子页面读取，过期就重新拉） */
import { enterRoom, type RoomInfo } from '@/api/customer'

let cached: RoomInfo | null = null

export function setRoom(r: RoomInfo) {
  cached = r
}

export async function currentRoom(refresh = false): Promise<RoomInfo> {
  if (!cached || refresh) cached = await enterRoom()
  return cached
}
