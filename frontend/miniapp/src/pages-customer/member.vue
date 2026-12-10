<template>
  <view class="container">
    <view v-if="error" class="error">{{ error }}</view>
    <view v-if="profile" class="card profile">
      <view v-if="profile.demo" class="demo-banner">{{ t('member.demoProfile') }}</view>
      <text class="name">{{ profile.nickname || t('member.noNickname') }}</text>
      <view class="row">
        <text class="muted">{{ profile.mobileMasked }}</text>
        <text v-if="profile.levelName" class="tag">{{ profile.levelName }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('member.visits', { n: profile.visitCount || 0 }) }}</text>
        <text class="muted">{{ t('member.spent', { amount: money(profile.totalSpent, profile.currency || 'CNY') }) }}</text>
      </view>
    </view>

    <view v-if="assets" class="card">
      <view class="demo-banner">{{ t('common.mockApi') }}</view>
      <view class="stats">
        <view class="stat">
          <text class="stat-num">{{ money(assets.storedValue, assets.currency) }}</text>
          <text class="muted">{{ t('member.storedValue') }}</text>
        </view>
        <view class="stat">
          <text class="stat-num">{{ assets.points }}</text>
          <text class="muted">{{ t('member.points') }}</text>
        </view>
        <view class="stat">
          <text class="stat-num">{{ assets.coupons.length }}</text>
          <text class="muted">{{ t('member.coupons') }}</text>
        </view>
      </view>
    </view>

    <view v-if="assets" class="card">
      <text class="card-title">{{ t('member.timesCards') }}</text>
      <view v-for="c in assets.timesCards" :key="c.id" class="row">
        <text>{{ c.name }}</text>
        <text class="muted">{{ t('member.remain', { n: c.remaining, total: c.total, date: c.expireDate }) }}</text>
      </view>
    </view>

    <view v-if="assets" class="card">
      <text class="card-title">{{ t('member.coupons') }}</text>
      <view v-for="c in assets.coupons" :key="c.id" class="row">
        <view>
          <text>{{ c.name }}</text>
          <text class="muted block">{{ c.desc }}</text>
        </view>
        <text class="muted">{{ c.expireDate }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { getBill, getMemberAssets, getMemberProfile, type MemberAssets, type MemberProfile } from '@/api/customer'
import { money, t } from '@/locale'
import { currentRoom } from './room-cache'

const profile = ref<MemberProfile | null>(null)
const assets = ref<MemberAssets | null>(null)
const error = ref('')

onLoad(async () => {
  try {
    const room = await currentRoom()
    // 会话绑定了会员才有真实档案；TODO 顾客微信登录后按本人账号取 /app-api/member/me
    const bill = room.sessionId ? await getBill(room.sessionId) : null
    profile.value = await getMemberProfile(bill?.memberId || undefined)
    assets.value = await getMemberAssets()
  } catch (e) {
    error.value = (e as Error).message
  }
})
</script>

<style scoped>
.name {
  display: block;
  font-size: 20px;
  font-weight: 700;
}
.stats {
  display: flex;
}
.stat {
  flex: 1;
  text-align: center;
  display: flex;
  flex-direction: column;
}
.stat-num {
  font-size: 18px;
  font-weight: 600;
  color: #3b2a63;
}
.block {
  display: block;
}
</style>
