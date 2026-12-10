<template>
  <view class="container">
    <LangSwitch />
    <view v-if="error" class="error">{{ error }}</view>
    <view v-if="room" class="card room-card">
      <view v-if="room.demo" class="demo-banner">{{ t('common.demoData') }}</view>
      <text class="room-name" data-testid="room-name">{{ room.roomName || room.roomNo }}</text>
      <view class="row">
        <text class="muted">{{ room.floorName || '' }}</text>
        <text class="tag">{{ t('room.status.' + room.baseStatus) }}</text>
      </view>
      <view v-if="room.sessionId" class="row">
        <text class="muted">{{ t('room.openFor', { m: room.openMinutes || 0 }) }}</text>
      </view>
      <view v-else class="muted">{{ t('room.notOpened') }}</view>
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
      <view class="tile" @click="go('service')">
        <text class="tile-icon">🍺</text>
        <text class="tile-text">{{ t('home.service') }}</text>
      </view>
      <view class="tile" @click="callWaiter">
        <text class="tile-icon">🔔</text>
        <text class="tile-text">{{ t('home.callWaiter') }}</text>
      </view>
      <view class="tile" @click="go('member')">
        <text class="tile-icon">👤</text>
        <text class="tile-text">{{ t('home.member') }}</text>
      </view>
      <view class="tile" @click="go('bill')">
        <text class="tile-icon">🧾</text>
        <text class="tile-text">{{ t('home.bill') }}</text>
      </view>
    </view>
    <view class="muted tip">{{ t('home.extensionTip') }}</view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import { callService, enterRoom, type RoomInfo } from '@/api/customer'
import { getCustomer } from '@/api/context'
import { t } from '@/locale'
import { setRoom } from './room-cache'

const room = ref<RoomInfo | null>(null)
const error = ref('')

async function load() {
  if (!getCustomer()) {
    error.value = t('room.noContext')
    return
  }
  try {
    room.value = await enterRoom()
    setRoom(room.value)
    uni.setNavigationBarTitle({ title: room.value.roomName || room.value.roomNo })
  } catch (e) {
    error.value = (e as Error).message
  }
}

onShow(load)

function go(page: string) {
  uni.navigateTo({ url: '/pages-customer/' + page })
}

async function callWaiter() {
  await callService('WAITER')
  uni.showToast({ title: t('service.called'), icon: 'success' })
}
</script>

<style scoped>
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
