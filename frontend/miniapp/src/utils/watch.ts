/**
 * 手表能力：振动、屏幕常亮。
 * H5 在手表外壳 App（watch-shell/）里运行时，外壳注入 JS 桥 window.MoozuWatch：
 *   MoozuWatch.vibrate(ms)、MoozuWatch.keepScreenOn(bool)；
 * 外壳定时唤醒时会调用 window.MoozuWatchTick()（页面立即查一次"我的钟"）。
 * 没有 JS 桥时用 navigator.vibrate；再没有就只做视觉提醒（返回 'none'）。小程序里用 uni.vibrateLong。
 */
import { EventDedup } from './watchEvents'

export type VibrateVia = 'bridge' | 'navigator' | 'uni' | 'none'

interface WatchBridge {
  vibrate?: (ms: number) => void
  keepScreenOn?: (on: boolean) => void
  saveOfflineEntry?: (url: string) => void
}

function bridge(): WatchBridge | null {
  let b: WatchBridge | null = null
  // #ifdef H5
  b = ((window as unknown as { MoozuWatch?: WatchBridge }).MoozuWatch as WatchBridge) || null
  // #endif
  return b
}

export function vibrate(ms: number): VibrateVia {
  let via: VibrateVia = 'none'
  // #ifdef H5
  const b = bridge()
  if (b && typeof b.vibrate === 'function') {
    try {
      b.vibrate(ms)
      via = 'bridge'
    } catch (e) {
      via = 'none'
    }
  }
  if (via === 'none' && typeof navigator !== 'undefined' && typeof navigator.vibrate === 'function') {
    try {
      if (navigator.vibrate(ms)) via = 'navigator'
    } catch (e) {
      via = 'none'
    }
  }
  // #endif
  // #ifndef H5
  uni.vibrateLong({})
  via = 'uni'
  // #endif
  return via
}

/** 有钟时常亮、空闲时允许熄屏（只有外壳 App 能做到；浏览器里忽略） */
export function keepScreenOn(on: boolean) {
  const b = bridge()
  if (b && typeof b.keepScreenOn === 'function') {
    try {
      b.keepScreenOn(on)
    } catch (e) {
      // 忽略
    }
  }
}

/** 把店内网关技师页的入口（带凭证）存进外壳：页面整个打不开时外壳直接打开它；空串 = 清掉 */
export function saveOfflineEntry(url: string) {
  const b = bridge()
  if (b && typeof b.saveOfflineEntry === 'function') {
    try {
      b.saveOfflineEntry(url)
    } catch (e) {
      // 忽略
    }
  }
}

/** 外壳定时唤醒时调用的钩子 */
export function setWatchTick(fn: (() => void) | null) {
  // #ifdef H5
  ;(window as unknown as { MoozuWatchTick?: (() => void) | null }).MoozuWatchTick = fn
  // #endif
}

const K_DEDUP = 'moozu.watch.events'

/** 已提醒事件去重表（存本地，页面刷新 / 外壳重启后不重复振动） */
export function loadDedup(): EventDedup {
  const v = uni.getStorageSync(K_DEDUP)
  return new EventDedup(Array.isArray(v) ? (v as string[]) : [])
}

export function saveDedup(d: EventDedup) {
  uni.setStorageSync(K_DEDUP, d.list())
}

const K_ROUND = 'moozu.watch.round'

/** 圆屏：内容缩到中间安全区（外壳 / 链接带 ?round=1 时记住；?round=0 取消） */
export function roundScreen(q?: string): boolean {
  if (q === '1' || q === '0') uni.setStorageSync(K_ROUND, q)
  return uni.getStorageSync(K_ROUND) === '1'
}
