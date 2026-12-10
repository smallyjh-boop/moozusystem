/**
 * 多语言（zh / en / th）。不用 vue-i18n：小程序环境禁止 eval / new Function，这里只做键查找 + {name} 插值，足够用。
 * 文案文件：./zh.ts（权威，新增键先加这里）、./en.ts、./th.ts（已有的保留、不再补全；泰文缺键回退英文，其他语言缺键回退中文）。
 */
import { ref } from 'vue'
import zh from './zh'
import en from './en'
import th from './th'

export type Locale = 'zh' | 'en' | 'th'
export const LOCALES: Array<{ code: Locale; label: string }> = [
  { code: 'zh', label: '中文' },
  { code: 'en', label: 'English' },
  { code: 'th', label: 'ไทย' }
]

type Messages = { [k: string]: string | Messages }
const ALL: Record<Locale, Messages> = { zh, en, th }
const K_LOCALE = 'moozu.locale'

function detect(): Locale {
  const saved = uni.getStorageSync(K_LOCALE) as Locale
  if (saved && ALL[saved]) return saved
  const sys = (uni.getLocale ? uni.getLocale() : 'zh-Hans') || 'zh-Hans'
  if (sys.startsWith('th')) return 'th'
  if (sys.startsWith('en')) return 'en'
  return 'zh'
}

export const locale = ref<Locale>(detect())

export function setLocale(l: Locale) {
  locale.value = l
  uni.setStorageSync(K_LOCALE, l)
}

function lookup(msgs: Messages, key: string): string | undefined {
  let cur: string | Messages | undefined = msgs
  for (const part of key.split('.')) {
    if (!cur || typeof cur === 'string') return undefined
    cur = cur[part]
  }
  return typeof cur === 'string' ? cur : undefined
}

export function t(key: string, params?: Record<string, string | number>): string {
  // 泰文不再补全（用户决定：界面最多中文 + 英文）：泰文缺键先回退英文，再回退中文
  const s = lookup(ALL[locale.value], key) ?? (locale.value === 'th' ? lookup(en, key) : undefined) ?? lookup(zh, key) ?? key
  if (!params) return s
  return s.replace(/\{(\w+)\}/g, (_, k: string) => (params[k] === undefined ? '{' + k + '}' : String(params[k])))
}

/** 金额：最小货币单位 → 显示（CNY 2 位小数；THB 2 位） */
export function money(amount: number | null | undefined, currency = 'CNY'): string {
  const v = (amount || 0) / 100
  const sym: Record<string, string> = { CNY: '¥', THB: '฿', USD: '$' }
  return (sym[currency] || currency + ' ') + v.toFixed(2)
}
