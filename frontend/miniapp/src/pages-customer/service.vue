<template>
  <view class="container">
    <view v-if="error" class="error" data-testid="service-error">{{ error }}</view>
    <view class="tabs">
      <view :class="['tab', { active: tab === 'order' }]" data-testid="tab-order" @click="tab = 'order'">{{ t('service.order') }}</view>
      <view :class="['tab', { active: tab === 'call' }]" data-testid="tab-call" @click="switchTab('call')">{{ t('service.call') }}</view>
      <view :class="['tab', { active: tab === 'wine' }]" data-testid="tab-wine" @click="switchTab('wine')">{{ t('service.wine') }}</view>
    </view>

    <view v-if="tab === 'order'">
      <view v-for="c in menu" :key="c.categoryId" class="card">
        <text class="card-title">{{ c.name }}</text>
        <view v-for="m in c.items" :key="m.skuId" class="row" :data-testid="'sku-' + m.productName">
          <view class="sku-info">
            <text class="sku-name">{{ m.productName }}</text>
            <text v-if="m.specName" class="muted sku-spec">{{ m.specName }}</text>
            <text class="sku-price">{{ money(m.price, m.currency) }}</text>
            <text v-if="m.soldOut" class="tag sold">{{ t('service.soldOut') }}</text>
          </view>
          <view v-if="!m.soldOut" class="qty">
            <text class="qty-btn" @click="inc(m.skuId, -1)">－</text>
            <text class="qty-num">{{ cart[String(m.skuId)] || 0 }}</text>
            <text class="qty-btn" data-testid="sku-inc" @click="inc(m.skuId, 1)">＋</text>
          </view>
        </view>
      </view>
      <view v-if="!menu.length" class="card muted">{{ t('service.noMenu') }}</view>
      <input v-model="remark" class="input" :placeholder="t('service.remark')" />
      <view :class="['btn', { 'btn-disabled': total === 0 || busy }]" data-testid="order-submit" @click="submit">
        {{ t('service.submit', { amount: money(total, currency) }) }}
      </view>
      <view v-if="orders.length" class="card" data-testid="my-orders">
        <text class="card-title">{{ t('service.myOrders') }}</text>
        <view v-for="o in orders" :key="o.orderId" class="row">
          <text>{{ orderText(o) }}</text>
          <text class="muted">{{ money(o.totalAmount, o.currency) }}</text>
        </view>
      </view>
    </view>

    <view v-else-if="tab === 'call'">
      <view class="grid">
        <view v-for="c in callTypes" :key="c" class="tile" :data-testid="'call-' + c" @click="call(c)">
          <text class="tile-text">{{ t('service.callType.' + c) }}</text>
        </view>
      </view>
      <view v-if="calls.length" class="card" data-testid="my-calls">
        <text class="card-title">{{ t('service.myCalls') }}</text>
        <view v-for="c in calls" :key="c.callId" class="row">
          <text>{{ t('service.callType.' + c.callType) }}</text>
          <view>
            <text class="tag">{{ t('service.callStatus.' + c.status) }}</text>
            <text v-if="c.status === 'PENDING'" class="link" @click="cancel(c.callId)">{{ t('service.cancelCall') }}</text>
          </view>
        </view>
      </view>
    </view>

    <view v-else class="card">
      <view v-if="!loggedIn" class="muted">{{ t('service.wineLogin') }}</view>
      <template v-else>
        <view v-for="w in wines" :key="w.id" class="row">
          <view>
            <text>{{ w.productName }}</text>
            <text class="muted"> {{ t('service.wineRemain', { n: w.remaining, unit: w.unit || '', date: w.expireDate }) }}</text>
          </view>
          <view v-if="w.status === 'STORED' && w.remaining > 0" class="btn btn-small" @click="retrieve(w)">{{ t('service.retrieve') }}</view>
          <text v-else class="tag">{{ t('service.wineStatus.' + w.status) }}</text>
        </view>
        <view v-if="!wines.length" class="muted">{{ t('service.noWine') }}</view>
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import {
  callService,
  cancelCall,
  isLoggedIn,
  listCalls,
  listMenu,
  listMyOrders,
  listWine,
  placeOrder,
  retrieveWine,
  type CallType,
  type GuestCall,
  type GuestOrder,
  type MenuCategory,
  type WineDeposit
} from '@/api/customer'
import type { Id } from '@/api/request'
import { newIdempotencyKey } from '@/api/request'
import { money, t } from '@/locale'
import { errorText } from '@/utils/errors'

