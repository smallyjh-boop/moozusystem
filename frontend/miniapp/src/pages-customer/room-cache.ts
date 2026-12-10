/** 顾客端分包内共享：当前包房信息（凭会话令牌拉取，缓存到下次刷新）。令牌失效时回到入口页提示重新扫码 */
import { roomInfo, type RoomInfo } from '@/api/customer'
import { setCustomer, getCustomer } from '@/api/context'
import { isRoomTokenGone } from '@/utils/errors'

let cached: RoomInfo | null = null

export async function currentRoom(refresh = false): Promise<RoomInfo> {
  if (!cached || refresh) {
    try {
      cached = await roomInfo()
    } catch (e) {
      if (isRoomTokenGone(e)) {
        const c = getCustomer()
        if (c) setCustomer({ tenantId: c.tenantId })
        cached = null
      }
      throw e
    }
  }
  return cached
}
