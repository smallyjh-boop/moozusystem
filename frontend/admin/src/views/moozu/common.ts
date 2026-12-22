// moozu 前台页面共用：状态文案与颜色、金额格式化、幂等键

/** 基础状态（与后端 RoomStatusService.BASE_* 一致） */
export const BASE_STATUS: Record<string, { label: string; color: string }> = {
  IDLE: { label: '空闲', color: '#67c23a' },
  KTV: { label: 'K歌中', color: '#409eff' },
  SPA: { label: '足疗中', color: '#9b59b6' },
  KTV_SPA: { label: 'K歌+足疗', color: '#e67e22' },
  CLEANING: { label: '待清洁', color: '#b8860b' },
  RESERVED: { label: '预订', color: '#16a085' },
  MAINTENANCE: { label: '维修停用', color: '#909399' }
}

/** 叠加标记（与后端 RoomStatusService.OVERLAY_* 一致） */
export const OVERLAYS: Record<string, { label: string; type: 'danger' | 'warning' | 'info' }> = {
  SETTLING: { label: '结账中', type: 'warning' },
  SETTLE_STALE: { label: '结账超时', type: 'danger' },
  OVERTIME: { label: '超时未结', type: 'danger' },
  MERGED: { label: '已并房', type: 'info' },
  CALL: { label: '呼叫', type: 'warning' },
  CALL_TIMEOUT: { label: '呼叫超时', type: 'danger' },
  RESERVATION_SOON: { label: '即将到店', type: 'info' }
}

/** 需要闪烁提醒的叠加标记 */
export const BLINK_OVERLAYS = ['SETTLE_STALE', 'OVERTIME', 'CALL_TIMEOUT']

export const ROOM_TYPES: Record<string, string> = {
  KTV_SMALL: 'K歌小包',
  KTV_MEDIUM: 'K歌中包',
  KTV_LARGE: 'K歌大包',
  KTV_VIP: 'K歌豪华包',
  SPA: '足疗房',
  KTV_SPA: 'K歌+足疗房'
}

export const ITEM_TYPES: Record<string, string> = {
  PRODUCT: '商品',
  SERVICE: '服务/技师钟',
  ADJUST: '调整',
  VOID: '冲销',
  ROOM_FEE: '房费',
  DISCOUNT: '折扣',
  MIN_CHARGE: '低消补足',
  CARD: '次卡抵扣',
  COUPON: '券抵扣',
  POINTS: '积分抵扣'
}

export const PAY_METHODS: Record<string, string> = {
  CASH: '现金',
  STORED_VALUE: '储值',
  WECHAT: '微信',
  ALIPAY: '支付宝',
  GROUPON_MT: '美团团购',
  GROUPON_DY: '抖音团购',
  CORPORATE_CREDIT: '企业挂账',
  RSV_DEPOSIT: '预订定金',
  PAY_WXPAY: '小程序支付'
}

/** 最小货币单位 → 显示金额（两位小数）；金额只在显示时换算，提交一律用整数 */
export const fmtMoney = (amount?: number | null, currency = 'CNY') => {
  if (amount === undefined || amount === null) return '-'
  const symbol = currency === 'CNY' ? '¥' : currency + ' '
  const sign = amount < 0 ? '-' : ''
  const abs = Math.abs(amount)
  return `${sign}${symbol}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`
}

/** 显示金额（元，最多两位小数）→ 最小货币单位，不用浮点乘法 */
export const toMinorUnits = (yuan: string | number): number => {
  const s = String(yuan).trim()
  if (!/^-?\d+(\.\d{1,2})?$/.test(s)) throw new Error('金额格式不正确：' + s)
  const neg = s.startsWith('-')
  const [int, frac = ''] = s.replace('-', '').split('.')
  const v = Number(int) * 100 + Number((frac + '00').slice(0, 2))
  return neg ? -v : v
}

export const fmtMinutes = (m?: number) => {
  if (m === undefined || m === null) return '-'
  const h = Math.floor(m / 60)
  return h > 0 ? `${h} 小时 ${m % 60} 分` : `${m} 分`
}

export const newIdempotencyKey = () => {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto)
    return crypto.randomUUID().replace(/-/g, '')
  return (
    Date.now().toString(36) +
    Math.random().toString(36).slice(2) +
    Math.random().toString(36).slice(2)
  )
}

/**
 * 幂等写操作：同一个"操作槽"（如某个会话的某次加单表单）的幂等键在成功前一直复用，
 * 失败后无论自动重试还是用户再点一次，都用同一个键，避免网络超时导致重复开台 / 重复收款；成功后才换新键。
 * 网络错误（无响应）自动重试 retries 次。
 */
export class IdempotentAction {
  private keys = new Map<string, string>()

  key(slot: string) {
    let k = this.keys.get(slot)
    if (!k) {
      k = newIdempotencyKey()
      this.keys.set(slot, k)
    }
    return k
  }

  /** 放弃某个槽的键（如用户改了表单内容，就是新的操作） */
  reset(slot: string) {
    this.keys.delete(slot)
  }

  async run<T>(slot: string, fn: (idempotencyKey: string) => Promise<T>, retries = 2): Promise<T> {
    const k = this.key(slot)
    for (let attempt = 0; ; attempt++) {
      try {
        const result = await fn(k)
        this.keys.delete(slot)
        return result
      } catch (e: any) {
        const networkError = e && e.isAxiosError && !e.response
        if (!networkError || attempt >= retries) throw e
        await new Promise((r) => setTimeout(r, 500 * (attempt + 1)))
      }
    }
  }
}