const tab = ref<'order' | 'call' | 'wine'>('order')
const menu = ref<MenuCategory[]>([])
const orders = ref<GuestOrder[]>([])
const calls = ref<GuestCall[]>([])
const wines = ref<WineDeposit[]>([])
const cart = reactive<Record<string, number>>({})
const remark = ref('')
const error = ref('')
const busy = ref(false)
const loggedIn = ref(false)
const callTypes: CallType[] = ['WATER', 'WAITER', 'TECHNICIAN', 'BILL']
/** 同一次提交（含失败重试）复用同一幂等键，提交成功后换新 */
let orderKey = newIdempotencyKey('o').slice(0, 40)

const skus = computed(() => menu.value.flatMap((c) => c.items))
const currency = computed(() => skus.value[0]?.currency || 'CNY')
const total = computed(() => skus.value.reduce((s, m) => s + (cart[String(m.skuId)] || 0) * m.price, 0))

async function guard(fn: () => Promise<void>) {
  error.value = ''
  try {
    await fn()
  } catch (e) {
    error.value = errorText(e)
  }
}

onShow(() =>
  guard(async () => {
    loggedIn.value = isLoggedIn()
    menu.value = await listMenu()
    orders.value = await listMyOrders()
  })
)

function switchTab(v: 'call' | 'wine') {
  tab.value = v
  guard(async () => {
    if (v === 'call') calls.value = await listCalls()
    else if (loggedIn.value) wines.value = await listWine()
  })
}

const orderText = (o: GuestOrder) => o.lines.map((l) => l.productName + (l.specName ? '·' + l.specName : '') + '×' + l.quantity).join('，')

function inc(id: Id, d: number) {
  const k = String(id)
  cart[k] = Math.max(0, (cart[k] || 0) + d)
}

function submit() {
  if (total.value === 0 || busy.value) return
  busy.value = true
  guard(async () => {
    const lines = Object.keys(cart)
      .filter((k) => cart[k] > 0)
      .map((skuId) => ({ skuId, quantity: cart[skuId] }))
    await placeOrder(lines, remark.value || undefined, orderKey)
    orderKey = newIdempotencyKey('o').slice(0, 40)
    Object.keys(cart).forEach((k) => delete cart[k])
    remark.value = ''
    orders.value = await listMyOrders()
    uni.showToast({ title: t('service.submitted'), icon: 'success' })
  }).finally(() => (busy.value = false))
}

function call(type: CallType) {
  guard(async () => {
    await callService(type)
    calls.value = await listCalls()
    uni.showToast({ title: t('service.called'), icon: 'success' })
  })
}

function cancel(id: Id) {
  guard(async () => {
    await cancelCall(id)
    calls.value = await listCalls()
  })
}

function retrieve(w: WineDeposit) {
  guard(async () => {
    await retrieveWine(w)
    uni.showToast({ title: t('service.retrieveSent'), icon: 'none' })
  })
}
</script>

<style scoped>
/* 点单行：商品名、规格、价格之间留间隔，窄屏自动换行 */
.sku-info {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  column-gap: 10px;
  row-gap: 2px;
  min-width: 0;
  margin-right: 8px;
}
.sku-name {
  font-weight: 500;
}
.sku-spec {
  font-size: 13px;
}
.sku-price {
  color: #6b4fbb;
}
.qty {
  display: flex;
  align-items: center;
}
.qty-btn {
  width: 26px;
  height: 26px;
  line-height: 26px;
  text-align: center;
  border-radius: 13px;
  background: #ece8f7;
  color: #6b4fbb;
}
.qty-num {
  width: 28px;
  text-align: center;
}
.link {
  color: #6b4fbb;
  margin-left: 8px;
}
.sold {
  background: #eee;
  color: #999;
  margin-left: 4px;
}
</style>
