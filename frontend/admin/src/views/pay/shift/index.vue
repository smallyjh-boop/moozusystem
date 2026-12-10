<template>
  <el-row :gutter="12">
    <el-col :span="10">
      <ContentWrap>
        <div class="font-bold mb-12px">我的班次</div>
        <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
        <template v-else-if="!current">
          <el-form inline @submit.prevent>
            <el-form-item label="备用金（元）">
              <el-input v-model="openingFloat" style="width: 140px" data-testid="shift-float" />
            </el-form-item>
            <el-form-item>
              <el-button type="primary" :loading="busy" data-testid="shift-open" @click="doOpen"
                >上班登记</el-button
              >
            </el-form-item>
          </el-form>
          <el-text type="info"
            >没有未交班的班次。上班先登记钱箱备用金，交班时按"备用金 + 现金净收"核对。</el-text
          >
        </template>
        <template v-else>
          <el-descriptions :column="2" border size="small" data-testid="shift-current">
            <el-descriptions-item label="收银员">{{
              current.shift.cashierName
            }}</el-descriptions-item>
            <el-descriptions-item label="营业日">{{
              current.shift.businessDate
            }}</el-descriptions-item>
            <el-descriptions-item label="上班时间">{{
              fmtTime(current.shift.openedAtUtc)
            }}</el-descriptions-item>
            <el-descriptions-item label="备用金">{{
              fmtMoney(current.summary.openingFloat, cur)
            }}</el-descriptions-item>
            <el-descriptions-item label="收款合计">{{
              fmtMoney(current.summary.collectedTotal, cur)
            }}</el-descriptions-item>
            <el-descriptions-item label="退款合计">{{
              fmtMoney(current.summary.refundedTotal, cur)
            }}</el-descriptions-item>
            <el-descriptions-item label="现金净收">{{
              fmtMoney(current.summary.cashNet, cur)
            }}</el-descriptions-item>
            <el-descriptions-item label="应有现金">
              <b data-testid="shift-expected">{{ fmtMoney(current.summary.expectedCash, cur) }}</b>
            </el-descriptions-item>
          </el-descriptions>
          <MethodTable :lines="current.summary.methods" :currency="cur" class="mt-8px" />
          <el-form label-width="100px" class="mt-12px" @submit.prevent>
            <el-form-item label="实点现金（元）">
              <el-input
                v-model="close.countedCash"
                style="width: 160px"
                data-testid="shift-counted"
              />
              <span
                v-if="diff !== null"
                class="ml-8px"
                :class="diff === 0 ? 'text-green-600' : 'text-red-500'"
              >
                差额 {{ fmtMoney(diff, cur) }}
              </span>
            </el-form-item>
            <el-form-item v-if="diff !== null && diff !== 0" label="差额说明" required>
              <el-input
                v-model="close.diffReason"
                maxlength="255"
                data-testid="shift-diff-reason"
              />
            </el-form-item>
            <el-form-item>
              <el-button type="warning" :loading="busy" data-testid="shift-close" @click="doClose"
                >交班</el-button
              >
            </el-form-item>
          </el-form>
        </template>
      </ContentWrap>
    </el-col>

    <el-col :span="14">
      <ContentWrap>
        <div class="flex items-center gap-8px mb-12px">
          <span class="font-bold">交班单</span>
          <el-date-picker
            v-model="date"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            style="width: 150px"
          />
          <el-button @click="loadDay">查询</el-button>
        </div>
        <el-table :data="shifts" size="small" data-testid="shift-table">
          <el-table-column label="收银员" prop="cashierName" width="100" />
          <el-table-column label="状态" width="80">
            <template #default="{ row }">{{ row.status === 'OPEN' ? '当班' : '已交班' }}</template>
          </el-table-column>
          <el-table-column label="备用金" width="100">
            <template #default="{ row }">{{ fmtMoney(row.openingFloat, row.currency) }}</template>
          </el-table-column>
          <el-table-column label="应有现金" width="100">
            <template #default="{ row }">{{ fmtMoney(row.expectedCash, row.currency) }}</template>
          </el-table-column>
          <el-table-column label="实点" width="100">
            <template #default="{ row }">{{ fmtMoney(row.countedCash, row.currency) }}</template>
          </el-table-column>
          <el-table-column label="差额" width="90">
            <template #default="{ row }">
              <span :class="{ 'text-red-500': row.cashDiff }">{{
                fmtMoney(row.cashDiff, row.currency)
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="说明" prop="diffReason" min-width="120" show-overflow-tooltip />
          <el-table-column label="交班时间" width="150">
            <template #default="{ row }">{{ fmtTime(row.closedAtUtc) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="viewShift(row.id)">明细</el-button>
              <el-button v-if="row.status !== 'OPEN'" link type="warning" @click="openAdjust(row)"
                >修正</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <template v-if="daily">
          <div class="flex items-center gap-8px my-8px">
            <span class="font-bold">当日汇总</span>
            <el-tag size="small" :type="daily.consistent ? 'success' : 'danger'">
              {{ daily.consistent ? '交班合计 = 当日收退款' : '交班合计与当日不一致' }}
            </el-tag>
            <el-tag size="small" :type="daily.reconcileBalanced ? 'success' : 'danger'">
              {{ daily.reconcileBalanced ? '交易对账平' : '交易对账有差异' }}
            </el-tag>
          </div>
          <MethodTable :lines="daily.dayTotals" />
          <el-alert
            v-if="daily.uncoveredPayments.length"
            type="warning"
            :closable="false"
            class="mt-8px"
            :title="`不在任何班次内的收款 ${daily.uncoveredPayments.length} 笔，合计 ${fmtMoney(daily.uncoveredAmount)}`"
          />
          <el-alert
            v-for="m in daily.reconcileMismatches"
            :key="m"
            type="error"
            :closable="false"
            class="mt-4px"
            :title="m"
          />
        </template>
      </ContentWrap>
    </el-col>
  </el-row>

  <el-dialog v-model="viewVisible" title="交班单明细" width="640px">
    <template v-if="viewing">
      <el-descriptions :column="2" border size="small">
        <el-descriptions-item label="收银员">{{ viewing.shift.cashierName }}</el-descriptions-item>
        <el-descriptions-item label="营业日">{{ viewing.shift.businessDate }}</el-descriptions-item>
        <el-descriptions-item label="应有现金">{{
          fmtMoney(viewing.summary.expectedCash)
        }}</el-descriptions-item>
        <el-descriptions-item label="实点">{{
          fmtMoney(viewing.shift.countedCash)
        }}</el-descriptions-item>
      </el-descriptions>
      <MethodTable :lines="viewing.summary.methods" class="mt-8px" />
    </template>
  </el-dialog>

  <el-dialog v-model="adjust.visible" title="店长修正实点现金" width="420px">
    <el-form label-width="100px" @submit.prevent>
      <el-form-item label="实点现金（元）">
        <el-input v-model="adjust.countedCash" />
      </el-form-item>
      <el-form-item label="修正原因" required>
        <el-input v-model="adjust.reason" maxlength="255" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="adjust.visible = false">取消</el-button>
      <el-button type="primary" @click="doAdjust">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, defineComponent, h, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElTable, ElTableColumn } from 'element-plus'
import * as PayApi from '@/api/moozu/pay'
import type { MethodLine, ShiftDailyVO, ShiftVO, ShiftViewVO } from '@/api/moozu/pay'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { fmtMoney, toMinorUnits } from '@/views/moozu/common'
import { fmtTime, useStoreDay } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'MoozuPayShift' })

