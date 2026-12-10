<template>
  <view class="container">
    <LangSwitch />
    <view class="card">
      <text class="card-title">{{ t('extension.title') }}</text>
      <text class="muted block">{{ t('extension.explain') }}</text>
    </view>

    <view v-if="!token" class="error">{{ t('extension.noToken') }}</view>

    <view v-else-if="!result" class="card">
      <view v-if="error" class="error" data-testid="ext-error">{{ error }}</view>
      <view
        :class="['btn', { 'btn-disabled': busy }]"
        data-testid="ext-confirm"
        @click="confirm"
      >
        {{ busy ? t('common.loading') : t('extension.confirm') }}
      </view>
      <text class="muted block">{{ t('extension.ignoreHint') }}</text>
    </view>

    <view v-else class="card" data-testid="ext-result">
      <text class="ok">✓ {{ t('extension.confirmed') }}</text>
      <view class="row"><text class="muted">{{ t('extension.item') }}</text><text>{{ result.itemName }}</text></view>
      <view class="row">
        <text class="muted">{{ t('extension.units') }}</text>
        <text>{{ t('extension.unitsValue', { n: result.units, m: result.minutes }) }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('extension.amount') }}</text><text>{{ money(result.amount) }}</text>
      </view>
      <view v-if="endAt" class="row">
        <text class="muted">{{ t('extension.plannedEnd') }}</text><text>{{ endAt }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import LangSwitch from '@/components/LangSwitch.vue'
import { confirmExtension, type ConfirmResult } from '@/api/customer'
import { ApiError } from '@/api/request'
import { money, t } from '@/locale'

const tenant = ref('')
const token = ref('')
const result = ref<ConfirmResult | null>(null)
const error = ref('')
const busy = ref(false)

// 钟房错误码（backend clock ErrorCodeConstants）
const EXT_NOT_EXISTS = 1_103_003_000
const EXT_EXPIRED = 1_103_003_001

onLoad((q) => {
  const query = (q || {}) as Record<string, string>
  tenant.value = query.tenant || ''
  token.value = query.token || query.ext || ''
})

const endAt = computed(() => {
  if (!result.value?.plannedEndAtUtc) return ''
  const d = new Date(result.value.plannedEndAtUtc)
  const p = (n: number) => (n < 10 ? '0' + n : '' + n)
  return p(d.getHours()) + ':' + p(d.getMinutes())
})

async function confirm() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    result.value = await confirmExtension(tenant.value, token.value)
  } catch (e) {
    const err = e as ApiError
    if (err.code === EXT_NOT_EXISTS) error.value = t('extension.notExists')
    else if (err.code === EXT_EXPIRED) error.value = t('extension.expired')
    else error.value = err.message
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.block {
  display: block;
  margin-top: 6px;
}
.ok {
  display: block;
  color: #1a9b5b;
  font-size: 18px;
  font-weight: 600;
  margin-bottom: 8px;
}
</style>
