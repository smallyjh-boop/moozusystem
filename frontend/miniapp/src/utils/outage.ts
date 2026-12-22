/** 断网判定：第一次网络失败起持续 10 秒、至少两次失败、期间没有一次成功，才算断网（一时抖动不切换） */
export const OUTAGE_MS = 10_000

export class OutageTracker {
  private since = -1
  private count = 0

  ok() {
    this.since = -1
    this.count = 0
  }

  fail(now: number): boolean {
    if (this.since < 0) this.since = now
    this.count++
    return this.count >= 2 && now - this.since >= OUTAGE_MS
  }

  get suspicious() {
    return this.count > 0
  }
}