/** 收款方式汇总表 */
const MethodTable = defineComponent({
  props: {
    lines: { type: Array as () => MethodLine[], default: () => [] },
    currency: { type: String, default: 'CNY' }
  },
  setup(props) {
    const money = (v: number) => fmtMoney(v, props.currency)
    return () =>
      h(ElTable, { data: props.lines, size: 'small' }, () => [
        h(ElTableColumn, { label: '方式', prop: 'name' }),
        h(ElTableColumn, { label: '收款笔数', prop: 'payCount', width: 80 }),
        h(
          ElTableColumn,
          { label: '收款', width: 110 },
          { default: ({ row }: any) => money(row.collected) }
        ),
        h(ElTableColumn, { label: '退款笔数', prop: 'refundCount', width: 80 }),
        h(
          ElTableColumn,
          { label: '退款', width: 110 },
          { default: ({ row }: any) => money(row.refunded) }
        ),
        h(
          ElTableColumn,
          { label: '净额', width: 110 },
          { default: ({ row }: any) => money(row.net) }
        )
      ])
  }
})

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const current = ref<ShiftViewVO | null>(null)
const openingFloat = ref('0')
const close = reactive({ countedCash: '', diffReason: '' })
const busy = ref(false)
const date = useStoreDay()
const shifts = ref<ShiftVO[]>([])
const daily = ref<ShiftDailyVO>()
const viewing = ref<ShiftViewVO>()
const viewVisible = ref(false)
const adjust = reactive({ visible: false, shiftId: '' as string, countedCash: '', reason: '' })

