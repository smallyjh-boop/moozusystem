/** UTC 毫秒 → 门店时区 HH:mm；运行环境不支持 Intl 时区时退回手机本地时间（与加钟确认页相同的做法） */
export function hhmmInZone(ms: number, zone?: string | null): string {
  const d = new Date(ms)
  const p = (n: number) => (n < 10 ? '0' + n : '' + n)
  if (zone && typeof Intl !== 'undefined' && Intl.DateTimeFormat) {
    try {
      const parts = new Intl.DateTimeFormat('en-GB', {
        timeZone: zone,
        hour: '2-digit',
        minute: '2-digit',
        hourCycle: 'h23'
      }).formatToParts(d)
      const h = parts.find((x) => x.type === 'hour')?.value
      const m = parts.find((x) => x.type === 'minute')?.value
      if (h && m) return (h === '24' ? '00' : h) + ':' + m
    } catch (e) {
      // 不认识的时区名：退回本地时间
    }
  }
  return p(d.getHours()) + ':' + p(d.getMinutes())
}
