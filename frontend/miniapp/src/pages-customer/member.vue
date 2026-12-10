<template>
  <view class="container">
    <view v-if="error" class="error" data-testid="member-error">{{ error }}</view>

    <!-- 未登录 -->
    <view v-if="state === 'guest'" class="card">
      <text class="card-title">{{ t('member.loginTitle') }}</text>
      <text class="muted block">{{ t('member.loginHint') }}</text>
      <view v-if="loginable" class="btn" data-testid="member-login" @click="login">{{ t('member.login') }}</view>
      <text v-else class="muted block">{{ t('member.useMiniProgram') }}</text>
    </view>

    <!-- 已登录、需要手机号 -->
    <view v-else-if="state === 'needPhone'" class="card">
      <text class="card-title">{{ t('member.phoneTitle') }}</text>
      <text class="muted block">{{ t('member.phoneHint') }}</text>
      <!-- #ifdef MP-WEIXIN -->
      <button class="btn" open-type="getPhoneNumber" @getphonenumber="onPhone">{{ t('member.phoneAuth') }}</button>
      <!-- #endif -->
      <!-- #ifndef MP-WEIXIN -->
      <view class="demo-banner">{{ t('member.mockPhone') }}</view>
      <input v-model="mobile" class="input" type="number" :placeholder="t('member.mobile')" data-testid="member-mobile" />
      <view class="btn" data-testid="member-phone" @click="mockPhone">{{ t('member.phoneAuth') }}</view>
      <!-- #endif -->
    </view>

    <view v-else-if="state === 'notMember'" class="card muted">{{ t('member.notMember') }}</view>

    <view v-if="profile" class="card profile" data-testid="member-profile">
      <text class="name">{{ profile.nickname || t('member.noNickname') }}</text>
      <view class="row">
        <text class="muted" data-testid="member-mobile-masked">{{ profile.mobileMasked }}</text>
        <text v-if="profile.levelName" class="tag">{{ profile.levelName }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('member.visits', { n: profile.visitCount || 0 }) }}</text>
        <text class="muted">{{ t('member.spent', { amount: money(profile.totalSpend, profile.spendCurrency || 'CNY') }) }}</text>
      </view>
    </view>

    <template v-if="profile && assets">
      <view class="card">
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
      <view class="card">
        <text class="card-title">{{ t('member.timesCards') }}</text>
        <view v-for="c in assets.timesCards" :key="c.id" class="row">
          <text>{{ c.name }}</text>
          <text class="muted">{{ t('member.remain', { n: c.remaining, total: c.total, date: c.expireDate }) }}</text>
        </view>
      </view>
      <view class="card">
        <text class="card-title">{{ t('member.coupons') }}</text>
        <view v-for="c in assets.coupons" :key="c.id" class="row">
          <view>
            <text>{{ c.name }}</text>
            <text class="muted block">{{ c.desc }}</text>
          </view>
          <text class="muted">{{ c.expireDate }}</text>
        </view>
      </view>
    </template>

    <view v-if="state !== 'guest'" class="muted center" @click="doLogout">{{ t('member.logout') }}</view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { getMemberAssets, type MemberAssets } from '@/api/customer'
import { getCustomer, getMember } from '@/api/context'
import { bindPhone, canLogin, ensureLogin, logout, memberMe, type MemberView } from '@/api/wx'
import { money, t } from '@/locale'
import { errorText } from '@/utils/errors'

type State = 'guest' | 'needPhone' | 'notMember' | 'member'
const state = ref<State>('guest')
const profile = ref<MemberView | null>(null)
const assets = ref<MemberAssets | null>(null)
const error = ref('')
const loginable = ref(false)
const mobile = ref('')

function tenantId() {
  return getCustomer()?.tenantId ?? getMember()?.tenantId
}

async function refresh() {
  error.value = ''
  profile.value = null
  const tid = tenantId()
  if (tid === undefined) {
    error.value = t('room.noContext')
    return
  }
  loginable.value = await canLogin(tid).catch(() => false)
  const m = getMember()
  if (!m || String(m.tenantId) !== String(tid)) {
    state.value = 'guest'
    return
  }
  if (m.needPhone) {
    state.value = 'needPhone'
    return
  }
  if (!m.registered) {
    state.value = 'notMember'
    return
  }
  try {
    profile.value = await memberMe()
    state.value = 'member'
    assets.value = await getMemberAssets()
  } catch (e) {
    error.value = errorText(e)
  }
}

onShow(refresh)

async function login() {
  try {
    await ensureLogin(tenantId()!, true)
    await refresh()
  } catch (e) {
    error.value = errorText(e)
  }
}

async function afterPhone(code: string) {
  try {
    await bindPhone(code)
    await refresh()
  } catch (e) {
    error.value = errorText(e)
  }
}

/** 小程序：getPhoneNumber 按钮回调里的 code（新版手机号快速验证） */
function onPhone(e: { detail: { code?: string; errMsg?: string } }) {
  if (!e.detail.code) {
    error.value = t('member.phoneDenied')
    return
  }
  afterPhone(e.detail.code)
}

/** H5 + 后端模拟微信：用 "phone:手机号" 当作 getPhoneNumber 的 code */
function mockPhone() {
  if (!/^\d{6,15}$/.test(mobile.value)) {
    error.value = t('member.mobileInvalid')
    return
  }
  afterPhone('phone:' + mobile.value)
}

async function doLogout() {
  await logout().catch(() => undefined)
  await refresh()
}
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
.center {
  display: block;
  text-align: center;
  margin-top: 16px;
}
</style>
