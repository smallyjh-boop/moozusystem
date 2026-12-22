// 断网判定与跳转地址（纯逻辑）：node --experimental-strip-types --test smoke/offline-detector.test.mjs
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { isLanUrl, OfflineDetector, staffPageUrl } from '../src/utils/offline/detector.ts'

test('一时抖动不切换：10 秒内恢复、或失败次数不够都不算断网', () => {
  const d = new OfflineDetector()
  assert.equal(d.fail(1000), false)
  assert.equal(d.fail(3000), false)
  assert.equal(d.fail(9000), false)
  d.ok()
  assert.equal(d.fail(20_000), false, '中间成功过，重新计时')
  assert.equal(d.fail(31_000), false, '够久但只失败两次')
  assert.equal(d.fail(31_500), true)
})

test('只跳私网地址', () => {
  for (const u of ['http://192.168.1.2:8090', 'http://10.0.0.8', 'https://172.31.0.1:8443']) assert.ok(isLanUrl(u), u)
  for (const u of ['', 'http://203.0.113.5:8090', 'http://172.32.0.1', 'http://evil.com', 'http://192.168.1.2.evil.com', 'javascript:alert(1)',
    'http://192.168.1.2:8090/x', 'http://a@192.168.1.2', 'http://192.168.1.999'])
    assert.equal(isLanUrl(u), false, u)
})

test('凭证、key、返回地址都在 # 片段里', () => {
  const u = new URL(staffPageUrl({ pass: 'a.b', key: 'k', gatewayUrl: 'http://10.0.0.8:8090' }, 'https://x.com/a?b=1&c=2#d', 'net'))
  assert.equal(u.search, '')
  assert.equal(u.pathname, '/staff/')
  const q = new URLSearchParams(u.hash.slice(1))
  assert.deepEqual([q.get('pass'), q.get('key'), q.get('back'), q.get('reason')], ['a.b', 'k', 'https://x.com/a?b=1&c=2#d', 'net'])
})
