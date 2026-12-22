<template>
  <view :class="['watch', { round }]">
    <!-- 提醒（新派钟 / 离结束 5 分钟 / 到点 / 加钟成功）：全屏闪一下，点一下或几秒后自动关闭 -->
    <view v-if="alert" :class="['overlay', 'alert', 'alert-' + alert.type]" data-testid="watch-alert" @click="alert = null">
      <text class="alert-title">{{ t('tech.watch.alert.' + alert.type) }}</text>
      <text v-if="alert.sub" class="alert-sub">{{ alert.sub }}</text>
      <text class="hint">{{ t('tech.watch.tapClose') }}</text>
    </view>

    <!-- 加钟：选 1 / 2 个钟 -->
    <view v-else-if="extChoose" class="overlay" data-testid="watch-ext-choose">
      <text class="label">{{ t('tech.watch.extChoose') }}</text>
      <view class="row2">
        <view class="btn-w btn-ext" data-testid="watch-ext-1" @click="doExtension(1)">{{ t('tech.watch.extUnits', { n: 1 }) }}</view>
        <view class="btn-w btn-ext" data-testid="watch-ext-2" @click="doExtension(2)">{{ t('tech.watch.extUnits', { n: 2 }) }}</view>
      </view>
      <view class="btn-w btn-plain" @click="extChoose = false">{{ t('tech.watch.cancel') }}</view>
    </view>

    <!-- 加钟确认码：全屏二维码，顾客扫码确认后自动返回 -->
    <view v-else-if="extQr" class="overlay qr-box" data-testid="watch-ext-qr" :data-url="extQr.url" @click="closeQr">
      <!-- #ifdef MP-WEIXIN -->
      <image v-if="extQr.wxacode" class="wxacode" :src="extQr.wxacode" mode="aspectFit" :style="{ width: qrSize + 'px', height: qrSize + 'px' }" />
      <QrCode v-else :text="extQr.url" :size="qrSize" />
      <!-- #endif -->
      <!-- #ifndef MP-WEIXIN -->
      <QrCode :text="extQr.url" :size="qrSize" />
      <!-- #endif -->
      <text class="hint">{{ t('tech.watch.extScan') }}</text>
    </view>

    <template v-else-if="me">
      <!-- 有钟 -->
      <view v-if="clock" class="main" data-testid="watch-clock">
        <view class="head">
          <text class="room" data-testid="watch-room">{{ clock.roomNo || clock.roomName || '-' }}</text>
          <text v-if="clock.extensionUnits" class="badge">{{ t('tech.watch.extended', { n: clock.extensionUnits }) }}</text>
        </view>
        <text class="item">{{ clock.itemName }}</text>
        <text
          v-if="clock.status === 'IN_SERVICE' && remaining !== null"
          :class="['countdown', { warn: remaining <= 300 && remaining > 0, over: remaining <= 0 }]"
          data-testid="watch-remaining"
        >{{ remaining <= 0 ? '+' : '' }}{{ formatRemaining(remaining) }}</text>
        <text v-else class="state" data-testid="watch-waiting">{{ t('tech.watch.waiting') }}</text>
        <view class="actions">
          <HoldButton
            v-if="clock.status === 'DISPATCHED'"
            class="grow"
            :label="t('tech.watch.start')"
            :hint="t('tech.watch.hold')"
            kind="primary"
            testid="watch-start"
            :disabled="busy"
            @done="start"
          />
          <template v-else-if="clock.status === 'IN_SERVICE'">
            <view :class="['btn-w', 'btn-ext', 'half', { disabled: busy }]" data-testid="watch-ext" @click="openExt">{{ t('tech.watch.ext') }}</view>
            <HoldButton
              class="half"
              :label="t('tech.watch.finish')"
              :hint="t('tech.watch.hold')"
              kind="danger"
              testid="watch-finish"
              :disabled="busy"
              @done="finish"
            />
          </template>
        </view>
      </view>

      <!-- 空闲：排队位置 + 上班 / 休息 / 下班 -->
      <view v-else class="main" data-testid="watch-idle">
        <text class="sub">{{ t('tech.home.techNo', { no: me.techNo }) }} · <text data-testid="watch-status">{{ t('tech.watch.status.' + me.workStatus) }}</text></text>
        <template v-if="me.workStatus === 'IDLE'">
          <text class="queue" data-testid="watch-queue">{{ t('tech.watch.queue', { pos: me.queuePosition || '-' }) }}</text>
          <text class="sub">{{ t('tech.watch.queueLabel') }} · {{ t('tech.watch.idleCount', { n: me.idleCount }) }}</text>
        </template>
        <text v-else class="queue">{{ t('tech.watch.status.' + me.workStatus) }}</text>
        <view class="actions">
          <view v-if="me.workStatus !== 'IDLE'" :class="['btn-w', 'btn-on', 'grow', { disabled: busy }]" data-testid="watch-on-duty" @click="work('IDLE')">
            {{ t('tech.watch.onDuty') }}
          </view>
          <view v-if="me.workStatus === 'IDLE'" :class="['btn-w', 'btn-plain', 'grow', { disabled: busy }]" data-testid="watch-rest" @click="work('RESTING')">
            {{ t('tech.watch.rest') }}
          </view>
          <view v-if="me.workStatus !== 'OFF'" :class="['btn-w', 'btn-off', 'grow', { disabled: busy }]" data-testid="watch-off-duty" @click="work('OFF')">
            {{ t('tech.watch.offDuty') }}
          </view>
        </view>
      </view>
    </template>
    <view v-else class="main">
      <text class="sub">{{ t('tech.watch.loading') }}</text>
    </view>

    <text v-if="offline" class="net" data-testid="watch-offline">{{ t('tech.watch.offline') }}</text>
    <text v-else-if="error" class="net" data-testid="watch-error">{{ error }}</text>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad, onUnload } from '@dcloudio/uni-app'
