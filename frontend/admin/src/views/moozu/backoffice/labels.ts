// 后台管理页（收银 / 包房服务 / 报表与防飞单 / 设备 / 平台运营）共用：状态文案、时间格式化、门店营业日。

import { ref, watch } from 'vue'
import { useMoozuStoreWithOut } from '@/store/modules/moozuStore'
import { storeBusinessDate } from '@/views/moozu/adminHelpers'

/** 收款方式（与后端 MoozuPayMethods、交易 BillService 一致） */
export const PAY_METHOD_LABELS: Record<string, string> = {
  CASH: '现金',
  STORED_VALUE: '储值',
  WECHAT: '微信',
  ALIPAY: '支付宝',
  GROUPON_MT: '美团团购',
  GROUPON_DY: '抖音团购',
  CREDIT: '挂账',
  CORPORATE_CREDIT: '企业挂账',
  RSV_DEPOSIT: '预订定金',
  PAY_WXPAY: '小程序支付'
}

export const CHANNEL_LABELS: Record<string, string> = {
  WECHAT: '微信',
  ALIPAY: '支付宝',
  MEITUAN: '美团',
  DOUYIN: '抖音'
}

/** 通用状态文案（各模块状态值大多是这几种） */
export const STATUS_LABELS: Record<string, string> = {
  PAYING: '支付中',
  SUCCESS: '成功',
  FAILED: '失败',
  CLOSED: '已关闭',
  APPLIED: '已入账',
  REJECTED: '已拒绝',
  PENDING: '待处理',
  PROCESSING: '处理中',
  REDEEMED: '已核销',
  REVOKED: '已撤销',
  OPEN: '进行中',
  ACTIVE: '有效',
  USED: '已使用',
  EXPIRED: '已过期',
  APPROVED: '已批准',
  PLACED: '已下单',
  PRINTED: '已打印',
  DONE: '已完成',
  ACCEPTED: '已接单',
  CANCELLED: '已取消',
  BOOKED: '已预订',
  ARRIVED: '已到店',
  NO_SHOW: '爽约',
  COMPLETED: '已完成',
  STORED: '在存',
  TAKEN: '已取完',
  DISPOSED: '已处置',
  PAID: '已付',
  REFUNDED: '已退',
  FORFEITED: '已没收',
  NONE: '无',
  CONFIRMED: '已确认',
  DISMISSED: '已忽略',
  RESOLVED: '已解决',
  REVOKED_DEVICE: '已吊销',
  PREVIEW: '仅预览',
  SENT: '已下发',
  UNPAID: '未付',
  SETTLED: '已结清',
  ISSUED: '已出单',
  OVERDUE: '逾期',
  TRIAL: '试用',
  GRACE: '宽限期',
  READONLY: '只读',
  PAUSED: '暂停',
  DISPATCHED: '已派发',
  SUPERSEDED: '已被替代',
  RETURNED: '已回退'
}

export const statusLabel = (s?: string) => (s ? STATUS_LABELS[s] || s : '-')

export const statusType = (s?: string): 'success' | 'warning' | 'danger' | 'info' | 'primary' => {
  if (!s) return 'info'
  if (
    [
      'SUCCESS',
      'APPLIED',
      'REDEEMED',
      'DONE',
      'COMPLETED',
      'ACTIVE',
      'APPROVED',
      'PAID',
      'ARRIVED',
      'RESOLVED',
      'SETTLED'
    ].includes(s)
  )
    return 'success'
  if (
    [
      'PAYING',
      'PENDING',
      'PROCESSING',
      'BOOKED',
      'PLACED',
      'ACCEPTED',
      'OPEN',
      'TRIAL',
      'GRACE',
      'PRINTED'
    ].includes(s)
  )
    return 'warning'
  if (
    ['FAILED', 'REJECTED', 'NO_SHOW', 'FORFEITED', 'READONLY', 'OVERDUE', 'CONFIRMED'].includes(s)
  )
    return 'danger'
  return 'info'
}

/** 后端 LocalDateTime 序列化为毫秒时间戳（UTC 字段按 UTC 存，服务器 -Duser.timezone=UTC），这里按浏览器时区显示 */
export const fmtTime = (v?: number | string | null) => {
  if (v === undefined || v === null || v === '') return '-'
  const d = new Date(typeof v === 'string' && /^\d+$/.test(v) ? Number(v) : v)
  if (isNaN(d.getTime())) return String(v)
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

/** 当前门店营业日 yyyy-MM-dd（可加减天数）：按门店时区和营业日切换时间计算，见 storeToday */
export const todayStr = (offsetDays = 0) => storeToday(offsetDays)

/**
 * 门店当地"墙上时间"（预订等按门店当地时间提交的字段用；浏览器时区可能和门店不同）。
 * 返回一个 UTC 字段等于门店当地时间的 Date，用 getUTC* 取年月日时分。
 */
export const storeWallClock = (timezone?: string, at = Date.now()): Date => {
  try {
    const parts = new Intl.DateTimeFormat('en-US', {
      timeZone: timezone || undefined,
      hourCycle: 'h23',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit'
    }).formatToParts(new Date(at))
    const v = (t: string) => Number(parts.find((p) => p.type === t)?.value)
    return new Date(
      Date.UTC(v('year'), v('month') - 1, v('day'), v('hour'), v('minute'), v('second'))
    )
  } catch {
    const d = new Date(at)
    return new Date(d.getTime() - d.getTimezoneOffset() * 60000)
  }
}

/** 门店墙上时间 → 'yyyy-MM-ddTHH:mm:00' */
export const wallClockStr = (d: Date) => {
  const p = (n: number) => String(n).padStart(2, '0')
  return `${d.getUTCFullYear()}-${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())}T${p(d.getUTCHours())}:${p(d.getUTCMinutes())}:00`
}

export const fmtBps = (bps?: number | null) =>
  bps === undefined || bps === null ? '-' : (bps / 100).toFixed(2) + '%'

// ==================== 门店营业日 ====================

/**
 * 当前门店的营业日 yyyy-MM-dd（门店时区 + 营业日切换时间，见 adminHelpers.storeBusinessDate），可加减天数。
 * 门店信息未加载时退回浏览器本地日期。收银 / 服务 / 报表 / 设备各页的日期框默认值都用它。
 */
export const storeToday = (offsetDays = 0) => {
  const base = storeBusinessDate(useMoozuStoreWithOut().currentStore as any)
  if (!offsetDays) return base
  const [y, m, d] = base.split('-').map(Number)
  const dt = new Date(Date.UTC(y, m - 1, d + offsetDays))
  const p = (n: number) => String(n).padStart(2, '0')
  return `${dt.getUTCFullYear()}-${p(dt.getUTCMonth() + 1)}-${p(dt.getUTCDate())}`
}

/**
 * 日期框用的营业日 ref：默认当前门店营业日；门店列表加载完成 / 切换门店时，若用户还没手动改过日期则跟着更新。
 */
export const useStoreDay = (offsetDays = 0) => {
  const moozuStore = useMoozuStoreWithOut()
  const day = ref(storeToday(offsetDays))
  let auto = day.value
  watch(
    () => moozuStore.currentStore,
    () => {
      if (day.value === auto) {
        auto = storeToday(offsetDays)
        day.value = auto
      }
    },
    { flush: 'sync' }
  )
  return day
}
