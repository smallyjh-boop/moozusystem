/** 后端错误码 → 顾客看得懂的多语言文案（未列出的用后端消息） */
import { ApiError } from '@/api/request'
import { t } from '@/locale'

const CODES: Record<number, string> = {
  1_114_000_000: 'errors.roomTokenMissing',
  1_114_000_001: 'errors.roomTokenInvalid',
  1_114_000_002: 'errors.sessionEnded',
  1_114_000_003: 'errors.loginRequired',
  1_114_000_004: 'errors.loginExpired',
  1_114_000_005: 'errors.sceneInvalid',
  1_114_000_006: 'errors.roomNotOpen',
  1_114_000_007: 'errors.notMySession',
  1_114_000_008: 'errors.memberTaken',
  1_114_001_000: 'errors.sceneInvalid',
  1_114_001_001: 'errors.sceneExpired',
  1_114_001_002: 'errors.sceneRevoked',
  1_114_002_005: 'errors.notMember',
  1_114_003_000: 'errors.billNotSettling',
  1_114_003_001: 'errors.nothingDue',
  1_114_005_000: 'errors.selfCheckoutDisabled',
  1_114_005_001: 'errors.selfCheckoutClock',
  1_114_005_002: 'errors.selfCheckoutExtension',
  1_114_005_003: 'errors.selfCheckoutOrder',
  1_103_002_006: 'errors.selfCheckoutClock',
  1_110_000_005: 'errors.unavailable',
  1_110_000_006: 'errors.soldOut',
  1_110_001_003: 'errors.orderClosed',
  1_112_050_004: 'errors.couponNotMine',
  1_112_051_008: 'errors.couponMinSpend',
  1_114_006_000: 'errors.reserveNeedPhone',
  1_110_005_000: 'errors.reserveNotExists',
  1_110_005_004: 'errors.reserveChanged',
  1_110_005_020: 'errors.reserveDisabled',
  1_110_005_021: 'errors.reserveSlot',
  1_110_005_022: 'errors.reserveFull',
  1_110_005_024: 'errors.reserveBlocked',
  1_110_005_025: 'errors.reservePayUnavailable',
  1_110_005_026: 'errors.reserveTooLate',
  1_110_005_027: 'errors.reserveNotPayable',
  1_110_005_023: 'errors.reserveLimit',
  429: 'errors.tooMany',
  1_103_003_000: 'extension.notExists',
  1_103_003_001: 'extension.expired'
}

export function errorText(e: unknown): string {
  if (e instanceof ApiError && CODES[e.code]) return t(CODES[e.code])
  return (e as Error)?.message || String(e)
}

/** 会话令牌失效（会话结束 / 过期）：需要重新扫码 */
export function isRoomTokenGone(e: unknown): boolean {
  return e instanceof ApiError && [1_114_000_000, 1_114_000_001, 1_114_000_002, 1_110_001_002].includes(e.code)
}
