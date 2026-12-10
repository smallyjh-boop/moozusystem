<template>
  <div class="flex items-center gap-8px flex-wrap" data-testid="bill-picker-wrap">
    <el-date-picker
      v-model="day"
      type="date"
      value-format="YYYY-MM-DD"
      :clearable="false"
      style="width: 150px"
      data-testid="bill-picker-date"
      @change="load"
    />
    <el-select
      v-model="status"
      clearable
      placeholder="全部状态"
      style="width: 110px"
      data-testid="bill-picker-status"
      @change="load"
    >
      <el-option v-for="(label, k) in BILL_STATUS" :key="k" :value="k" :label="label" />
    </el-select>
    <el-select
      :model-value="modelValue"
      filterable
      allow-create
      default-first-option
      clearable
      :loading="loading"
      placeholder="选账单 / 输入账单编号"
      style="width: 340px"
      data-testid="bill-picker"
      @update:model-value="(v: string) => emit('update:modelValue', v ? String(v) : '')"
      @visible-change="(open: boolean) => open && load()"
    >
      <el-option v-for="o in options" :key="o.id" :value="String(o.id)" :label="labelOf(o)">
        <span>{{ labelOf(o) }}</span>
        <span class="ml-8px text-12px text-gray-400">{{ o.id }}</span>
      </el-option>
      <template v-if="total > options.length" #footer>
        <span class="text-12px text-gray-400"
          >共 {{ total }} 张，只列最近 {{ options.length }} 张，可输入账单编号</span
        >
      </template>
    </el-select>
  </div>
</template>

<script lang="ts" setup>
import { ref, watch } from 'vue'
import * as PayApi from '@/api/moozu/pay'
import type { BillRowVO } from '@/api/moozu/pay'
import { fmtMoney } from '@/views/moozu/common'
import { useStoreDay } from './labels'
import { useStorePage } from './useStorePage'

/**
 * 选账单：按门店营业日（默认当前营业日）列出本店账单（后端 /trade/bill/page），可按状态筛选，也可直接输入账单编号。
 * 退款 / 团购 / 支付单 / 打印等按账单查询的页面共用。
 */
defineOptions({ name: 'MoozuBillPicker' })
const props = defineProps<{
  modelValue?: string
  /** 初始营业日（如从收银台跳转带过来）；不传 = 门店当前营业日 */
  businessDate?: string
  /** 初始状态筛选 */
  defaultStatus?: string
}>()
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void }>()

const BILL_STATUS: Record<string, string> = {
  OPEN: '消费中',
  SETTLING: '结账中',
  PAID: '已结清',
  CANCELLED: '已取消',
  MERGED: '已并单'
}

const day = useStoreDay()
const status = ref(props.defaultStatus || '')
const options = ref<BillRowVO[]>([])
const total = ref(0)
const loading = ref(false)

const labelOf = (b: BillRowVO) =>
  `${b.roomNo || '未知包房'} · ${BILL_STATUS[b.status] || b.status} · 应收 ${fmtMoney(b.amountDue, b.currency)} / 已收 ${fmtMoney(b.paidAmount, b.currency)}`

const load = async () => {
  if (!day.value) return
  loading.value = true
  try {
    const page = await PayApi.pageBills({
      businessDate: day.value,
      status: status.value || undefined,
      pageNo: 1,
      pageSize: 100
    })
    options.value = page.list
    total.value = page.total
  } catch {
    options.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

watch(
  () => props.businessDate,
  (d) => {
    if (d) {
      day.value = d
      load()
    }
  },
  { immediate: true }
)

useStorePage(load)
</script>
