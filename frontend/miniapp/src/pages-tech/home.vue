<template>
  <view class="container">
    <LangSwitch />
    <view v-if="gatewayMode" class="notice" data-testid="gateway-mode">{{ t('tech.home.gatewayMode') }}</view>
    <view v-if="error" class="error" data-testid="tech-error">{{ error }}</view>
    <view v-if="me" class="card">
      <view class="row">
        <text class="card-title">{{ t('tech.home.techNo', { no: me.techNo }) }}</text>
        <text class="tag" data-testid="work-status">{{ t('tech.status.' + me.workStatus) }}</text>
      </view>
      <text class="muted">{{ storeName }}</text>
      <view v-if="me.workStatus === 'IDLE'" class="queue" data-testid="queue-position">
        {{ t('tech.home.queue', { pos: me.queuePosition || '-', n: me.idleCount }) }}
      </view>
      <view class="actions">
        <view v-if="me.workStatus === 'OFF' || me.workStatus === 'RESTING'" class="btn btn-small" data-testid="btn-on-duty" @click="work('IDLE')">
          {{ me.workStatus === 'OFF' ? t('tech.home.onDuty') : t('tech.home.backFromRest') }}
        </view>
        <view v-if="me.workStatus === 'IDLE'" class="btn btn-small btn-ghost" @click="work('RESTING')">
          {{ t('tech.home.rest') }}
        </view>
        <view v-if="me.workStatus === 'IDLE' || me.workStatus === 'RESTING'" class="btn btn-small btn-danger" @click="work('OFF')">
          {{ t('tech.home.offDuty') }}
        </view>
      </view>
    </view>

    <view v-if="clock" class="card" data-testid="current-clock">
      <text class="card-title">{{ t('tech.home.current') }}</text>
      <view v-if="clock.roomNo" class="room-no" data-testid="clock-room">{{ clock.roomName || clock.roomNo }}</view>
      <view class="row">
        <text>{{ clock.itemName }}</text>
        <text class="tag" data-testid="clock-status">{{ t('tech.clockStatus.' + clock.status) }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('tech.home.dispatchType.' + clock.dispatchType) }}</text>
        <text v-if="clock.extensionUnits" class="muted">{{ t('tech.home.extended', { n: clock.extensionUnits }) }}</text>
      </view>
      <view v-if="remaining !== null" class="remaining" :class="{ over: remaining < 0 }">
        {{ remaining >= 0 ? t('tech.home.remaining', { t: fmt(remaining) }) : t('tech.home.overtime', { t: fmt(-remaining) }) }}
      </view>
      <view v-if="clock.status === 'DISPATCHED'" class="btn" data-testid="btn-report-start" @click="start">
        {{ t('tech.home.reportStart') }}
      </view>
      <template v-if="clock.status === 'IN_SERVICE'">
        <view class="btn btn-ghost" data-testid="btn-request-ext" @click="requestExt">
          {{ clock.pendingExtension ? t('tech.home.extPending') : t('tech.home.requestExt') }}
        </view>
        <view class="btn btn-danger" data-testid="btn-report-finish" @click="finish">{{ t('tech.home.reportFinish') }}</view>
      </template>
    </view>
    <view v-else-if="me" class="card muted" data-testid="no-clock">{{ t('tech.home.noClock') }}</view>

    <view v-if="ext" class="card qr-card" data-testid="ext-qr">
      <text class="card-title">{{ t('tech.home.extQrTitle') }}</text>
      <!-- #ifdef MP-WEIXIN -->
      <image v-if="ext.wxacode" class="wxacode" :src="ext.wxacode" mode="aspectFit" />
      <QrCode v-else :text="ext.url" :size="220" />
      <!-- #endif -->
      <!-- #ifndef MP-WEIXIN -->
      <QrCode :text="ext.url" :size="220" />
      <!-- #endif -->
      <text class="muted center">{{ t('tech.home.extQrHint', { m: ext.ttl }) }}</text>
      <text class="ext-url" data-testid="ext-url">{{ ext.url }}</text>
      <view class="btn btn-small btn-ghost" @click="ext = null">{{ t('common.close') }}</view>
    </view>

    <view class="btn btn-ghost" @click="goPerf">{{ t('tech.home.performance') }}</view>
    <view class="muted center logout" @click="doLogout">{{ t('tech.home.logout') }}</view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onHide, onShow, onUnload } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import QrCode from '@/components/QrCode.vue'
import { getTech } from '@/api/context'
import { logout, myStatus, reportFinish, reportStart, requestExtensionQr, setWorkStatus, type MyStatus } from '@/api/tech'
import { isGatewayMode } from '@/api/staffOffline'
import { t } from '@/locale'

