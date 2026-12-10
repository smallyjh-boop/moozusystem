<template>
  <view class="container">
    <view v-if="error" class="error" data-testid="bill-error">{{ error }}</view>
    <view v-if="bill" class="card" data-testid="bill-card">
      <view class="row">
        <text class="card-title">{{ t('bill.title') }}</text>
        <text class="tag" data-testid="bill-status">{{ t('bill.status.' + bill.status) }}</text>
      </view>
      <view v-for="it in bill.items" :key="it.id" :class="['row', 'item', { reversal: !!it.reversesItemId }]">
        <view>
          <text>{{ it.name }}</text>
          <text class="muted"> ×{{ it.quantity }}</text>
          <text v-if="it.reversesItemId" class="tag rev">{{ t('bill.reversal') }}</text>
        </view>
        <text>{{ money(it.amount, bill.currency) }}</text>
      </view>
      <view v-if="!bill.items.length" class="muted">{{ t('bill.empty') }}</view>
      <view class="row total">
        <text>{{ bill.amountDue !== null ? t('bill.amountDue') : t('bill.total') }}</text>
        <text class="amount" data-testid="bill-total">{{ money(bill.amountDue ?? bill.itemsTotal, bill.currency) }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('bill.paid') }}</text>
        <text class="muted">{{ money(bill.paidAmount, bill.currency) }}</text>
      </view>
      <text v-if="bill.status === 'OPEN'" class="muted">{{ t('bill.roomFeeHint') }}</text>
    </view>

    <view v-if="bill && bill.status === 'SETTLING' && due > 0 && !paid" class="card">
      <text class="card-title">{{ t('bill.payTitle') }}</text>
      <view class="row">
        <text>{{ t('bill.channel.WXPAY') }}</text>
        <text>✓</text>
      </view>
      <view v-if="mockPay" class="demo-banner">{{ t('bill.mockPay') }}</view>
      <view :class="['btn', { 'btn-disabled': paying }]" data-testid="bill-pay" @click="pay">
        {{ paying ? t('common.loading') : t('bill.pay', { amount: money(due, bill.currency) }) }}
      </view>
    </view>
    <view v-if="paid" class="card ok" data-testid="bill-paid">{{ t('bill.paySuccess') }}</view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onShow } from '@dcloudio/uni-app'
import { mockPayNotify, myBill, payOrder, prepay, type MyBill, type PayOrder } from '@/api/customer'
import { getCustomer } from '@/api/context'
import { newIdempotencyKey } from '@/api/request'
import { requestPayment, wxConfig } from '@/api/wx'
import { money, t } from '@/locale'
import { errorText } from '@/utils/errors'

const bill = ref<MyBill | null>(null)
const error = ref('')
const paid = ref(false)
const paying = ref(false)
const mockPay = ref(false)
/** 同一次付款（含失败重试）复用同一幂等键；付款成功后换新 */
let payKey = newIdempotencyKey('pay').slice(0, 40)
const due = computed(() => (bill.value && bill.value.amountDue !== null ? bill.value.amountDue - bill.value.paidAmount : 0))

async function load() {
  error.value = ''
  try {
    bill.value = await myBill()
    const c = getCustomer()
    if (c) mockPay.value = (await wxConfig(c.tenantId)).payGateway === 'MOCK'
  } catch (e) {
    error.value = errorText(e)
  }
}

onShow(load)

async function waitPaid(outTradeNo: string): Promise<PayOrder> {
  for (let i = 0; i < 10; i++) {
    const o = await payOrder(outTradeNo)
    if (o.status === 'PAID') return o
    await new Promise((r) => setTimeout(r, 1500))
  }
  throw new Error(t('bill.payPending'))
}

async function pay() {
  if (paying.value) return
  paying.value = true
  error.value = ''
  try {
    const r = await prepay(payKey)
    let order: PayOrder
    if (r.params.mock) {
      // 后端模拟支付通道：不调微信，直接触发模拟回调（仅开发环境的调试接口）
      order = await mockPayNotify(r.outTradeNo)
    } else {
      await requestPayment(r.params)
      order = await waitPaid(r.outTradeNo)
    }
    if (order.applyError) {
      error.value = t('bill.payNeedRefund')
    } else {
      paid.value = true
      payKey = newIdempotencyKey('pay').slice(0, 40)
    }
    // 付清后会话结束、令牌失效：账单停留在最后一次的结果
    bill.value = await myBill().catch(() => bill.value)
  } catch (e) {
    error.value = errorText(e)
  } finally {
    paying.value = false
  }
}
</script>

<style scoped>
.item {
  border-bottom: 1px solid #f0eef5;
}
.reversal {
  color: #999;
}
.rev {
  background: #fdecec;
  color: #e5484d;
  margin-left: 4px;
}
.total {
  font-weight: 600;
  font-size: 16px;
}
.amount {
  color: #e5484d;
}
.ok {
  color: #1a9b5b;
  text-align: center;
}
</style>
