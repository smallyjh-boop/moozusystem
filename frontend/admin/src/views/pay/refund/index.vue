<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="账单">
        <BillPicker v-model="billId" :business-date="routeDate" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :disabled="!billId" data-testid="refund-query" @click="load"
          >查询</el-button
        >
      </el-form-item>
    </el-form>
    <el-alert
      type="info"
      :closable="false"
      class="mb-12px"
      title="退款只追加记录、按原路退回（现金退现金、储值退回储值账户、通道原路退），每笔收款最多退到它的可退余额；已结账退款不改变账单。"
    />

    <div class="font-bold mb-8px">可退收款</div>
    <el-table
      :data="refundable"
      size="small"
      data-testid="refundable-table"
      empty-text="选择账单后查询"
    >
      <el-table-column label="收款编号" prop="paymentId" min-width="170" />
      <el-table-column label="方式" width="110">
        <template #default="{ row }">{{ PAY_METHOD_LABELS[row.method] || row.method }}</template>
      </el-table-column>
      <el-table-column label="实收" width="120">
        <template #default="{ row }">{{ fmtMoney(row.paidAmount) }}</template>
      </el-table-column>
      <el-table-column label="已退" width="120">
        <template #default="{ row }">{{ fmtMoney(row.refundedAmount) }}</template>
      </el-table-column>
      <el-table-column label="可退" width="120">
        <template #default="{ row }">{{ fmtMoney(row.paidAmount - row.refundedAmount) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button
            v-if="row.paidAmount > row.refundedAmount"
            link
            type="danger"
            :data-testid="'refund-' + row.method"
            @click="openRefund(row)"
          >
            退款
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="billId && refundable.length" class="mt-8px">
      <el-button type="danger" plain @click="openRefund()"
        >整单退款（按收款从新到旧分摊）</el-button
      >
    </div>

    <div class="font-bold my-8px">本账单退款记录</div>
    <el-table :data="refunds" size="small" data-testid="refund-table">
      <el-table-column label="退款单号" prop="refundNo" min-width="190" />
      <el-table-column label="方式" width="100">
        <template #default="{ row }">{{ PAY_METHOD_LABELS[row.method] || row.method }}</template>
      </el-table-column>
      <el-table-column label="金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="类型" width="110">
        <template #default="{ row }">{{ REFUND_MODES[row.refundMode] || row.refundMode }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="原因" prop="reason" min-width="140" show-overflow-tooltip />
      <el-table-column label="营业日" prop="businessDate" width="110" />
      <el-table-column label="时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.refundedAtUtc || row.createdAtUtc) }}</template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="营业日">
        <el-date-picker
          v-model="dayList.date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
          data-testid="refund-day"
          @change="loadDay(1)"
        />
      </el-form-item>
      <el-form-item label="状态">
        <el-select
          v-model="dayList.status"
          clearable
          placeholder="全部"
          style="width: 110px"
          @change="loadDay(1)"
        >
          <el-option label="处理中" value="PROCESSING" />
          <el-option label="成功" value="SUCCESS" />
          <el-option label="失败" value="FAILED" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button data-testid="refund-day-query" @click="loadDay(1)">查询当日退款</el-button>
      </el-form-item>
    </el-form>
    <el-table
      :data="dayList.rows"
      size="small"
      data-testid="refund-day-table"
      empty-text="当日没有退款"
    >
      <el-table-column label="退款单号" prop="refundNo" min-width="190" />
      <el-table-column label="账单" min-width="170">
        <template #default="{ row }">
          <el-button link type="primary" @click="billId = String(row.billId)">{{
            row.billId
          }}</el-button>
        </template>
      </el-table-column>
      <el-table-column label="方式" width="100">
        <template #default="{ row }">{{ PAY_METHOD_LABELS[row.method] || row.method }}</template>
      </el-table-column>
      <el-table-column label="金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag size="small" :type="statusType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="原因" prop="reason" min-width="140" show-overflow-tooltip />
      <el-table-column label="时间" width="160">
        <template #default="{ row }">{{ fmtTime(row.refundedAtUtc || row.createdAtUtc) }}</template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-if="dayList.total > dayList.pageSize"
      class="mt-8px"
      layout="total, prev, pager, next"
      :total="dayList.total"
      :page-size="dayList.pageSize"
      :current-page="dayList.pageNo"
      @current-change="loadDay"
    />
  </ContentWrap>

  <el-dialog
    v-model="dialog.visible"
    :title="
      dialog.row
        ? '退款：' + (PAY_METHOD_LABELS[dialog.row.method] || dialog.row.method)
        : '整单退款'
    "
    width="460px"
  >
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="可退">
        {{ fmtMoney(dialog.max) }}
      </el-form-item>
      <el-form-item label="金额（元）">
        <el-input
          v-model="dialog.amount"
          placeholder="留空 = 全部可退"
          data-testid="refund-amount"
        />
      </el-form-item>
      <el-form-item label="原因" required>
        <el-input
          v-model="dialog.reason"
          type="textarea"
          :rows="2"
          maxlength="255"
          data-testid="refund-reason"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialog.visible = false">取消</el-button>
      <el-button type="danger" :loading="busy" data-testid="refund-confirm" @click="doRefund"
        >确认退款</el-button
      >
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import * as PayApi from '@/api/moozu/pay'
import type { RefundableVO, RefundVO } from '@/api/moozu/pay'
import { fmtMoney, toMinorUnits, IdempotentAction } from '@/views/moozu/common'
import BillPicker from '@/views/moozu/backoffice/BillPicker.vue'
import {
  PAY_METHOD_LABELS,
  fmtTime,
  statusLabel,
  statusType,
  useStoreDay
} from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuPayRefund' })

