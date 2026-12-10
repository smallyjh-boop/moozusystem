<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="通道">
        <el-select v-model="channel" style="width: 120px">
          <el-option v-for="(v, k) in CHANNEL_LABELS" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="营业日">
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
        />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="reconcile-query" @click="load"
          >拉取对账单并核对</el-button
        >
      </el-form-item>
    </el-form>
    <template v-if="report">
      <el-descriptions
        :column="4"
        border
        size="small"
        class="mb-12px"
        data-testid="reconcile-summary"
      >
        <el-descriptions-item label="子商户">{{ report.subMchId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="结果">
          <el-tag :type="report.balanced ? 'success' : 'danger'">{{
            report.balanced ? '一致' : `差异 ${report.diffs.length} 条`
          }}</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="平台笔数 / 金额"
          >{{ report.platformLines }} / {{ fmtMoney(report.platformAmount) }}</el-descriptions-item
        >
        <el-descriptions-item label="本地笔数 / 金额"
          >{{ report.localLines }} / {{ fmtMoney(report.localAmount) }}</el-descriptions-item
        >
        <el-descriptions-item label="通道账单自然日" :span="2">
          <span data-testid="reconcile-statement-dates">{{
            (report.statementDates || []).join('、') || '-'
          }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="跨零点归入相邻营业日" :span="2"
          >{{ report.crossDayExcluded || 0 }} 笔</el-descriptions-item
        >
      </el-descriptions>
      <el-text type="info" size="small" class="mb-8px" style="display: block"
        >通道 / 平台账单按自然日出，本地按营业日：自动拉取营业日覆盖的相邻自然日账单合并比对，
        属于前一 / 后一营业日的单据不计入本日，不再误报跨零点差异。</el-text
      >
      <el-table :data="report.diffs" size="small" empty-text="没有差异">
        <el-table-column label="差异" width="160">
          <template #default="{ row }">{{ DIFF_TYPES[row.type] || row.type }}</template>
        </el-table-column>
        <el-table-column label="类别" prop="kind" width="100" />
        <el-table-column label="单号" prop="refNo" min-width="180" />
        <el-table-column label="子单号" prop="subNo" min-width="140" />
        <el-table-column label="平台金额" width="120">
          <template #default="{ row }">{{ fmtMoney(row.platformAmount) }}</template>
        </el-table-column>
        <el-table-column label="本地金额" width="120">
          <template #default="{ row }">{{ fmtMoney(row.localAmount) }}</template>
        </el-table-column>
      </el-table>
    </template>
    <el-empty v-else description="选择通道和营业日后核对" />
  </ContentWrap>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import * as PayApi from '@/api/moozu/pay'
import type { StatementReportVO } from '@/api/moozu/pay'
import { fmtMoney } from '@/views/moozu/common'
import { CHANNEL_LABELS, useStoreDay } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuPayReconcile' })

const DIFF_TYPES: Record<string, string> = {
  PLATFORM_ONLY: '平台有、本地无',
  LOCAL_ONLY: '本地有、平台无',
  AMOUNT_MISMATCH: '金额不一致',
  STATUS_MISMATCH: '状态不一致'
}

const channel = ref('WECHAT')
const date = useStoreDay()
const report = ref<StatementReportVO>()

const load = async () => {
  report.value = await PayApi.getPayStatement(channel.value, date.value)
}
useStorePage(() => undefined)
</script>