import HoldButton from '@/components/HoldButton.vue'
import QrCode from '@/components/QrCode.vue'
import { getTech } from '@/api/context'
import { ApiError, type Id } from '@/api/request'
import { myStatus, reportFinish, reportStart, requestExtensionQr, setWorkStatus, type MyStatus } from '@/api/tech'
import { setLocale, t, type Locale } from '@/locale'
import { keepScreenOn, loadDedup, roundScreen, saveDedup, setWatchTick, vibrate } from '@/utils/watch'
import { detectEvents, formatRemaining } from '@/utils/watchEvents'

/**
 * 技师端手表版（docs/watch-app-plan.md）：一屏不滚动，240×240 到 410×502，方屏 / 圆屏（?round=1 内容缩到中间安全区）。
 * 每 5 秒查一次"我的钟"；新派钟、离结束 5 分钟、到点振动（外壳 JS 桥 → navigator.vibrate → 只做视觉提醒），同一事件只振一次。
 * 只显示钟数，不显示提成金额。
 */
const POLL_MS = 5000
const ALERT_MS = 5000

type AlertType = 'NEW' | 'WARN5' | 'DUE' | 'EXT_OK'

const me = ref<MyStatus | null>(null)
const error = ref('')
const offline = ref(false)
const busy = ref(false)
const now = ref(Date.now())
const loadedAt = ref(Date.now())
const alert = ref<{ type: AlertType; sub?: string } | null>(null)
const extChoose = ref(false)
const extQr = ref<{ url: string; wxacode?: string; expiresAt: number } | null>(null)
/** 发起加钟时的已加钟数：轮询发现变多 = 顾客已确认 */
let extWatch: { orderId: string; units: number } | null = null
const round = ref(false)
const dedup = loadDedup()
let pollTimer: ReturnType<typeof setInterval> | null = null
let tickTimer: ReturnType<typeof setInterval> | null = null
let alertTimer: ReturnType<typeof setTimeout> | null = null
let screenOn: boolean | null = null
let leaving = false

const clock = computed(() => me.value?.currentClock || null)
// 剩余秒数：以服务端返回值为准，本地按经过时间递减（避免手表时钟不准）
const remaining = computed(() => {
  const r = clock.value?.remainingSeconds
  if (r === undefined || r === null) return null
  return r - Math.floor((now.value - loadedAt.value) / 1000)
})

