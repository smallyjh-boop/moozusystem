// 手表提醒事件单元测试：node --experimental-strip-types --test scripts/test-watch.mjs（pnpm test:watch）
import { test } from 'node:test'
import assert from 'node:assert/strict'

const { detectEvents, EventDedup, formatRemaining, WARN_SECONDS } = await import(
  new URL('../src/utils/watchEvents.ts', import.meta.url).pathname
)

const fire = (dedup, clock, remaining) =>
  detectEvents(clock, remaining)
    .filter((e) => dedup.add(e.key))
    .map((e) => e.type)

test('新派钟只提醒一次，上钟后不再提醒', () => {
  const d = new EventDedup()
  const c = { orderId: '9007199254740993', status: 'DISPATCHED', extensionUnits: 0 }
  assert.deepEqual(fire(d, c, null), ['NEW'])
  assert.deepEqual(fire(d, c, null), [])
  assert.deepEqual(fire(d, { ...c, status: 'IN_SERVICE' }, 3600), [])
})

test('离结束 5 分钟和到点各提醒一次', () => {
  const d = new EventDedup()
  const c = { orderId: 7, status: 'IN_SERVICE', extensionUnits: 0 }
  assert.deepEqual(fire(d, c, WARN_SECONDS + 1), [])
  assert.deepEqual(fire(d, c, WARN_SECONDS), ['WARN5'])
  assert.deepEqual(fire(d, c, 120), [])
  assert.deepEqual(fire(d, c, 0), ['DUE'])
  assert.deepEqual(fire(d, c, -30), [])
})

test('直接跳过 5 分钟（轮询间隔内到点）只提醒到点', () => {
  const d = new EventDedup()
  assert.deepEqual(fire(d, { orderId: 8, status: 'IN_SERVICE' }, -3), ['DUE'])
})

test('加钟后按新的结束时间再各提醒一次', () => {
  const d = new EventDedup()
  const c = { orderId: 9, status: 'IN_SERVICE', extensionUnits: 0 }
  assert.deepEqual(fire(d, c, 200), ['WARN5'])
  const ext = { ...c, extensionUnits: 1 }
  assert.deepEqual(fire(d, ext, 3800), [])
  assert.deepEqual(fire(d, ext, 299), ['WARN5'])
  assert.deepEqual(fire(d, ext, -1), ['DUE'])
})

test('不同钟单互不影响；无钟 / 已下钟不提醒', () => {
  const d = new EventDedup()
  assert.deepEqual(fire(d, { orderId: 1, status: 'DISPATCHED' }, null), ['NEW'])
  assert.deepEqual(fire(d, { orderId: 2, status: 'DISPATCHED' }, null), ['NEW'])
  assert.deepEqual(fire(d, null, null), [])
  assert.deepEqual(fire(d, { orderId: 3, status: 'FINISHED' }, -100), [])
})

test('去重表可持久化恢复，并只保留最近 max 个', () => {
  const d = new EventDedup([], 3)
  ;['a', 'b', 'c', 'd'].forEach((k) => d.add(k))
  assert.deepEqual(d.list(), ['b', 'c', 'd'])
  const restored = new EventDedup(d.list(), 3)
  assert.equal(restored.add('c'), false)
  assert.equal(restored.add('a'), true)
})

test('倒计时格式', () => {
  assert.equal(formatRemaining(0), '00:00')
  assert.equal(formatRemaining(299), '04:59')
  assert.equal(formatRemaining(-65), '01:05')
  assert.equal(formatRemaining(3725), '1:02:05')
})
