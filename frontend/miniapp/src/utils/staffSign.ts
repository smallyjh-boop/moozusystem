/**
 * 员工断网凭证的请求签名（小程序直连店内网关用，H2）：hex(HMAC-SHA256(key, 方法\n路径含查询\n时间戳\n随机数\nhex(SHA256(请求体))))。
 * 小程序没有 crypto.subtle，自带 SHA-256；与网关员工页 gateway/internal/app/staffpage/crypto.js 同一算法，
 * 测试 scripts/test-staff-sign.mjs 读云端 / 网关共用的向量。
 */
const K: number[] = []
const H0: number[] = []
for (let n = 2; K.length < 64; n++) {
  let prime = true
  for (let d = 2; d * d <= n; d++) if (n % d === 0) prime = false
  if (!prime) continue
  if (H0.length < 8) H0.push((Math.pow(n, 1 / 2) * 4294967296) | 0)
  K.push((Math.pow(n, 1 / 3) * 4294967296) | 0)
}

function utf8(s: string): number[] {
  const out: number[] = []
  const e = encodeURIComponent(s)
  for (let i = 0; i < e.length; i++) {
    if (e[i] === '%') {
      out.push(parseInt(e.slice(i + 1, i + 3), 16))
      i += 2
    } else out.push(e.charCodeAt(i))
  }
  return out
}

const rotr = (x: number, n: number) => (x >>> n) | (x << (32 - n))

function sha256(msg: number[]): number[] {
  const m = msg.slice()
  m.push(0x80)
  while (m.length % 64 !== 56) m.push(0)
  const bits = msg.length * 8
  for (let i = 7; i >= 0; i--) m.push(Math.floor(bits / Math.pow(2, 8 * i)) & 255)
  const h = H0.slice()
  const w = new Array<number>(64)
  for (let off = 0; off < m.length; off += 64) {
    for (let i = 0; i < 16; i++) {
      const p = off + i * 4
      w[i] = (m[p] << 24) | (m[p + 1] << 16) | (m[p + 2] << 8) | m[p + 3]
    }
    for (let i = 16; i < 64; i++) {
      const x = w[i - 15]
      const y = w[i - 2]
      w[i] = (w[i - 16] + (rotr(x, 7) ^ rotr(x, 18) ^ (x >>> 3)) + w[i - 7] + (rotr(y, 17) ^ rotr(y, 19) ^ (y >>> 10))) | 0
    }
    let [a, b, c, d, e, f, g, k] = h
    for (let i = 0; i < 64; i++) {
      const t1 = (k + (rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i]) | 0
      const t2 = ((rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)) + ((a & b) ^ (a & c) ^ (b & c))) | 0
      k = g
      g = f
      f = e
      e = (d + t1) | 0
      d = c
      c = b
      b = a
      a = (t1 + t2) | 0
    }
    const v = [a, b, c, d, e, f, g, k]
    for (let i = 0; i < 8; i++) h[i] = (h[i] + v[i]) | 0
  }
  const out: number[] = []
  h.forEach((x) => out.push((x >>> 24) & 255, (x >>> 16) & 255, (x >>> 8) & 255, x & 255))
  return out
}

const hex = (b: number[]) => b.map((x) => ('0' + x.toString(16)).slice(-2)).join('')

export const sha256Hex = (s: string) => hex(sha256(utf8(s)))

export function hmacHex(key: string, s: string): string {
  let k = utf8(key)
  if (k.length > 64) k = sha256(k)
  while (k.length < 64) k.push(0)
  const inner = sha256(k.map((x) => x ^ 0x36).concat(utf8(s)))
  return hex(sha256(k.map((x) => x ^ 0x5c).concat(inner)))
}

export const signRequest = (key: string, method: string, uri: string, ts: string, nonce: string, body: string) =>
  hmacHex(key, [method.toUpperCase(), uri, ts, nonce, sha256Hex(body)].join('\n'))
