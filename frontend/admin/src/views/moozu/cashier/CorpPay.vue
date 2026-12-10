<template>
  <el-form inline data-testid="corp-pay" @submit.prevent>
    <el-form-item label="挂账单位">
      <el-select
        v-model="customerId"
        filterable
        style="width: 220px"
        data-testid="corp-customer"
        @visible-change="(o: boolean) => o && load()"
      >
        <el-option
          v-for="c in customers"
          :key="c.customer.id"
          :value="String(c.customer.id)"
          :label="c.customer.name"
          :disabled="c.customer.status !== 0"
        >
          {{ c.customer.name }}
          <span class="ml-8px text-12px text-gray-400"
            >可用 {{ fmtMoney(c.available, c.customer.currency) }}</span
          >
        </el-option>
      </el-select>
    </el-form-item>
    <el-form-item label="签单人">
      <el-select v-model="signerId" clearable style="width: 140px" data-testid="corp-signer">
        <el-option v-for="s in signers" :key="s.id" :value="String(s.id)" :label="s.name" />
      </el-select>
    </el-form-item>
    <el-form-item label="金额（元）">
      <el-input v-model="amount" style="width: 120px" data-testid="corp-amount" />
    </el-form-item>
    <el-form-item>
      <el-button
        type="success"
        :disabled="!customerId"
        :loading="busy"
        data-testid="corp-charge"
        @click="doCharge"
      >
        挂账收款
      </el-button>
    </el-form-item>
    <el-form-item v-if="selected">
      <span class="text-12px text-gray-500">
        额度 {{ fmtMoney(selected.customer.creditLimit, selected.customer.currency) }}，已用
        {{ fmtMoney(selected.customer.usedAmount, selected.customer.currency) }}，可用
        {{ fmtMoney(selected.available, selected.customer.currency) }}
      </span>
    </el-form-item>
  </el-form>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import * as SvcApi from '@/api/moozu/service'
import type { CorpCustomerViewVO } from '@/api/moozu/service'
import { fmtMoney, toMinorUnits, IdempotentAction } from '../common'

defineOptions({ name: 'MoozuCashierCorpPay' })

/** 企业挂账收款：额度内条件扣减（后端校验额度与逾期），签单人可选 */
const props = defineProps<{ billId: string; remaining: number }>()
const emit = defineEmits<{ (e: 'paid'): void }>()

const actions = new IdempotentAction()
const customers = ref<CorpCustomerViewVO[]>([])
const customerId = ref('')
const signerId = ref('')
const amount = ref('')
const busy = ref(false)

const selected = computed(() =>
  customers.value.find((c) => String(c.customer.id) === customerId.value)
)
const signers = computed(() => (selected.value?.signers || []).filter((s) => s.status === 0))

const load = async () => {
  customers.value = await SvcApi.listCorpCustomers()
}

watch(
  () => props.remaining,
  (r) => (amount.value = fmtMoney(r, 'X').replace('X ', '')),
  { immediate: true }
)
watch(customerId, () => (signerId.value = ''))

const doCharge = async () => {
  let v: number
  try {
    v = toMinorUnits(amount.value)
  } catch (e: any) {
    ElMessage.error(e.message)
    return
  }
  if (v <= 0 || v > props.remaining) {
    ElMessage.error('挂账金额必须大于 0 且不超过未收金额')
    return
  }
  busy.value = true
  try {
    await actions.run(`corp:${props.billId}:${customerId.value}:${v}`, (idempotencyKey) =>
      SvcApi.chargeCorpBill({
        billId: props.billId,
        customerId: customerId.value,
        signerId: signerId.value || undefined,
        amount: v,
        idempotencyKey
      })
    )
    ElMessage.success(`已挂账 ${fmtMoney(v)}`)
    await load()
    emit('paid')
  } finally {
    busy.value = false
  }
}

onMounted(load)
</script>
