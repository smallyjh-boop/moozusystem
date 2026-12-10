<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <el-form inline @submit.prevent>
        <el-form-item label="营业日">
          <el-date-picker
            v-model="date"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            style="width: 150px"
            @change="load"
          />
        </el-form-item>
        <el-form-item>
          <el-button @click="load">查询</el-button>
          <el-button type="primary" :loading="busy" data-testid="daily-generate" @click="doGenerate"
            >生成 / 重算日报</el-button
          >
          <el-button :loading="busy" @click="doDayEnd">日终重跑（核对 + 日报 + AI 日报）</el-button>
        </el-form-item>
      </el-form>
      <el-empty
        v-if="!report"
        description="该营业日还没有日报（营业日结束后自动生成，也可手动生成）"
      />
      <template v-else>
        <el-descriptions :column="5" border size="small" data-testid="daily-summary">
          <el-descriptions-item label="营收">
            <b data-testid="daily-revenue">{{ money(report.revenue) }}</b>
          </el-descriptions-item>
          <el-descriptions-item label="实收">{{ money(report.paidAmount) }}</el-descriptions-item>
          <el-descriptions-item label="结清单数">{{ report.paidBillCount }}</el-descriptions-item>
          <el-descriptions-item label="未结单数">{{ report.unpaidBillCount }}</el-descriptions-item>
          <el-descriptions-item label="客单价">{{ money(report.avgBill) }}</el-descriptions-item>
          <el-descriptions-item label="开台数"
            >{{ report.sessionCount }}（取消
            {{ report.cancelledSessionCount }}）</el-descriptions-item
          >
          <el-descriptions-item label="客人数">{{ report.guestCount }}</el-descriptions-item>
          <el-descriptions-item label="包房利用率">{{
            fmtBps(report.roomUtilizationBps)
          }}</el-descriptions-item>
          <el-descriptions-item label="折扣">{{
            money(report.discountAmount)
          }}</el-descriptions-item>
          <el-descriptions-item label="冲销">{{ money(report.voidAmount) }}</el-descriptions-item>
          <el-descriptions-item label="会员单"
            >{{ report.memberBillCount }} 单 /
            {{ money(report.memberRevenue) }}</el-descriptions-item
          >
          <el-descriptions-item label="钟数"
            >{{ report.clockCount }} 个 / {{ money(report.clockRevenue) }}</el-descriptions-item
          >
          <el-descriptions-item label="提成">{{
            money(report.commissionAmount)
          }}</el-descriptions-item>
          <el-descriptions-item label="点歌">{{ report.songCount }} 首</el-descriptions-item>
          <el-descriptions-item label="赠送">{{ report.giftCount }} 次</el-descriptions-item>
          <el-descriptions-item label="异常"
            >{{ report.anomalyCount }}（高 {{ report.anomalyHighCount }}）</el-descriptions-item
          >
          <el-descriptions-item label="授权"
            >{{ report.authCount }}（拒绝 {{ report.authDeniedCount }}）</el-descriptions-item
          >
          <el-descriptions-item label="越权取消开台">{{
            report.cancelOverrideCount
          }}</el-descriptions-item>
          <el-descriptions-item label="生成"
            >第 {{ report.generation }} 次 ·
            {{ fmtTime(report.generatedAtUtc) }}</el-descriptions-item
          >
          <el-descriptions-item label="币种">{{ report.currency }}</el-descriptions-item>
        </el-descriptions>

        <el-tabs v-model="dimType" class="mt-12px">
          <el-tab-pane v-for="(v, k) in DIM_TYPES" :key="k" :label="v" :name="k" />
        </el-tabs>
        <el-table
          :data="dimRows"
          size="small"
          :data-testid="'dim-' + dimType"
          empty-text="没有数据"
        >
          <el-table-column :label="DIM_TYPES[dimType]" min-width="140">
            <template #default="{ row }">{{ dimName(row) }}</template>
          </el-table-column>
          <el-table-column :label="dimType === 'ANOMALY_TYPE' ? '次数' : '金额'" width="140">
            <template #default="{ row }">{{
              dimType === 'ANOMALY_TYPE' ? row.qty : money(row.amount)
            }}</template>
          </el-table-column>
          <el-table-column label="占比" min-width="220">
            <template #default="{ row }">
              <div class="flex items-center gap-8px">
                <div class="bar"
                  ><div class="bar-in" :style="{ width: share(row) + '%' }"></div
                ></div>
                <span class="text-12px">{{ share(row).toFixed(1) }}%</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            v-if="dimType !== 'ANOMALY_TYPE'"
            label="笔数 / 次数"
            prop="qty"
            width="100"
          />
          <el-table-column
            v-if="dimType === 'ROOM' || dimType === 'TECHNICIAN'"
            label="分钟"
            prop="minutes"
            width="90"
          />
          <el-table-column v-if="dimType === 'TECHNICIAN'" label="提成" width="110">
            <template #default="{ row }">{{ money(row.extraAmount) }}</template>
          </el-table-column>
        </el-table>
      </template>

      <div class="font-bold mt-16px mb-8px">近 7 天</div>
      <el-table :data="recent" size="small">
        <el-table-column label="营业日" prop="businessDate" width="110" />
        <el-table-column label="营收" width="120">
          <template #default="{ row }">{{ money(row.revenue) }}</template>
        </el-table-column>
        <el-table-column label="结清单数" prop="paidBillCount" width="90" />
        <el-table-column label="客人数" prop="guestCount" width="80" />
        <el-table-column label="客单价" width="110">
          <template #default="{ row }">{{ money(row.avgBill) }}</template>
        </el-table-column>
        <el-table-column label="利用率" width="90">
          <template #default="{ row }">{{ fmtBps(row.roomUtilizationBps) }}</template>
        </el-table-column>
        <el-table-column label="钟数" prop="clockCount" width="70" />
        <el-table-column label="异常" prop="anomalyCount" width="70" />
      </el-table>
    </template>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as AuditApi from '@/api/moozu/audit'
