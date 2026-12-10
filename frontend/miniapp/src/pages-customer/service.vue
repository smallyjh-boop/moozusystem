<template>
  <view class="container">
    <view class="demo-banner">{{ t('common.mockApi') }}</view>
    <view class="tabs">
      <view :class="['tab', { active: tab === 'order' }]" @click="tab = 'order'">{{ t('service.order') }}</view>
      <view :class="['tab', { active: tab === 'call' }]" @click="tab = 'call'">{{ t('service.call') }}</view>
      <view :class="['tab', { active: tab === 'wine' }]" @click="tab = 'wine'">{{ t('service.wine') }}</view>
    </view>

    <view v-if="tab === 'order'">
      <view class="card">
        <view v-for="m in menu" :key="m.productId" class="row">
          <view>
            <text>{{ m.name }}</text>
            <text class="muted"> {{ money(m.price, m.currency) }}</text>
            <text v-if="m.soldOut" class="tag sold">{{ t('service.soldOut') }}</text>
          </view>
          <view v-if="!m.soldOut" class="qty">
            <text class="qty-btn" @click="inc(m.productId, -1)">－</text>
            <text class="qty-num">{{ cart[m.productId] || 0 }}</text>
            <text class="qty-btn" @click="inc(m.productId, 1)">＋</text>
          </view>
        </view>
      </view>
      <input v-model="remark" class="input" :placeholder="t('service.remark')" />
      <view :class="['btn', { 'btn-disabled': total === 0 }]" @click="submit">
        {{ t('service.submit', { amount: money(total) }) }}
      </view>
      <view v-if="orders.length" class="card">
        <text class="card-title">{{ t('service.myOrders') }}</text>
        <view v-for="o in orders" :key="o.orderNo" class="row">
          <text>{{ orderText(o) }}</text>
          <text class="tag">{{ t('service.orderStatus.' + o.status) }}</text>
        </view>
      </view>
    </view>

    <view v-else-if="tab === 'call'" class="grid">
      <view v-for="c in callTypes" :key="c" class="tile" @click="call(c)">
        <text class="tile-text">{{ t('service.callType.' + c) }}</text>
      </view>
    </view>

    <view v-else class="card">
      <view v-for="w in wines" :key="w.depositId" class="row">
        <view>
          <text>{{ w.name }}</text>
          <text class="muted"> {{ t('service.wineRemain', { n: w.remaining, unit: w.unit, date: w.expireDate }) }}</text>
        </view>
        <view class="btn btn-small" @click="retrieve(w.depositId)">{{ t('service.retrieve') }}</view>
      </view>
      <view v-if="!wines.length" class="muted">{{ t('service.noWine') }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import {
  callService,
  listMenu,
  listMyOrders,
  listWine,
  placeOrder,
  retrieveWine,
  type MenuItem,
  type ServiceOrder,
  type WineDeposit
} from '@/api/customer'
import { money, t } from '@/locale'

const tab = ref<'order' | 'call' | 'wine'>('order')
const menu = ref<MenuItem[]>([])
const orders = ref<ServiceOrder[]>([])
const wines = ref<WineDeposit[]>([])
const cart = reactive<Record<string, number>>({})
const remark = ref('')
const callTypes = ['WAITER', 'TECH', 'CLEAN', 'BILL']

const total = computed(() =>
  menu.value.reduce((s, m) => s + (cart[m.productId] || 0) * m.price, 0)
)

onLoad(async () => {
  menu.value = await listMenu()
  orders.value = await listMyOrders()
  wines.value = await listWine()
})

const orderText = (o: ServiceOrder) => o.lines.map((l) => l.name + '×' + l.qty).join('，')

function inc(id: string, d: number) {
  cart[id] = Math.max(0, (cart[id] || 0) + d)
}

async function submit() {
  if (total.value === 0) return
  const lines = Object.keys(cart).map((productId) => ({ productId, qty: cart[productId] }))
  await placeOrder(lines, remark.value)
  Object.keys(cart).forEach((k) => delete cart[k])
  remark.value = ''
  orders.value = await listMyOrders()
  uni.showToast({ title: t('service.submitted'), icon: 'success' })
}

async function call(type: string) {
  await callService(type)
  uni.showToast({ title: t('service.called'), icon: 'success' })
}

async function retrieve(id: string) {
  await retrieveWine(id, 1)
  uni.showToast({ title: t('service.retrieveSent'), icon: 'none' })
}
</script>

<style scoped>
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
.sold {
  background: #eee;
  color: #999;
  margin-left: 4px;
}
</style>
