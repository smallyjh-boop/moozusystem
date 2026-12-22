<template>
  <view class="container">
    <LangSwitch />
    <view class="hero">
      <text class="hero-title">moozu</text>
      <text class="muted">{{ t('entry.subtitle') }}</text>
    </view>
    <view v-if="busy" class="card muted">{{ t('common.loading') }}</view>
    <view v-if="error" class="error" data-testid="entry-error">{{ error }}</view>
    <view class="card">
      <text class="card-title">{{ t('entry.customer') }}</text>
      <text class="muted">{{ t('entry.customerHint') }}</text>
      <!-- #ifdef MP-WEIXIN -->
      <view class="btn" @click="scan">{{ t('entry.scan') }}</view>
      <!-- #endif -->
      <view v-if="hasRoom" class="btn btn-ghost" @click="goCustomer">{{ t('entry.backToRoom') }}</view>
    </view>
    <view v-if="brand" class="card">
      <text class="card-title">{{ t('entry.reserve') }}</text>
      <text class="muted">{{ t('entry.reserveHint') }}</text>
      <view class="btn" data-testid="go-reserve" @click="goPage('reserve')">{{ t('reserve.title') }}</view>
      <view class="btn btn-ghost" data-testid="go-my-reservations" @click="goPage('my-reservations')">{{ t('reserve.mine') }}</view>
    </view>
    <view class="card">
      <text class="card-title">{{ t('entry.tech') }}</text>
      <view class="btn" data-testid="go-tech" @click="goTech">{{ t('entry.techLogin') }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import { getBrand, getTech, setBrand } from '@/api/context'
import { enterRoom, gotoGatewayPage, hasRoomToken, isH5, isOfflineOnly, resolveScene } from '@/api/customer'
import { sceneTenant } from '@/api/request'
import { ensureLogin } from '@/api/wx'
import { setLocale, t, type Locale } from '@/locale'
import { errorText } from '@/utils/errors'

const error = ref('')
const busy = ref(false)
const hasRoom = ref(hasRoomToken())
const brand = ref(getBrand())

/**
 * 入口参数（包房码、加钟确认码都指向本页）：
 * - scene：小程序码 scene（小程序扫码进入时 query.scene，需 decodeURIComponent；H5 链接 ?scene=...）
 * - brand：品牌（租户）编号；to=reserve：预订入口（门店海报 / 公众号菜单 / 链接），不扫包房码直接进预订
 * - loc：走廊定位码（可选）；lang：zh / en / th；to=bill：订阅消息"账单待付"点进来
 */
async function handle(q: Record<string, string | undefined>) {
  if (q.lang && ['zh', 'en', 'th'].includes(q.lang)) setLocale(q.lang as Locale)
  if (q.brand && /^\d{1,20}$/.test(q.brand)) {
    setBrand(q.brand)
    brand.value = q.brand
  }
  if (q.to === 'reserve' && getBrand()) {
    uni.navigateTo({ url: '/pages-customer/reserve' })
    return
  }
  const scene = q.scene ? decodeURIComponent(q.scene) : ''
  if (!scene) {
    if (q.to === 'bill' && hasRoomToken()) uni.redirectTo({ url: '/pages-customer/bill' })
    return
  }
  const tenantId = sceneTenant(scene)
  if (!tenantId) {
    error.value = t('entry.sceneUnsupported')
    return
  }
  busy.value = true
  try {
    // 小程序静默登录（拿到会员身份后扫码进包房会关联会员）；登录失败不影响扫码
    await ensureLogin(tenantId).catch(() => null)
    const r = await resolveScene(scene)
    if (r.sceneType === 'CLOCK_EXT') {
      uni.redirectTo({ url: `/pages-customer/extension?scene=${encodeURIComponent(scene)}` })
      return
    }
    await enterRoom(scene, q.loc)
    // 断网后才开台（G2）：没有会话令牌，只能经店内网关点单——H5 直接到网关店内点单页，小程序到点单页（走网关）
    if (isOfflineOnly()) {
      if (isH5()) gotoGatewayPage()
      else uni.redirectTo({ url: '/pages-customer/service' })
      return
    }
    uni.redirectTo({ url: q.to === 'bill' ? '/pages-customer/bill' : '/pages-customer/home' })
  } catch (e) {
    error.value = errorText(e)
  } finally {
    busy.value = false
  }
}

onLoad((query) => {
  handle((query || {}) as Record<string, string | undefined>)
})

function scan() {
  uni.scanCode({
    success: (res) => {
      // 小程序码：res.path = "pages/index/index?scene=..."；普通二维码（H5 链接）：res.result 带 ?scene=
      const text = res.path || res.result || ''
      const qs = text.split('?')[1] || ''
      const q: Record<string, string> = {}
      qs.split('&').forEach((kv) => {
        const [k, v] = kv.split('=')
        if (k) q[k] = v || ''
      })
      handle(q)
    }
  })
}

function goPage(page: string) {
  uni.navigateTo({ url: '/pages-customer/' + page })
}

function goCustomer() {
  uni.navigateTo({ url: '/pages-customer/home' })
}

function goTech() {
  const tech = getTech()
  uni.navigateTo({ url: tech && tech.storeId ? '/pages-tech/home' : '/pages-tech/login' })
}
</script>

<style scoped>
.hero {
  padding: 30px 0 20px;
  text-align: center;
}
.hero-title {
  display: block;
  font-size: 30px;
  font-weight: 700;
  color: #3b2a63;
}
</style>