const REFUND_MODES: Record<string, string> = {
  REVERSAL: '结账中撤销',
  POST_SETTLE: '已结账退款',
  AUTO: '自动退款'
}

const route = useRoute()
const actions = new IdempotentAction()
const billId = ref('')
const refunds = ref<RefundVO[]>([])
const refundable = ref<RefundableVO[]>([])
const busy = ref(false)
const dialog = reactive<{
  visible: boolean
  row?: RefundableVO
  max: number
  amount: string
  reason: string
}>({
  visible: false,
  max: 0,
  amount: '',
  reason: ''
})

/** 从收银台「退款」跳转过来时带的营业日 */
const routeDate = computed(() =>
  route.query.businessDate ? String(route.query.businessDate) : undefined
)

/** 可退收款：后端按收款记录即时计算（从未退过款的收款也返回全额可退） */
const load = async () => {
  if (!billId.value) return
  const r = await PayApi.listRefundsByBill(billId.value)
  refunds.value = r.refunds
  refundable.value = r.refundable
}
watch(billId, load)

// 从收银台「退款」跳转过来时带 billId
watch(
  () => route.query.billId,
  (id) => {
    if (id) billId.value = String(id)
  },
  { immediate: true }
)

// 当日退款记录（按营业日分页）
const dayList = reactive({
  date: useStoreDay(),
  status: '',
  rows: [] as RefundVO[],
  total: 0,
  pageNo: 1,
  pageSize: 20
})
const loadDay = async (pageNo = dayList.pageNo) => {
  dayList.pageNo = pageNo
  const page = await PayApi.pageRefunds({
    businessDate: dayList.date,
    status: dayList.status || undefined,
    pageNo,
    pageSize: dayList.pageSize
  })
  dayList.rows = page.list
  dayList.total = page.total
}
useStorePage(() => loadDay(1))

const openRefund = (row?: RefundableVO) => {
  dialog.row = row
  dialog.max = row
    ? row.paidAmount - row.refundedAmount
    : refundable.value.reduce((s, r) => s + r.paidAmount - r.refundedAmount, 0)
  dialog.amount = ''
  dialog.reason = ''
  dialog.visible = true
}

const doRefund = async () => {
  if (!dialog.reason.trim()) {
    ElMessage.error('请填写退款原因')
    return
  }
  let amount: number | undefined
  if (dialog.amount.trim()) {
    try {
      amount = toMinorUnits(dialog.amount)
    } catch (e: any) {
      ElMessage.error(e.message)
      return
    }
    if (amount <= 0 || amount > dialog.max) {
      ElMessage.error('退款金额必须大于 0 且不超过可退金额')
      return
    }
  }
  busy.value = true
  try {
    const slot = `refund:${billId.value}:${dialog.row?.paymentId || 'all'}:${amount ?? 'all'}`
    // 后端幂等键最长 40（整单退款时每笔收款再拼 ":收款编号"）
    const list = await actions.run(slot, (k) =>
      PayApi.createRefund({
        billId: billId.value,
        paymentId: dialog.row?.paymentId,
        amount,
        reason: dialog.reason.trim(),
        idempotencyKey: k.slice(0, 20)
      })
    )
    ElMessage.success(`已退款 ${fmtMoney(list.reduce((s, r) => s + r.amount, 0))}`)
    dialog.visible = false
    await load()
    await loadDay()
  } finally {
    busy.value = false
  }
}
</script>
