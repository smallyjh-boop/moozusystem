<template>
  <view class="container">
    <LangSwitch />
    <view v-if="error" class="error" data-testid="home-error">{{ error }}</view>
    <view v-if="room" class="card room-card">
      <text class="muted">{{ room.storeName }}</text>
      <text class="room-name" data-testid="room-name">{{ room.roomName || room.roomNo }}</text>
      <view class="row">
        <text class="muted">{{ room.floorName || '' }}</text>
        <text class="muted">{{ t('room.openFor', { m: room.openMinutes || 0 }) }}</text>
      </view>
      <view v-if="!room.member && loginable" class="row">
        <text class="muted">{{ t('home.loginHint') }}</text>
        <text class="btn btn-small" data-testid="home-login" @click="go('member')">{{ t('member.login') }}</text>
      </view>
    </view>

    <view v-for="o in offers" :key="o.extensionId" class="card overtime" data-testid="overtime-offer">
      <text class="card-title">{{ t('home.overtimeTitle') }}</text>
      <text class="muted">{{
        t('home.overtimeDetail', {
          item: o.itemName,
          tech: o.techNo || '-',
          units: o.units,
          amount: money(o.amount, o.currency),
          expires: hhmmInZone(o.expiresAtUtc, o.timezone)
        })
      }}</text>
      <view :class="['btn', { 'btn-disabled': confirming }]" data-testid="overtime-confirm" @click="confirmOffer(o.extensionId)">
        {{ t('home.overtimeConfirm') }}
      </view>
    </view>

    <view class="grid">
      <view class="tile" data-testid="tile-map" @click="go('map')">
        <text class="tile-icon">🗺️</text>
        <text class="tile-text">{{ t('home.map') }}</text>
      </view>
      <view class="tile" data-testid="tile-karaoke" @click="go('karaoke')">
        <text class="tile-icon">🎤</text>
        <text class="tile-text">{{ t('home.karaoke') }}</text>
      </view>
      <view class="tile" data-testid="tile-service" @click="go('service')">
        <text class="tile-icon">🍺</text>
        <text class="tile-text">{{ t('home.service') }}</text>
      </view>
      <view class="tile" @click="callWaiter">
        <text class="tile-icon">🔔</text>
        <text class="tile-text">{{ t('home.callWaiter') }}</text>
      </view>
      <view class="tile" data-testid="tile-member" @click="go('member')">
        <text class="tile-icon">👤</text>
        <text class="tile-text">{{ t('home.member') }}</text>
      </view>
      <view class="tile" data-testid="tile-bill" @click="go('bill')">
        <text class="tile-icon">🧾</text>
        <text class="tile-text">{{ t('home.bill') }}</text>
      </view>
      <view class="tile" data-testid="tile-reserve" @click="go('reserve')">
        <text class="tile-icon">📅</text>
        <text class="tile-text">{{ t('reserve.next') }}</text>
      </view>
    </view>
    <view v-if="isMember" class="btn btn-ghost" data-testid="subscribe" @click="doSubscribe">
      {{ t('home.subscribe') }}
    </view>
    <view class="muted tip">{{ t('home.extensionTip') }}</view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import {
  callServiceAuto,
  confirmOvertime,
  isLoggedIn,
  OfflineOrderError,
  overtimeOffers,
  type OvertimeOffer,
  type RoomInfo
} from '@/api/customer'
import type { Id } from '@/api/request'
import { getCustomer } from '@/api/context'
import { canLogin, subscribe } from '@/api/wx'
import { money, t } from '@/locale'
import { errorText } from '@/utils/errors'
import { hhmmInZone } from '@/utils/time'
import { currentRoom } from './room-cache'

const room = ref<RoomInfo | null>(null)
const error = ref('')
const loginable = ref(false)
const isMember = ref(isLoggedIn())
/** 系统发起的超时加钟邀请（技师超时未下钟、门店开启了 clock.overtime.offerExtension） */
const offers = ref<OvertimeOffer[]>([])
const confirming = ref(false)

async function confirmOffer(id: Id) {
  if (confirming.value) return
  confirming.value = true
  error.value = ''
  try {
    await confirmOvertime(id)
    uni.showToast({ title: t('home.overtimeConfirmed'), icon: 'success' })
    offers.value = await overtimeOffers().catch(() => [])
  } catch (e) {
    error.value = errorText(e)
  } finally {
    confirming.value = false
  }
}

async function load() {
  error.value = ''
  try {
    room.value = await currentRoom(true)
    uni.setNavigationBarTitle({ title: room.value.roomName || room.value.roomNo })
    const c = getCustomer()
    if (c) loginable.value = await canLogin(c.tenantId)
    isMember.value = isLoggedIn()
    offers.value = await overtimeOffers().catch(() => [])
  } catch (e) {
    error.value = errorText(e)
  }
}

onShow(load)

function go(page: string) {
  uni.navigateTo({ url: '/pages-customer/' + page })
}

async function callWaiter() {
  try {
    // 门店断网时自动改走店内网关（G3）
    const r = await callServiceAuto('WAITER')
    if (r.mode === 'REDIRECTED') return
    uni.showToast({ title: t(r.mode === 'OFFLINE' ? 'service.offlineCalled' : 'service.called'), icon: r.mode === 'OFFLINE' ? 'none' : 'success' })
  } catch (e) {
    if (e instanceof OfflineOrderError) {
      error.value = t(e.reason === 'NO_PASS' ? 'service.offlineCallHint' : 'service.offlineCallWifi')
      return
    }
    error.value = errorText(e)
  }
}

/** 订阅"加钟待确认""账单待付"（一次性订阅：每同意一次可收一条） */
async function doSubscribe() {
  try {
    const r = await subscribe(['CLOCK_EXTENSION_PENDING', 'BILL_DUE'])
    uni.showToast({ title: Object.keys(r).length ? t('home.subscribed') : t('home.subscribeDenied'), icon: 'none' })
  } catch (e) {
    error.value = errorText(e)
  }
}
</script>

<style scoped>
.overtime {
  border: 1px solid #f5a623;
}
.room-name {
  font-size: 22px;
  font-weight: 700;
  color: #3b2a63;
  display: block;
  margin: 6px 0;
}
.tip {
  margin-top: 14px;
  text-align: center;
}
</style>
