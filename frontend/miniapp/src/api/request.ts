/**
 * 接口层（uni.request 封装，H5 与小程序通用）。约定与管理后台 frontend/admin 一致：
 * - 芋道 CommonResult：{ code, msg, data }，code = 0 成功；
 * - 请求头 tenant-id（租户）、store-id（门店级接口）、Authorization: Bearer <令牌>；
 * - 资金 / 写操作带幂等键 idempotencyKey（请求体字段，见 newIdempotencyKey）；
 * - 编号类型 Id：芋道把超出 JS 安全整数的 Long 序列化为字符串，小的仍是数字；比较一律 String(id)。
 */

export type Id = string | number

export interface CommonResult<T> {
  code: number
  msg: string
  data: T
}

export class ApiError extends Error {
  code: number
  constructor(code: number, msg: string) {
    super(msg)
    this.code = code
  }
}

export interface RequestAuth {
  tenantId?: Id
  storeId?: Id
  token?: string
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE'
  query?: Record<string, string | number | boolean | undefined | null>
  body?: unknown
  auth?: RequestAuth
}

const API_PREFIX = '/admin-api'

export function apiBase(): string {
  return (import.meta.env.VITE_API_BASE || '') + API_PREFIX
}

function buildQuery(query?: RequestOptions['query']): string {
  if (!query) return ''
  const parts: string[] = []
  Object.keys(query).forEach((k) => {
    const v = query[k]
    if (v === undefined || v === null || v === '') return
    parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v)))
  })
  return parts.length ? '?' + parts.join('&') : ''
}

export function request<T>(url: string, opts: RequestOptions = {}): Promise<T> {
  const header: Record<string, string> = { 'Content-Type': 'application/json' }
  const auth = opts.auth || {}
  if (auth.tenantId) header['tenant-id'] = String(auth.tenantId)
  if (auth.storeId) header['store-id'] = String(auth.storeId)
  if (auth.token) header['Authorization'] = 'Bearer ' + auth.token
  return new Promise<T>((resolve, reject) => {
    uni.request({
      url: apiBase() + url + buildQuery(opts.query),
      method: opts.method || 'GET',
      header,
      data: opts.body as UniApp.RequestOptions['data'],
      // 雪花编号：后端已把 Long 序列化为字符串，这里不再转换
      dataType: 'json',
      success: (res) => {
        const r = res.data as CommonResult<T>
        if (res.statusCode >= 400 || !r || typeof r !== 'object') {
          reject(new ApiError(res.statusCode, 'HTTP ' + res.statusCode))
          return
        }
        if (r.code !== 0) {
          reject(new ApiError(r.code, r.msg || 'error ' + r.code))
          return
        }
        resolve(r.data)
      },
      fail: (e) => reject(new ApiError(-1, e.errMsg || 'network error'))
    })
  })
}

/** 幂等键：时间戳 + 随机串（≤ 64 字符），重试同一操作时复用同一个键 */
export function newIdempotencyKey(prefix = 'mp'): string {
  const rnd = Math.random().toString(36).slice(2, 10) + Math.random().toString(36).slice(2, 10)
  return `${prefix}-${Date.now().toString(36)}-${rnd}`
}

/** 后端尚未提供、以本地模拟数据代替的接口：统一标记，便于联调时搜索替换 */
export function mockDelay<T>(data: T, ms = 150): Promise<T> {
  return new Promise((resolve) => setTimeout(() => resolve(JSON.parse(JSON.stringify(data)) as T), ms))
}