const qrSize = computed(() => {
  let w = 240
  let h = 240
  try {
    const s = uni.getSystemInfoSync()
    w = s.windowWidth
    h = s.windowHeight
  } catch (e) {
    // 用默认值
  }
  return Math.floor(Math.min(w, h * 0.85) * (round.value ? 0.62 : 0.8))
})

function showAlert(type: AlertType, sub?: string) {
  alert.value = { type, sub }
  if (alertTimer) clearTimeout(alertTimer)
  alertTimer = setTimeout(() => {
    alert.value = null
  }, ALERT_MS)
}

/** 检查提醒事件（轮询后和每秒倒计时都会调用），每个事件只振一次 */
function checkEvents() {
  for (const e of detectEvents(clock.value, remaining.value)) {
    if (!dedup.add(e.key)) continue
    saveDedup(dedup)
    vibrate(e.ms)
    showAlert(e.type, e.type === 'NEW' ? clock.value?.roomNo || clock.value?.roomName : undefined)
  }
}

function goLogin() {
  if (leaving) return
  leaving = true
  uni.redirectTo({ url: '/pages-tech/login?to=watch' })
}

async function load() {
  if (!getTech()?.storeId) {
    goLogin()
    return
  }
  try {
    const r = await myStatus()
    me.value = r
    loadedAt.value = Date.now()
    now.value = Date.now()
    offline.value = false
    error.value = ''
    afterLoad()
  } catch (e) {
    if (e instanceof ApiError && e.code === 401) {
      // 刷新令牌也失效（30 天）或密码被改：重新登录
      goLogin()
      return
    }
    if (e instanceof ApiError && (e.code === -1 || e.code >= 500)) offline.value = true
    else error.value = (e as Error).message
  }
}

function afterLoad() {
  const c = clock.value
  // 加钟确认码：顾客确认后（已加钟数变多）自动返回并提示成功；钟没了也关掉
  if (extWatch) {
    if (!c || String(c.orderId) !== extWatch.orderId) {
      extWatch = null
      extQr.value = null
    } else if ((c.extensionUnits || 0) > extWatch.units) {
      extWatch = null
      extQr.value = null
      showAlert('EXT_OK', t('tech.watch.extended', { n: c.extensionUnits }))
    }
  }
  if (extQr.value && Date.now() > extQr.value.expiresAt) closeQr()
  // 有钟时常亮、空闲时允许熄屏（外壳 App 实现）
  const on = !!c
  if (screenOn !== on) {
    screenOn = on
    keepScreenOn(on)
  }
  checkEvents()
}

async function run(fn: () => Promise<unknown>) {
  if (busy.value) return false
  busy.value = true
  try {
    await fn()
    error.value = ''
    return true
  } catch (e) {
    error.value = (e as Error).message
    return false
  } finally {
    busy.value = false
    await load()
  }
}

const work = (s: 'IDLE' | 'RESTING' | 'OFF') => run(() => setWorkStatus(s))
const start = () => clock.value && run(() => reportStart(clock.value!.orderId))
const finish = () => clock.value && run(() => reportFinish(clock.value!.orderId))

function openExt() {
  if (!busy.value) extChoose.value = true
}

async function doExtension(units: number) {
  extChoose.value = false
  const c = clock.value
  if (!c) return
  const orderId: Id = c.orderId
  const before = c.extensionUnits || 0
  await run(async () => {
    const r = await requestExtensionQr(orderId, units)
    if (r.applied) {
      showAlert('EXT_OK')
    } else if (r.url) {
      extWatch = { orderId: String(orderId), units: before }
      extQr.value = { url: r.url, wxacode: r.wxacode, expiresAt: Date.now() + (r.ttl || 10) * 60000 }
    }
  })
}

function closeQr() {
  extQr.value = null
  extWatch = null
}

function stopTimers() {
  if (pollTimer) clearInterval(pollTimer)
  if (tickTimer) clearInterval(tickTimer)
  if (alertTimer) clearTimeout(alertTimer)
  pollTimer = tickTimer = alertTimer = null
  setWatchTick(null)
}