const me = ref<MyStatus | null>(null)
const error = ref('')
/** 断网，已改走店内网关（小程序；H5 直接跳到网关页） */
const gatewayMode = ref(false)
const now = ref(Date.now())
const loadedAt = ref(Date.now())
const ext = ref<{ url: string; ttl: number; wxacode?: string } | null>(null)
const storeName = getTech()?.storeName || ''
let timer: ReturnType<typeof setInterval> | null = null
let tick = 0
/** 上次没拉到：改为每 4 秒重试，断网约 10 秒就能切到店内网关 */
let failing = false

const clock = computed(() => me.value?.currentClock || null)
// 剩余秒数：以服务端返回值为准，本地按经过时间递减（避免手机时钟不准）
const remaining = computed(() => {
  const r = clock.value?.remainingSeconds
  if (r === undefined || r === null) return null
  return r - Math.floor((now.value - loadedAt.value) / 1000)
})

function fmt(sec: number) {
  const m = Math.floor(sec / 60)
  const s = sec % 60
  return m + ':' + (s < 10 ? '0' + s : s)
}

async function load() {
  if (!getTech()?.storeId) {
    uni.redirectTo({ url: '/pages-tech/login' })
    return
  }
  try {
    me.value = await myStatus()
    failing = false
    loadedAt.value = Date.now()
    error.value = ''
  } catch (e) {
    error.value = (e as Error).message
    failing = true
  }
  gatewayMode.value = isGatewayMode()
}

onShow(() => {
  load()
  if (!timer) {
    timer = setInterval(() => {
      now.value = Date.now()
      // 每 8 秒刷新一次（派钟、顾客确认加钟后自动更新）；TODO 改为推送
      if (++tick % (failing ? 4 : 8) === 0) load()
    }, 1000)
  }
})
const stop = () => {
  if (timer) clearInterval(timer)
  timer = null
}
onHide(stop)
onUnload(stop)

async function run(fn: () => Promise<unknown>, ok: string) {
  try {
    await fn()
    uni.showToast({ title: ok, icon: 'none' })
    await load()
  } catch (e) {
    error.value = (e as Error).message
  }
}

const work = (s: 'IDLE' | 'RESTING' | 'OFF') => run(() => setWorkStatus(s), t('tech.status.' + s))
const start = () => run(() => reportStart(clock.value!.orderId), t('tech.home.started'))

function finish() {
  uni.showModal({
    title: t('tech.home.reportFinish'),
    content: t('tech.home.finishConfirm'),
    success: (r) => {
      if (r.confirm) run(() => reportFinish(clock.value!.orderId), t('tech.home.finished'))
    }
  })
}

/** 发起加钟：出加钟确认码（小程序码 / H5 链接二维码），见 requestExtensionQr */
async function requestExt() {
  if (!clock.value) return
  try {
    const r = await requestExtensionQr(clock.value.orderId, 1)
    if (r.applied) {
      uni.showToast({ title: t('tech.home.extApplied'), icon: 'none' })
    } else if (r.url) {
      ext.value = { url: r.url, ttl: r.ttl || 10, wxacode: r.wxacode }
    }
    await load()
  } catch (e) {
    error.value = (e as Error).message
  }
}

function goPerf() {
  uni.navigateTo({ url: '/pages-tech/performance' })
}

function doLogout() {
  logout()
  uni.reLaunch({ url: '/pages/index/index' })
}
</script>

<style scoped>
.notice {
  background: #fff3dd;
  color: #8a4f00;
  border-radius: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  font-size: 13px;
}
.queue {
  margin-top: 8px;
  font-size: 16px;
  color: #3b2a63;
  font-weight: 600;
}
.actions {
  display: flex;
  margin-top: 8px;
}
.actions .btn-small {
  margin: 0 6px 0 0;
}
.remaining {
  font-size: 22px;
  font-weight: 700;
  color: #3b2a63;
  text-align: center;
  margin: 10px 0;
}
.remaining.over {
  color: #e5484d;
}
.qr-card {
  text-align: center;
}
.center {
  display: block;
  text-align: center;
}
.ext-url {
  display: block;
  font-size: 10px;
  color: #aaa;
  word-break: break-all;
  margin: 6px 0;
}
.logout {
  margin-top: 16px;
}
.room-no {
  font-size: 18px;
  font-weight: 700;
  color: #3b2a63;
  margin-bottom: 4px;
}
.wxacode {
  width: 220px;
  height: 220px;
  display: block;
  margin: 0 auto;
}
</style>
