/**
 * 技师手表提醒事件（纯逻辑，不依赖 uni，可用 node 直接测：scripts/test-watch.mjs）。
 *
 * 事件：NEW 新派钟（钟单处于已派钟）、WARN5 离结束 5 分钟、DUE 到点。
 * 去重：按"钟单编号 + 事件类型"只提醒一次；加钟后结束时间变了，WARN5 / DUE 再按新的结束时间各提醒一次
 * （键里带已加钟数，例如 123:WARN5:1）。
 */

export type WatchEventType = 'NEW' | 'WARN5' | 'DUE'

export interface WatchEvent {
  type: WatchEventType
  key: string
  /** 振动时长（毫秒） */
  ms: number
}

export interface ClockSnapshot {
  orderId: string | number
  status: string
  extensionUnits?: number
}

export const WARN_SECONDS = 5 * 60

export const VIBRATE_MS: Record<WatchEventType, number> = { NEW: 1000, WARN5: 600, DUE: 1500 }

/** 当前钟 + 本地推算的剩余秒数 → 应提醒的事件（未去重） */
export function detectEvents(clock: ClockSnapshot | null | undefined, remaining: number | null | undefined): WatchEvent[] {
  if (!clock) return []
  const id = String(clock.orderId)
  const out: WatchEvent[] = []
  if (clock.status === 'DISPATCHED') out.push({ type: 'NEW', key: id + ':NEW', ms: VIBRATE_MS.NEW })
  if (clock.status === 'IN_SERVICE' && remaining !== null && remaining !== undefined) {
    const round = clock.extensionUnits || 0
    if (remaining <= 0) out.push({ type: 'DUE', key: `${id}:DUE:${round}`, ms: VIBRATE_MS.DUE })
    else if (remaining <= WARN_SECONDS) out.push({ type: 'WARN5', key: `${id}:WARN5:${round}`, ms: VIBRATE_MS.WARN5 })
  }
  return out
}

/** 已提醒过的事件键（保留最近 max 个，可持久化） */
export class EventDedup {
  private seen: string[]
  private readonly max: number

  constructor(seen: string[] = [], max = 200) {
    this.seen = seen.slice(-max)
    this.max = max
  }

  /** 第一次见到返回 true 并记下；见过返回 false */
  add(key: string): boolean {
    if (this.seen.includes(key)) return false
    this.seen.push(key)
    if (this.seen.length > this.max) this.seen.splice(0, this.seen.length - this.max)
    return true
  }

  list(): string[] {
    return this.seen.slice()
  }
}

/** 倒计时显示：mm:ss（超过 1 小时 h:mm:ss），负数取绝对值 */
export function formatRemaining(sec: number): string {
  const v = Math.abs(Math.trunc(sec))
  const h = Math.floor(v / 3600)
  const m = Math.floor((v % 3600) / 60)
  const s = v % 60
  const p = (n: number) => (n < 10 ? '0' + n : '' + n)
  return h ? `${h}:${p(m)}:${p(s)}` : `${p(m)}:${p(s)}`
}
