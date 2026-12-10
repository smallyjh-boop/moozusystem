<template>
  <view class="container">
    <view v-if="error" class="error">{{ error }}</view>
    <view v-if="bill" class="card">
      <view v-if="bill.demo" class="demo-banner">{{ t('common.demoData') }}</view>
      <view class="row">
        <text class="card-title">{{ t('bill.title') }}</text>
        <text class="tag">{{ t('bill.status.' + bill.status) }}</text>
      </view>
      <view v-for="it in bill.items" :key="it.id" :class="['row', 'item', { reversal: !!it.reversalOf }]">
        <view>
          <text>{{ it.name }}</text>
          <text class="muted"> ×{{ it.quantity }}</text>
          <text v-if="it.reversalOf" class="tag rev">{{ t('bill.reversal') }}</text>
        </view>
        <text>{{ money(it.amount, bill.currency) }}</text>
      </view>
      <view v-if="!bill.items.length" class="muted">{{ t('bill.empty') }}</view>
      <view class="row total">
        <text>{{ t('bill.total') }}</text>
        <text class="amount">{{ money(bill.totalAmount, bill.currency) }}</text>
      </view>
      <view class="row">
        <text class="muted">{{ t('bill.paid') }}</text>
        <text class="muted">{{ money(bill.paidAmount, bill.currency) }}</text>
      </view>
      <text class="muted">{{ t('bill.roomFeeHint') }}</text>
    </view>

    <view v-if="bill && due > 0 && !paid" class="card">
      <view class="demo-banner">{{ t('common.mockApi') }}</view>
      <text class="card-title">{{ t('bill.payTitle') }}</text>
      <view
        v-for="c in channels"
        :key="c"
        :class="['row', 'channel', { active: channel === c }]"
        @click="channel = c"
      >
        <text>{{ t('bill.channel.' + c) }}</text>
        <text v-if="channel === c">✓</text>
      </view>
      <view class="btn" @click="pay">{{ t('bill.pay', { amount: money(due, bill.currency) }) }}</view>
    </view>
    <view v-if="paid" class="card ok">{{ t('bill.paySuccess') }}</view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { onLoad } from '@dcloudio/uni-app'
import { getBill, payBill, type BillView } from '@/api/customer'
import { locale, money, t } from '@/locale'
import { currentRoom } from './room-cache'

const bill = ref<BillView | null>(null)
const error = ref('')
const paid = ref(false)
// 渠道按地区：泰国 PromptPay；TODO 由门店配置的支付通道（M）决定
const channels = computed(() => (locale.value === 'th' ? ['PROMPTPAY', 'CARD'] : ['WXPAY', 'ALIPAY']))
const channel = ref('WXPAY')
const due = computed(() => (bill.value ? bill.value.totalAmount - bill.value.paidAmount : 0))

onLoad(async () => {
  try {
    const room = await currentRoom(true)
    bill.value = await getBill(room.sessionId)
    channel.value = channels.value[0]
  } catch (e) {
    error.value = (e as Error).message
  }
})

async function pay() {
  if (!bill.value) return
  // 顾客端不能自行结账：真实流程需店员先"开始结账"生成房费后，顾客按应收付款（M 的支付通道）
  await payBill(bill.value.billId, due.value, channel.value)
  paid.value = true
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
.channel {
  border: 1px solid #ece8f7;
  border-radius: 8px;
  padding: 10px;
  margin: 6px 0;
}
.channel.active {
  border-color: #6b4fbb;
}
.ok {
  color: #1a9b5b;
  text-align: center;
}
</style>
