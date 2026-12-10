<template>
  <view class="container">
    <LangSwitch />
    <view class="card">
      <text class="card-title">{{ t('extension.title') }}</text>
      <text class="muted block">{{ t('extension.explain') }}</text>
    </view>

    <view v-if="loading" class="card muted">{{ t('common.loading') }}</view>
    <view v-if="error" class="error" data-testid="ext-error">{{ error }}</view>

    <view v-if="preview && !result" class="card" data-testid="ext-preview">
      <view class="row"><text class="muted">{{ t('extension.item') }}</text><text>{{ preview.itemName }}</text></view>
      <view v-if="preview.techNo" class="row">
        <text class="muted">{{ t('extension.tech') }}</text><text>{{ t('extension.techNo', { no: preview.techNo }) }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('extension.units') }}</text>
        <text>{{ t('extension.unitsValue', { n: preview.units, m: preview.minutes }) }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('extension.amount') }}</text>
        <text data-testid="ext-amount">{{ money(preview.amount, preview.currency) }}</text>
      </view>
      <view v-if="preview.status === 'PENDING'">
        <view :class="['btn', { 'btn-disabled': busy }]" data-testid="ext-confirm" @click="confirm">
          {{ busy ? t('common.loading') : t('extension.confirm') }}
        </view>
        <text class="muted block">{{ t('extension.ignoreHint') }}</text>
      </view>
      <view v-else class="muted">{{ t('extension.status.' + preview.status) }}</view>
    </view>

    <view v-if="result" class="card" data-testid="ext-result">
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
import {
  confirmExtension,
  previewExtension,
  resolveScene,
  type ConfirmResult,
  type ExtensionPreview
} from '@/api/customer'
import { sceneTenant } from '@/api/request'
import { money, t } from '@/locale'
import { errorText } from '@/utils/errors'

const tenant = ref('')
const token = ref('')
const preview = ref<ExtensionPreview | null>(null)
const result = ref<ConfirmResult | null>(null)
const error = ref('')
const busy = ref(false)
const loading = ref(true)

/** 入口：scene（加钟确认码，后端解出一次性令牌 + 预览）；或 tenant + token（旧版直接带令牌的码） */
onLoad(async (q) => {
  const query = (q || {}) as Record<string, string>
  try {
    if (query.scene) {
      const scene = decodeURIComponent(query.scene)
      tenant.value = sceneTenant(scene) || ''
      const r = await resolveScene(scene)
      token.value = r.extToken || ''
      preview.value = r.extension || null
    } else if (query.tenant && query.token) {
      tenant.value = query.tenant
      token.value = query.token
      preview.value = await previewExtension(tenant.value, token.value)
    } else {
      error.value = t('extension.noToken')
    }
  } catch (e) {
    error.value = errorText(e)
  } finally {
    loading.value = false
  }
})

/** 门店时区：加钟预览时后端返回（顾客可能在别的时区或手机时区设错，按门店墙上时间显示） */
const storeZone = computed(() => preview.value?.timezone || '')

/** UTC 毫秒 → 门店时区 HH:mm；运行环境不支持 Intl 时区时退回手机本地时间 */
function hhmmInZone(ms: number, zone: string): string {
  const d = new Date(ms)
  const p = (n: number) => (n < 10 ? '0' + n : '' + n)
  if (zone && typeof Intl !== 'undefined' && Intl.DateTimeFormat) {
    try {
      const parts = new Intl.DateTimeFormat('en-GB', {
        timeZone: zone,
        hour: '2-digit',
        minute: '2-digit',
        hourCycle: 'h23'
      }).formatToParts(d)
      const h = parts.find((x) => x.type === 'hour')?.value
      const m = parts.find((x) => x.type === 'minute')?.value
      if (h && m) return (h === '24' ? '00' : h) + ':' + m
    } catch (e) {
      // 不认识的时区名：退回本地时间
    }
  }
  return p(d.getHours()) + ':' + p(d.getMinutes())
}

const endAt = computed(() => {
  if (!result.value?.plannedEndAtUtc) return ''
  return hhmmInZone(result.value.plannedEndAtUtc, storeZone.value)
})

async function confirm() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    result.value = await confirmExtension(tenant.value, token.value)
  } catch (e) {
    error.value = errorText(e)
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
