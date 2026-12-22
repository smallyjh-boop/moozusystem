// 员工断网页自带的 SHA-256 / HMAC：标准向量 + 与 Go / Java 共用的请求签名向量。运行：node --test（Go 测试 TestStaffPageCrypto 会调用）
const { test } = require('node:test')
const assert = require('node:assert/strict')
const path = require('path')
const node = require('crypto')
const c = require('./crypto.js')
const v = require(path.join(__dirname, '../../../../backend/moozu-module-device/src/test/resources/staff-offline-pass/vectors.json'))

test('SHA-256：FIPS 180-4 标准向量', () => {
  assert.equal(c.sha256Hex(''), 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855')
  assert.equal(c.sha256Hex('abc'), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad')
  assert.equal(c.sha256Hex('abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq'), '248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1')
  for (const n of [54, 55, 56, 63, 64, 65, 119, 120, 5000]) {
    assert.equal(c.sha256Hex('x'.repeat(n)), node.createHash('sha256').update('x'.repeat(n)).digest('hex'))
  }
})

test('HMAC-SHA256：RFC 4231 标准向量', () => {
  assert.equal(c.hmacHex('Jefe', 'what do ya want for nothing?'), '5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843')
  for (const k of ['k', '中文密钥', 'k'.repeat(64), 'k'.repeat(65), 'k'.repeat(200)]) {
    assert.equal(c.hmacHex(k, '内容'), node.createHmac('sha256', k).update('内容').digest('hex'))
  }
})

test('请求签名：与网关、云端共用的向量', () => {
  for (const r of v.requests) assert.equal(c.signRequest(r.key, r.method, r.uri, r.ts, r.nonce, r.body), r.sign)
})