const cur = computed(() => current.value?.shift.currency || 'CNY')
const diff = computed(() => {
  if (!current.value || !close.countedCash.trim()) return null
  try {
    return toMinorUnits(close.countedCash) - current.value.summary.expectedCash
  } catch {
    return null
  }
})

const loadCurrent = async () => {
  if (!storeId.value) return
  current.value = await PayApi.getCurrentShift()
}

const loadDay = async () => {
  if (!storeId.value) return
  const [list, d] = await Promise.all([
    PayApi.listShifts(date.value),
    PayApi.getShiftDaily(date.value)
  ])
  shifts.value = list
  daily.value = d
}

const run = async (fn: () => Promise<void>) => {
  busy.value = true
  try {
    await fn()
  } finally {
    busy.value = false
  }
}

const doOpen = () =>
  run(async () => {
    let v: number
    try {
      v = toMinorUnits(openingFloat.value || '0')
    } catch (e: any) {
      ElMessage.error(e.message)
      return
    }
    await PayApi.openShift(v)
    ElMessage.success('已上班')
    await Promise.all([loadCurrent(), loadDay()])
  })

const doClose = () =>
  run(async () => {
    if (diff.value === null) {
      ElMessage.error('请填写实点现金')
      return
    }
    if (diff.value !== 0 && !close.diffReason.trim()) {
      ElMessage.error('现金有差额，必须填写说明')
      return
    }
    const v = await PayApi.closeShift({
      shiftId: current.value!.shift.id,
      countedCash: toMinorUnits(close.countedCash),
      diffReason: close.diffReason.trim() || undefined
    })
    ElMessage.success(`已交班，差额 ${fmtMoney(v.shift.cashDiff, v.shift.currency)}`)
    Object.assign(close, { countedCash: '', diffReason: '' })
    await Promise.all([loadCurrent(), loadDay()])
  })

const viewShift = async (id: string) => {
  viewing.value = await PayApi.getShift(id)
  viewVisible.value = true
}

const openAdjust = (row: any) => {
  Object.assign(adjust, {
    visible: true,
    shiftId: row.id,
    countedCash: fmtMoney(row.countedCash, 'X').replace('X ', ''),
    reason: ''
  })
}

const doAdjust = async () => {
  if (!adjust.reason.trim()) {
    ElMessage.error('请填写修正原因')
    return
  }
  let v: number
  try {
    v = toMinorUnits(adjust.countedCash)
  } catch (e: any) {
    ElMessage.error(e.message)
    return
  }
  await PayApi.adjustShiftCash({
    shiftId: adjust.shiftId,
    countedCash: v,
    reason: adjust.reason.trim()
  })
  ElMessage.success('已修正（记入收银审计）')
  adjust.visible = false
  await loadDay()
}

watch(storeId, () => Promise.all([loadCurrent(), loadDay()]))
onMounted(async () => {
  try {
    await moozuStore.load()
  } catch {
    /* 顶栏会提示 */
  }
  await Promise.all([loadCurrent(), loadDay()])
})
</script>