import type { StoreDailyDimVO, StoreDailyReportVO } from '@/api/moozu/audit'
import { fmtMoney } from '@/views/moozu/common'
import {
  PAY_METHOD_LABELS,
  fmtBps,
  fmtTime,
  todayStr,
  useStoreDay
} from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'ReportDaily' })

const DIM_TYPES: Record<string, string> = {
  PAY_METHOD: '收款方式',
  CATEGORY: '品类',
  ROOM: '包房',
  TECHNICIAN: '技师',
  MEMBER_LEVEL: '会员等级',
  ANOMALY_TYPE: '异常类型'
}
const CATEGORY_LABELS: Record<string, string> = {
  PRODUCT: '商品',
  SERVICE: '服务 / 技师钟',
  ROOM_FEE: '房费',
  MIN_CHARGE: '低消补足',
  DISCOUNT: '折扣',
  ADJUST: '调整'
}

const date = useStoreDay()
const report = ref<StoreDailyReportVO | null>(null)
const dims = ref<StoreDailyDimVO[]>([])
const recent = ref<StoreDailyReportVO[]>([])
const dimType = ref('PAY_METHOD')
const busy = ref(false)

const money = (v?: number) => fmtMoney(v ?? 0, report.value?.currency || 'CNY')
const dimRows = computed(() => dims.value.filter((d) => d.dimType === dimType.value))
const dimTotal = computed(() =>
  dimRows.value.reduce(
    (s, d) => s + Math.abs(dimType.value === 'ANOMALY_TYPE' ? d.qty : d.amount),
    0
  )
)
const share = (d: StoreDailyDimVO) => {
  const v = Math.abs(dimType.value === 'ANOMALY_TYPE' ? d.qty : d.amount)
  return dimTotal.value ? (v / dimTotal.value) * 100 : 0
}
const dimName = (d: StoreDailyDimVO) => {
  if (dimType.value === 'PAY_METHOD') return PAY_METHOD_LABELS[d.dimCode] || d.dimName || d.dimCode
  if (dimType.value === 'CATEGORY') return CATEGORY_LABELS[d.dimCode] || d.dimName || d.dimCode
  return d.dimName || d.dimCode
}

const load = async () => {
  const [v, list] = await Promise.all([
    AuditApi.getDailyReport(date.value),
    AuditApi.listDailyReports(todayStr(-6), todayStr())
  ])
  report.value = v?.report || null
  dims.value = v?.dims || []
  recent.value = list
}
const { storeId } = useStorePage(load)

const doGenerate = async () => {
  busy.value = true
  try {
    await AuditApi.generateDailyReport(date.value)
    ElMessage.success('日报已生成')
    await load()
  } finally {
    busy.value = false
  }
}

const doDayEnd = async () => {
  busy.value = true
  try {
    await AuditApi.runDayEnd(date.value)
    ElMessage.success('日终已重跑（账实核对、日报、AI 日报）')
    await load()
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.bar {
  width: 140px;
  height: 8px;
  overflow: hidden;
  background: var(--el-fill-color);
  border-radius: 4px;
}

.bar-in {
  height: 100%;
  background: var(--el-color-primary);
}
</style>
