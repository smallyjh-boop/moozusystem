// moozu 管理页（门店基础、钟房、会员、营销）共用：时间 / 日期格式化、JSON 字段解析、写操作包装
import { ElMessage } from 'element-plus'

import { toMinorUnits } from './common'

export { fmtMoney, toMinorUnits, newIdempotencyKey, IdempotentAction, ROOM_TYPES } from './common'

const pad = (n: number) => String(n).padStart(2, '0')

/** 后端 LocalDateTime 序列化为毫秒时间戳（UTC 列也一样，按浏览器本地时区显示） */
export const fmtTime = (v?: number | string | null) => {
  if (v === undefined || v === null || v === '') return '-'
  const d = new Date(typeof v === 'string' && /^\d+$/.test(v) ? Number(v) : v)
  if (isNaN(d.getTime())) return String(v)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** 后端 LocalDate 可能序列化为 [年, 月, 日] 数组或 yyyy-MM-dd 字符串 */
export const fmtDate = (v: any) => {
  if (v === undefined || v === null || v === '') return '-'
  if (Array.isArray(v)) return `${v[0]}-${pad(v[1])}-${pad(v[2])}`
  return String(v)
}

/** LocalTime：[时, 分] 数组或 HH:mm(:ss) 字符串 → HH:mm */
export const fmtLocalTime = (v: any) => {
  if (v === undefined || v === null || v === '') return '-'
  if (Array.isArray(v)) return `${pad(v[0])}:${pad(v[1] || 0)}`
  return String(v).slice(0, 5)
}

/** 本地今天 yyyy-MM-dd（营业日查询默认值） */
export const todayStr = () => {
  const d = new Date()
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

/** 后端 JSON 字符串列（如 entries、storeIds、params、conditions） */
export const parseJson = <T = any>(v: any, fallback: T): T => {
  if (v === undefined || v === null || v === '') return fallback
  if (typeof v !== 'string') return v as T
  try {
    return JSON.parse(v) as T
  } catch {
    return fallback
  }
}

export const sameId = (a: any, b: any) => a !== undefined && a !== null && String(a) === String(b)

/** 页面自身的校验错误（与接口错误区分：接口错误已由 axios 拦截器弹窗） */
export class FormError extends Error {}

/** 元 → 最小货币单位；格式不对抛 FormError */
export const money = (yuan: string | number | undefined | null, label = '金额'): number => {
  if (yuan === undefined || yuan === null || String(yuan).trim() === '') throw new FormError(label + '不能为空')
  try {
    return toMinorUnits(yuan)
  } catch {
    throw new FormError(label + '格式不正确（最多两位小数）')
  }
}

/**
 * 写操作包装：接口业务错误已由 axios 拦截器弹窗提示，这里吞掉异常，避免控制台出现未处理的 Promise 拒绝；
 * 页面校验错误（FormError）在这里提示。成功时可选提示。返回 undefined 表示失败。
 */
export async function runSafe<T>(fn: () => Promise<T>, successMsg?: string): Promise<T | undefined> {
  try {
    const r = await fn()
    if (successMsg) ElMessage.success(successMsg)
    return r
  } catch (e: any) {
    if (e instanceof FormError) ElMessage.error(e.message)
    return undefined
  }
}

/** 秒 → mm:ss（负数为超时） */
export const fmtSeconds = (s?: number | null) => {
  if (s === undefined || s === null) return '-'
  const neg = s < 0
  const abs = Math.abs(s)
  const m = Math.floor(abs / 60)
  return `${neg ? '超时 ' : ''}${m}:${pad(abs % 60)}`
}

/**
 * 门店当前营业日 yyyy-MM-dd：按门店时区的本地时间减去营业日切换时刻（默认 06:00）。
 * 门店信息缺失时退回浏览器本地日期。
 */
export const storeBusinessDate = (store?: { timezone?: string; businessDayCutover?: any } | null) => {
  if (!store?.timezone) return todayStr()
  const cut = fmtLocalTime(store.businessDayCutover ?? '06:00')
  const [ch, cm] = (cut === '-' ? '06:00' : cut).split(':').map(Number)
  const shifted = new Date(Date.now() - (ch * 60 + cm) * 60000)
  try {
    // en-CA 的日期格式就是 yyyy-MM-dd
    return new Intl.DateTimeFormat('en-CA', {
      timeZone: store.timezone,
      year: 'numeric',
      month: '2-digit',
      day: '2-digit'
    }).format(shifted)
  } catch {
    return todayStr()
  }
}
