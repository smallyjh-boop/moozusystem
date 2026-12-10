<template>
  <view class="container">
    <LangSwitch />
    <view v-if="!stores.length" class="card">
      <text class="card-title">{{ t('tech.login.title') }}</text>
      <input v-model="tenantName" class="input" :placeholder="t('tech.login.tenant')" data-testid="login-tenant" />
      <input v-model="username" class="input" :placeholder="t('tech.login.username')" data-testid="login-username" />
      <input
        v-model="password"
        class="input"
        password
        :placeholder="t('tech.login.password')"
        data-testid="login-password"
      />
      <view v-if="error" class="error">{{ error }}</view>
      <view :class="['btn', { 'btn-disabled': busy }]" data-testid="login-submit" @click="submit">
        {{ busy ? t('common.loading') : t('tech.login.submit') }}
      </view>
    </view>
    <view v-else class="card">
      <text class="card-title">{{ t('tech.login.chooseStore') }}</text>
      <view v-for="s in stores" :key="s.id" class="btn btn-ghost store-item" @click="pick(s)">{{ s.name }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import { chooseStore, login, myStores, type StoreBrief } from '@/api/tech'
import { t } from '@/locale'

const tenantName = ref('')
const username = ref('')
const password = ref('')
const error = ref('')
const busy = ref(false)
const stores = ref<StoreBrief[]>([])
/** 登录后去哪：watch = 手表版页面（手表外壳打开 /pages-tech/watch，未登录时带 to=watch 跳来） */
const target = ref('home')

onLoad((q) => {
  const query = (q || {}) as Record<string, string>
  if (query.tenantName) tenantName.value = query.tenantName
  if (query.to === 'watch') target.value = 'watch'
  tenantName.value = tenantName.value || (uni.getStorageSync('moozu.tech.tenantName') as string) || ''
})

async function submit() {
  if (busy.value) return
  error.value = ''
  if (!tenantName.value || !username.value || !password.value) {
    error.value = t('tech.login.required')
    return
  }
  busy.value = true
  try {
    await login(tenantName.value.trim(), username.value.trim(), password.value)
    uni.setStorageSync('moozu.tech.tenantName', tenantName.value.trim())
    const list = await myStores()
    if (!list.length) {
      error.value = t('tech.login.noStore')
      return
    }
    if (list.length === 1) {
      pick(list[0])
      return
    }
    stores.value = list
  } catch (e) {
    error.value = (e as Error).message === 'tenant' ? t('tech.login.tenantNotFound') : (e as Error).message
  } finally {
    busy.value = false
  }
}

function pick(s: StoreBrief) {
  chooseStore(s)
  uni.redirectTo({ url: target.value === 'watch' ? '/pages-tech/watch' : '/pages-tech/home' })
}
</script>

<style scoped>
.store-item {
  margin: 8px 0;
}
</style>
