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

    <view v-if="bill && bill.status === 'OPEN' && bill.selfCheckoutEnabled" class="card" data-testid="bill-self-checkout">
      <text class="muted">{{ t('bill.selfCheckoutHint') }}</text>
      <view :class="['btn', { 'btn-disabled': checkingOut }]" data-testid="bill-self-checkout-btn" @click="doSelfCheckout">
        {{ checkingOut ? t('common.loading') : t('bill.selfCheckout') }}
      </view>
    </view>

    <view v-if="bill && bill.status === 'SETTLING' && due > 0 && !paid && coupons.length" class="card" data-testid="bill-coupons">
      <text class="card-title">{{ t('bill.useCoupon') }}</text>
      <view v-for="c in coupons" :key="c.id" class="row">
        <text>{{ c.name }}</text>
        <view class="btn btn-small" data-testid="coupon-use" @click="useCoupon(c.id)">{{ t('bill.use') }}</view>
      </view>
    </view>

    <view v-if="bill && bill.status === 'SETTLING' && due > 0 && !paid" class="card">
      <text class="card-title">{{ t('bill.payTitle') }}</text>
      <view class="row">
        <text>{{ t('bill.channel.WECHAT') }}</text>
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
import {
  getMemberAssets,
  isLoggedIn,
  mockPayNotify,
  myBill,
  payOrder,
  prepay,
  redeemCoupon,
  selfCheckout,
  type MemberAssets,
  type MyBill,
  type PayOrder
} from '@/api/customer'
import type { Id } from '@/api/request'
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
const coupons = ref<MemberAssets['coupons']>([])
const checkingOut = ref(false)
/** 同一次付款（含失败重试）复用同一幂等键；付款成功后换新 */
let payKey = newIdempotencyKey('pay').slice(0, 40)
const due = computed(() => (bill.value && bill.value.amountDue !== null ? bill.value.amountDue - bill.value.paidAmount : 0))

async function load() {
  error.value = ''
  try {
    bill.value = await myBill()
    const c = getCustomer()
    if (c) mockPay.value = (await wxConfig(c.tenantId)).payGateway === 'MOCK'
    // 本单绑定了会员、我已登录：列出我可用的券（不是本单会员时后端会拒绝）
    coupons.value =
      bill.value.status === 'SETTLING' && bill.value.memberBound && isLoggedIn()
        ? ((await getMemberAssets().catch(() => null))?.coupons || []).filter((x) => x.status === 'UNUSED')
        : []
  } catch (e) {
    error.value = errorText(e)
  }
}

onShow(load)

/** 顾客自助结账：后端按门店规则算房费并冻结应收（与店员开始结账相同，重复点幂等），之后在本页付款 */
async function doSelfCheckout() {
  if (checkingOut.value) return
  const ok = await new Promise<boolean>((resolve) =>
    uni.showModal({ content: t('bill.selfCheckoutConfirm'), success: (r) => resolve(!!r.confirm), fail: () => resolve(false) })
  )
  if (!ok) return
  checkingOut.value = true
  error.value = ''
  try {
    await selfCheckout()
    uni.showToast({ title: t('bill.selfCheckoutStarted'), icon: 'none' })
    await load()
  } catch (e) {
    error.value = errorText(e)
  } finally {
    checkingOut.value = false
  }
}

/** 同一张券（含失败重试）复用同一幂等键 */
const couponKeys: Record<string, string> = {}

async function useCoupon(id: Id) {
  error.value = ''
  const k = (couponKeys[String(id)] ||= newIdempotencyKey('c').slice(0, 32))
  try {
    await redeemCoupon(id, k)
    uni.showToast({ title: t('bill.couponUsed'), icon: 'success' })
    await load()
  } catch (e) {
    error.value = errorText(e)
  }
}

/** 等到支付单有结果：已入账 / 已原路退款 / 关闭失败 */
async function waitPaid(orderNo: string): Promise<PayOrder> {
  for (let i = 0; i < 10; i++) {
    const o = await payOrder(orderNo)
    if (o.status === 'SUCCESS' && o.applyStatus !== 'PENDING') return o
    if (o.status === 'CLOSED' || o.status === 'FAILED') return o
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
    if (r.params?.mock === 'true') {
      // 收银模块模拟通道：不调微信，直接触发模拟付款成功（仅开发环境的调试接口）
      order = await mockPayNotify(r.orderNo)
    } else {
      if (r.params) await requestPayment(r.params)
      order = await waitPaid(r.orderNo)
    }
    if (order.applyStatus === 'REJECTED') {
      error.value = t('bill.payRefunded')
    } else if (order.status === 'SUCCESS' && order.applied) {
      paid.value = true
      payKey = newIdempotencyKey('pay').slice(0, 40)
    } else {
      error.value = t('bill.payFailed')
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
