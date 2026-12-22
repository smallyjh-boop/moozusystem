/**
 * 接口层（uni.request 封装，H5 与小程序通用）。约定与管理后台 frontend/admin 一致：
 * - 芋道 CommonResult：{ code, msg, data }，code = 0 成功；
 * - 请求头 tenant-id（租户）、store-id（门店级接口）、Authorization: Bearer <令牌>（技师端芋道账号）；
 *   顾客端不用芋道账号：room-token（扫包房码换取的顾客会话令牌）、member-token（小程序登录令牌），见 context.ts；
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
  headers?: Record<string, string>
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE'
  query?: Record<string, string | number | boolean | undefined | null>
  body?: unknown
  auth?: RequestAuth
  /** admin：/admin-api（技师端、免登录的钟房确认）；app：/app-api（顾客端） */
  api?: 'admin' | 'app'
  /** 完整基址（不拼 /admin-api、/app-api），如店内网关 http://192.168.1.2:8090；给了就忽略 api */
  baseUrl?: string
  /** 超时毫秒（默认 uni 的 60 秒）；顾客点单用短超时，断网时尽快自动切换到店内网关 */
  timeout?: number
  /** HTTP 4xx 时也按 { code, msg } 取错误（店内网关员工接口用 401 / 403 返回原因） */
  errorBody?: boolean
}

/**
 * 接口基址：默认构建时的 VITE_API_BASE；门店装了网关时，技师端 / 手表可在本地存储 moozu.apiBase 设为店内网关地址
 * （如 http://192.168.1.2:8090），断网时技师上钟 / 下钟 / 加钟照常（网关提供与云端同路径的接口，见 gateway/README.md）。
 */
function configuredBase(): string {
  try {
    const v = uni.getStorageSync('moozu.apiBase')
    if (typeof v === 'string' && v) return v.replace(/\/+$/, '')
  } catch {
    // 取不到本地存储时用构建配置
  }
  return import.meta.env.VITE_API_BASE || ''
}

export function apiBase(api: 'admin' | 'app' = 'admin'): string {
  return configuredBase() + (api === 'app' ? '/app-api' : '/admin-api')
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
  if (auth.headers) Object.assign(header, auth.headers)
  return new Promise<T>((resolve, reject) => {
    uni.request({
      url: (opts.baseUrl ? opts.baseUrl.replace(/\/+$/, '') : apiBase(opts.api)) + url + buildQuery(opts.query),
      method: opts.method || 'GET',
      header,
      data: opts.body as UniApp.RequestOptions['data'],
      // 雪花编号：后端已把 Long 序列化为字符串，这里不再转换
      dataType: 'json',
      ...(opts.timeout ? { timeout: opts.timeout } : {}),
      success: (res) => {
        const r = res.data as CommonResult<T>
        const readable = opts.errorBody && res.statusCode < 500 && !!r && typeof r === 'object' && typeof r.code === 'number'
        if ((res.statusCode >= 400 && !readable) || !r || typeof r !== 'object') {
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

const B62 = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz'

/** 小程序码 scene = <租户 base62>.<门店 base62>.<随机串>：取出租户编号（请求头 tenant-id 用）；格式不对返回 null */
export function sceneTenant(scene: string): string | null {
  const parts = (scene || '').split('.')
  if (parts.length !== 3 || !parts[0] || parts[0].length > 6) return null
  let v = 0
  for (const c of parts[0]) {
    const d = B62.indexOf(c)
    if (d < 0) return null
    v = v * 62 + d
  }
  return String(v)
}

