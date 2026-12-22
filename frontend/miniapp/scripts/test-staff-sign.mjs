// 员工断网请求签名：标准向量 + 与云端 / 网关共用的向量。pnpm test:staff-sign
import { test } from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import crypto from 'node:crypto'

const { hmacHex, sha256Hex, signRequest } = await import(new URL('../src/utils/staffSign.ts', import.meta.url).pathname)
const { OutageTracker } = await import(new URL('../src/utils/outage.ts', import.meta.url).pathname)
const vectors = JSON.parse(fs.readFileSync(new URL('../../../backend/moozu-module-device/src/test/resources/staff-offline-pass/vectors.json', import.meta.url)))

test('SHA-256 / HMAC 标准向量', () => {
  assert.equal(sha256Hex('abc'), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad')
  assert.equal(hmacHex('Jefe', 'what do ya want for nothing?'), '5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843')
  for (const n of [0, 55, 56, 63, 64, 65, 1000]) {
    const s = '中a'.repeat(n)
    assert.equal(sha256Hex(s), crypto.createHash('sha256').update(s).digest('hex'))
    assert.equal(hmacHex('k' + s, s), crypto.createHmac('sha256', 'k' + s).update(s).digest('hex'))
  }
})

test('请求签名与云端 / 网关共用的向量一致', () => {
  for (const r of vectors.requests) assert.equal(signRequest(r.key, r.method, r.uri, r.ts, r.nonce, r.body), r.sign)
})

test('断网判定：一时抖动不切换，持续 10 秒才切', () => {
  const d = new OutageTracker()
  assert.equal(d.fail(0), false)
  assert.equal(d.fail(5000), false)
  d.ok()
  assert.equal(d.fail(6000), false)
  assert.equal(d.fail(15000), false)
  assert.equal(d.fail(16000), true)
})
