<template>
  <view class="container">
    <view v-if="error" class="error">{{ error }}</view>
    <view v-for="p in periods" :key="p.key" class="card">
      <view class="row">
        <text class="card-title">{{ t('tech.perf.' + p.key) }}</text>
        <text class="muted">{{ p.data.from === p.data.to ? p.data.from : p.data.from + ' ~ ' + p.data.to }}</text>
      </view>
      <view class="stats">
        <view class="stat">
          <text class="stat-num">{{ p.data.clocks }}</text>
          <text class="muted">{{ t('tech.perf.clocks') }}</text>
        </view>
        <view class="stat">
          <text class="stat-num">{{ p.data.requestedClocks }}</text>
          <text class="muted">{{ t('tech.perf.requested') }}</text>
        </view>
        <view class="stat">
          <text class="stat-num">{{ money(p.data.itemAmount, p.data.currency) }}</text>
          <text class="muted">{{ t('tech.perf.amount') }}</text>
        </view>
        <view class="stat">
          <text class="stat-num">{{ money(p.data.commission, p.data.currency) }}</text>
          <text class="muted">{{ t('tech.perf.commission') }}</text>
        </view>
      </view>
    </view>
    <text class="muted">{{ t('tech.perf.hint') }}</text>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { myPerformance, type Performance } from '@/api/tech'
import { money, t } from '@/locale'

const periods = ref<Array<{ key: string; data: Performance }>>([])
const error = ref('')

onShow(async () => {
  try {
    const r = await myPerformance()
    periods.value = [
      { key: 'today', data: r.today },
      { key: 'month', data: r.month }
    ]
  } catch (e) {
    error.value = (e as Error).message
  }
})
</script>

<style scoped>
.stats {
  display: flex;
}
.stat {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
}
.stat-num {
  font-size: 16px;
  font-weight: 600;
  color: #3b2a63;
}
</style>
