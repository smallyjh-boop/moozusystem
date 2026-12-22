// 断网判定（纯逻辑，单元测试 smoke/offline-detector.test.mjs）：
// 第一次网络失败后开始计时，期间任何一次成功都清零；持续失败满 10 秒且至少失败 3 次才算断网 —— 一时抖动不切换。

export const OFFLINE_AFTER_MS = 10_000
export const MIN_FAILURES = 3
/** 跳到网关页后又回来（网关页打不开、员工点了返回）：这段时间内不再自动跳，只给按钮，避免来回跳把人困住 */
export const REJUMP_AFTER_MS = 120_000

export class OfflineDetector {
  private firstFailAt = 0
  private failures = 0
  ok() {
    this.firstFailAt = 0
    this.failures = 0
  }

  /** 记一次网络失败；返回是否已可判定断网 */
  fail(now: number): boolean {
    if (!this.firstFailAt) this.firstFailAt = now
    this.failures++
    return this.failures >= MIN_FAILURES && now - this.firstFailAt >= OFFLINE_AFTER_MS
  }

  get suspicious() {
    return this.failures > 0
  }
}

export interface StaffPass {
  pass: string
  /** 只用来签名，永远不发给网关 */
  key: string
  gatewayUrl: string
  issuedAtMs: number
  expiresAtMs: number
  /** 签给谁、哪家店：换了账号或门店就作废重取 */
  userId: string
  storeId: string
  /** 与网关同一外网出口（人在店里）：只有这时才自动跳到店内页；店外（老板在家、总部）跳过去打不开 */
  onSite: boolean
}

/** 只跳私网 IPv4 的 http(s) 地址（云端已校验，这里再校验一次，防本地存储被改） */
export function isLanUrl(raw: string): boolean {
  const m = /^https?:\/\/(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(:\d{1,5})?$/.exec(raw || '')
  if (!m) return false
  const [a, b, c, d] = m.slice(1, 5).map(Number)
  if ([a, b, c, d].some((x) => x > 255)) return false
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)
}

/** 网关员工页地址：凭证与 key 放 URL 片段（不发给服务器），页面读完立即从地址栏去掉 */
export function staffPageUrl(p: StaffPass, back: string, reason: 'net' | 'lease'): string {
  const q = new URLSearchParams({ pass: p.pass, key: p.key, back, reason })
  return `${p.gatewayUrl}/staff/#${q.toString()}`
}
