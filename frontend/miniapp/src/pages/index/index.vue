<template>
  <view class="container">
    <LangSwitch />
    <view class="hero">
      <text class="hero-title">moozu</text>
      <text class="muted">{{ t('entry.subtitle') }}</text>
    </view>
    <view v-if="error" class="error">{{ error }}</view>
    <view class="card">
      <text class="card-title">{{ t('entry.customer') }}</text>
      <text class="muted">{{ t('entry.customerHint') }}</text>
      <!-- #ifdef MP-WEIXIN -->
      <view class="btn" @click="scan">{{ t('entry.scan') }}</view>
      <!-- #endif -->
      <view v-if="hasCustomer" class="btn btn-ghost" @click="goCustomer">{{ t('entry.backToRoom') }}</view>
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
import { getCustomer, getTech, setCustomer } from '@/api/context'
import { setLocale, t, type Locale } from '@/locale'

const error = ref('')
const hasCustomer = ref(!!getCustomer())

/**
 * 入口参数（包房二维码 / 加钟确认码 / 定位码都指向这里）：
 * - 包房码：tenant、store、room、code（包房码令牌）[、st 开发桥接员工令牌][、loc 定位码][、lang]
 * - 加钟确认码：tenant、ext（一次性令牌）→ 直接进确认页
 * 小程序码只能带 32 字符 scene：TODO 后端提供"短码 → 参数"解析（scene=短码）。
 */
function handle(q: Record<string, string | undefined>) {
  if (q.lang && ['zh', 'en', 'th'].includes(q.lang)) setLocale(q.lang as Locale)
  if (q.tenant && q.ext) {
    uni.redirectTo({
      url: `/pages-customer/extension?tenant=${encodeURIComponent(q.tenant)}&token=${encodeURIComponent(q.ext)}`
    })
    return
  }
  if (q.tenant && q.store && q.room) {
    setCustomer({
      tenantId: q.tenant,
      storeId: q.store,
      roomId: q.room,
      roomCode: q.code,
      staffToken: q.st,
      locator: q.loc
    })
    uni.redirectTo({ url: '/pages-customer/home' })
    return
  }
  if (q.scene) {
    error.value = t('entry.sceneUnsupported')
  }
}

onLoad((query) => {
  handle((query || {}) as Record<string, string | undefined>)
})

function scan() {
  uni.scanCode({
    success: (res) => {
      const path = res.path || res.result || ''
      const qs = path.split('?')[1] || ''
      const q: Record<string, string> = {}
      qs.split('&').forEach((kv) => {
        const [k, v] = kv.split('=')
        if (k) q[k] = decodeURIComponent(v || '')
      })
      handle(q)
    }
  })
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
