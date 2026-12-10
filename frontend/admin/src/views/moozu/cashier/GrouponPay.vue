<template>
  <el-form inline data-testid="groupon-pay" @submit.prevent>
    <el-form-item label="平台">
      <el-radio-group v-model="platform" @change="coupon = undefined">
        <el-radio-button value="MEITUAN">美团</el-radio-button>
        <el-radio-button value="DOUYIN">抖音</el-radio-button>
      </el-radio-group>
    </el-form-item>
    <el-form-item label="券码">
      <el-input
        v-model="code"
        style="width: 190px"
        data-testid="cashier-groupon-code"
        @change="coupon = undefined"
      />
    </el-form-item>
    <el-form-item>
      <el-button :disabled="!code.trim()" data-testid="cashier-groupon-prepare" @click="doPrepare"
        >校验</el-button
      >
      <el-button
        type="success"
        :disabled="!coupon || coupon.status !== 'VALID'"
        :loading="busy"
        data-testid="cashier-groupon-redeem"
        @click="doRedeem"
      >
        核销收款
      </el-button>
    </el-form-item>
    <el-form-item v-if="coupon">
      <el-tag :type="coupon.status === 'VALID' ? 'success' : 'warning'">
        {{ coupon.dealName || '团购券' }} {{ fmtMoney(coupon.amount) }}
        {{ coupon.status === 'VALID' ? '可用' : coupon.status }}
      </el-tag>
      <span v-if="coupon.amount && coupon.amount > remaining" class="ml-8px text-red-500 text-12px"
        >面值超过未收金额</span
      >
    </el-form-item>
  </el-form>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as PayApi from '@/api/moozu/pay'
import type { GrouponCouponInfo } from '@/api/moozu/pay'
import { fmtMoney, IdempotentAction } from '../common'

defineOptions({ name: 'MoozuCashierGrouponPay' })

/** 团购券收款：先校验券（平台、面值、是否可用），再核销入账（收款方式 GROUPON_MT / GROUPON_DY） */
const props = defineProps<{ billId: string; remaining: number }>()
const emit = defineEmits<{ (e: 'paid'): void }>()

const actions = new IdempotentAction()
const platform = ref('MEITUAN')
const code = ref('')
const coupon = ref<GrouponCouponInfo>()
const busy = ref(false)

const doPrepare = async () => {
  coupon.value = await PayApi.prepareGroupon({ platform: platform.value, code: code.value.trim() })
}

const doRedeem = async () => {
  busy.value = true
  try {
    const c = code.value.trim()
    const g = await actions.run(
      `groupon:${props.billId}:${platform.value}:${c}`,
      (idempotencyKey) =>
        PayApi.redeemGroupon({
          billId: props.billId,
          platform: platform.value,
          code: c,
          idempotencyKey
        })
    )
    if (g.status === 'REDEEMED') {
      ElMessage.success(`团购券已核销 ${fmtMoney(g.amount)}`)
    } else {
      ElMessage.warning(`核销结果：${g.status} ${g.failReason || ''}`)
    }
    code.value = ''
    coupon.value = undefined
    emit('paid')
  } finally {
    busy.value = false
  }
}
</script>
