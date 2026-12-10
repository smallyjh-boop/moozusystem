<template>
  <div data-testid="channel-pay">
    <el-form inline @submit.prevent>
      <el-form-item label="方式">
        <el-radio-group v-model="payMode" :disabled="!!order && order.status === 'PAYING'">
          <el-radio-button value="NATIVE">顾客扫码（主扫）</el-radio-button>
          <el-radio-button value="MICROPAY">扫顾客付款码（被扫）</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="金额（元）">
        <el-input v-model="amount" style="width: 130px" data-testid="channel-amount" />
      </el-form-item>
      <el-form-item v-if="payMode === 'MICROPAY'" label="付款码">
        <el-input v-model="authCode" style="width: 200px" placeholder="扫码枪输入" />
      </el-form-item>
      <el-form-item>
        <el-button
          type="success"
          :loading="busy"
          :disabled="!!order && order.status === 'PAYING'"
          data-testid="channel-create"
          @click="doCreate"
        >
          {{ payMode === 'NATIVE' ? '生成收款码' : '发起收款' }}
        </el-button>
      </el-form-item>
    </el-form>

    <div v-if="order" class="flex gap-16px items-start" data-testid="channel-order">
      <div v-if="order.status === 'PAYING' && order.codeUrl" class="text-center">
        <Qrcode :text="order.codeUrl" :width="180" />
        <div class="text-12px text-gray-500">请顾客用{{ channelName }}扫码</div>
      </div>
      <div>
        <div>支付单 {{ order.orderNo }}</div>
        <div>
          金额 {{ fmtMoney(order.amount, order.currency) }} ·
          <el-tag size="small" :type="statusType(order.status)" data-testid="channel-order-status">
            {{ statusLabel(order.status) }}
          </el-tag>
          <span v-if="order.applyStatus" class="ml-4px text-12px text-gray-500"
            >入账：{{ statusLabel(order.applyStatus) }}</span
          >
        </div>
        <div v-if="order.failReason" class="text-red-500 text-12px">{{ order.failReason }}</div>
        <div v-if="order.status === 'PAYING'" class="mt-8px flex gap-8px">
          <span class="text-12px text-gray-500 leading-24px">每 2 秒自动查询结果…</span>
          <el-button size="small" @click="doSync">主动查询</el-button>
          <el-button size="small" type="danger" plain @click="doClose">关单</el-button>
          <el-button
            size="small"
            type="warning"
            plain
            data-testid="mock-customer-pay"
            @click="doMockPay"
          >
            模拟顾客已付款（调试）
          </el-button>
        </div>
      </div>
    </div>
  </div>
</template>

<script lang="ts" setup>
import { computed, onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Qrcode } from '@/components/Qrcode'
import * as PayApi from '@/api/moozu/pay'
import type { PayOrderVO } from '@/api/moozu/pay'
import { getStoreId, getTenantId } from '@/utils/auth'
import { fmtMoney, toMinorUnits, IdempotentAction } from '../common'
import { CHANNEL_LABELS, statusLabel, statusType } from '../backoffice/labels'

defineOptions({ name: 'MoozuCashierChannelPay' })

/**
 * 微信 / 支付宝收款：主扫生成二维码后每 2 秒查询支付单，成功且已入账后通知收银台刷新；
 * 被扫带付款码直接扣款。下单幂等键在成功前复用（网络重试不重复下单）。
 */
const props = defineProps<{ channel: string; billId: string; remaining: number }>()
const emit = defineEmits<{ (e: 'paid'): void }>()

const actions = new IdempotentAction()
const payMode = ref('NATIVE')
const amount = ref('')
const authCode = ref('')
const order = ref<PayOrderVO>()
const busy = ref(false)
let timer: ReturnType<typeof setInterval> | undefined

const channelName = computed(() => CHANNEL_LABELS[props.channel] || props.channel)

const setDefaultAmount = () => {
  amount.value = fmtMoney(props.remaining, 'X').replace('X ', '')
}
watch(() => [props.remaining, props.channel], setDefaultAmount, { immediate: true })

const stopPolling = () => {
  if (timer) clearInterval(timer)
  timer = undefined
}

const onOrder = (o: PayOrderVO) => {
  order.value = o
  if (o.status === 'PAYING') {
    if (!timer) timer = setInterval(poll, 2000)
    return
  }
  stopPolling()
  if (o.status === 'SUCCESS' && o.applyStatus === 'APPLIED') {
    ElMessage.success(`${channelName.value}已收 ${fmtMoney(o.amount, o.currency)}`)
    emit('paid')
  } else if (o.status === 'SUCCESS' && o.applyStatus === 'REJECTED') {
    ElMessage.warning('顾客已付款但账单已结清，已自动原路退款')
    emit('paid')
  } else if (o.status === 'FAILED') {
    ElMessage.error('收款失败：' + (o.failReason || ''))
  }
}

const poll = async () => {
  if (!order.value) return
  try {
    onOrder((await PayApi.getPayOrder(order.value.orderNo)).order)
  } catch {
    /* 下次再查 */
  }
}

const doCreate = async () => {
  let v: number
  try {
    v = toMinorUnits(amount.value)
  } catch (e: any) {
    ElMessage.error(e.message)
    return
  }
  if (v <= 0 || v > props.remaining) {
    ElMessage.error('收款金额必须大于 0 且不超过未收金额')
    return
  }
  if (payMode.value === 'MICROPAY' && !authCode.value.trim()) {
    ElMessage.error('请扫顾客付款码')
    return
  }
  busy.value = true
  try {
    const slot = `${props.channel}:${props.billId}:${payMode.value}:${v}:${authCode.value}`
    const o = await actions.run(slot, (idempotencyKey) =>
      PayApi.createPayOrder({
        billId: props.billId,
        channel: props.channel,
        payMode: payMode.value,
        amount: v,
        authCode: payMode.value === 'MICROPAY' ? authCode.value.trim() : undefined,
        idempotencyKey
      })
    )
    authCode.value = ''
    onOrder(o)
  } finally {
    busy.value = false
  }
}

const doSync = async () => {
  if (order.value) onOrder(await PayApi.syncPayOrder(order.value.orderNo))
}

const doClose = async () => {
  if (!order.value) return
  stopPolling()
  order.value = await PayApi.closePayOrder(order.value.orderNo)
  ElMessage.info('已关单')
}

/** 本地 / 演练：调用模拟平台把支付单标记为已付并送达回调（仅调试开关打开、平台超管可用） */
const doMockPay = async () => {
  if (!order.value) return
  await PayApi.debugMockPaySuccess({
    tenantId: String(getTenantId()),
    storeId: String(getStoreId()),
    orderNo: order.value.orderNo,
    deliver: true
  })
  await poll()
}

watch(
  () => props.billId,
  () => {
    stopPolling()
    order.value = undefined
  }
)
onUnmounted(stopPolling)
</script>