onLoad((q) => {
  const query = (q || {}) as Record<string, string>
  if (query.lang && ['zh', 'en', 'th'].includes(query.lang)) setLocale(query.lang as Locale)
  round.value = roundScreen(query.round)
  load()
  // 页面隐藏（手表熄屏）时也继续轮询：外壳 App 用前台服务 + 唤醒锁保证进程不被挂起
  pollTimer = setInterval(load, POLL_MS)
  tickTimer = setInterval(() => {
    now.value = Date.now()
    if (me.value) checkEvents()
  }, 1000)
  // 外壳定时唤醒时立即查一次
  setWatchTick(() => {
    load()
  })
})
onUnload(stopTimers)
</script>

<style scoped>
.watch {
  --u: 1vmin;
  position: fixed;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  background: #0f0b1a;
  color: #fff;
  box-sizing: border-box;
  padding: calc(var(--u) * 4);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  user-select: none;
  -webkit-user-select: none;
}
/* 圆屏：内容放在内接正方形（约 70%）里 */
.watch.round {
  --u: 0.72vmin;
  padding: 15vmin;
}
.main {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: stretch;
  text-align: center;
  min-height: 0;
}
.head {
  display: flex;
  align-items: baseline;
  justify-content: center;
}
.room {
  font-size: calc(var(--u) * 15);
  font-weight: 800;
  line-height: 1.1;
}
.badge {
  margin-left: calc(var(--u) * 2);
  font-size: calc(var(--u) * 5);
  color: #ffd166;
}
.item {
  font-size: calc(var(--u) * 6);
  color: #c9c3dc;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.countdown {
  font-size: calc(var(--u) * 20);
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  line-height: 1.15;
  margin: calc(var(--u) * 1) 0;
}
.countdown.warn {
  color: #ffd166;
}
.countdown.over {
  color: #ff6b6b;
}
.state {
  font-size: calc(var(--u) * 9);
  color: #ffd166;
  margin: calc(var(--u) * 3) 0;
}
.sub {
  font-size: calc(var(--u) * 5.5);
  color: #c9c3dc;
}
.queue {
  font-size: calc(var(--u) * 17);
  font-weight: 800;
  line-height: 1.2;
}
.actions {
  display: flex;
  margin-top: calc(var(--u) * 3);
  height: calc(var(--u) * 22);
}
.actions > * {
  margin: 0 calc(var(--u) * 1);
}
.grow {
  flex: 1;
}
.half {
  flex: 1;
}
.btn-w {
  border-radius: calc(var(--u) * 4);
  font-size: calc(var(--u) * 8);
  font-weight: 700;
  color: #fff;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  min-height: calc(var(--u) * 18);
}
.btn-ext {
  background: #6b4fbb;
}
.btn-on {
  background: #2f7d4f;
}
.btn-off {
  background: #b3363b;
}
.btn-plain {
  background: #3a3350;
}
.disabled {
  opacity: 0.45;
}
.overlay {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
}
.overlay .row2 {
  display: flex;
  width: 100%;
  margin: calc(var(--u) * 4) 0;
}
.overlay .row2 .btn-w {
  flex: 1;
  margin: 0 calc(var(--u) * 1.5);
  min-height: calc(var(--u) * 24);
}
.overlay > .btn-plain {
  width: 60%;
}
.label {
  font-size: calc(var(--u) * 8);
  font-weight: 700;
}
.alert-title {
  font-size: calc(var(--u) * 14);
  font-weight: 800;
}
.alert-sub {
  font-size: calc(var(--u) * 12);
  font-weight: 700;
  margin-top: calc(var(--u) * 2);
}
.alert-NEW {
  background: #6b4fbb;
}
.alert-WARN5 {
  background: #9a6b00;
}
.alert-DUE {
  background: #b3363b;
}
.alert-EXT_OK {
  background: #2f7d4f;
}
.alert {
  margin: calc(var(--u) * -4);
}
.round .alert {
  margin: -15vmin;
}
.hint {
  font-size: calc(var(--u) * 5);
  color: #e8e4f3;
  margin-top: calc(var(--u) * 2);
}
.qr-box {
  background: #fff;
  margin: calc(var(--u) * -4);
}
.round .qr-box {
  margin: -15vmin;
}
.qr-box .hint {
  color: #1f1b2e;
}
.net {
  font-size: calc(var(--u) * 4.5);
  color: #ffb3b3;
  text-align: center;
}
</style>
