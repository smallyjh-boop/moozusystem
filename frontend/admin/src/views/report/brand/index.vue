<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="区间">
        <el-date-picker
          v-model="range"
          type="daterange"
          value-format="YYYY-MM-DD"
          :clearable="false"
          start-placeholder="开始"
          end-placeholder="结束"
          style="width: 260px"
        />
      </el-form-item>
      <el-form-item label="门店">
        <el-select
          v-model="storeIds"
          multiple
          collapse-tags
          clearable
          placeholder="全部可访问门店"
          style="width: 240px"
        >
          <el-option
            v-for="s in moozuStore.stores"
            :key="s.id"
            :value="String(s.id)"
            :label="s.name"
          />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="brand-query" @click="load">查询</el-button>
      </el-form-item>
    </el-form>
    <template v-if="data">
      <el-descriptions
        v-for="t in data.totals"
        :key="t.currency"
        :column="5"
        border
        size="small"
        class="mb-8px"
        :title="'合计（' + t.currency + '）'"
      >
        <el-descriptions-item label="门店数">{{ t.storeCount }}</el-descriptions-item>
        <el-descriptions-item label="营收">{{
          fmtMoney(t.revenue, t.currency)
        }}</el-descriptions-item>
        <el-descriptions-item label="结清单数">{{ t.paidBillCount }}</el-descriptions-item>
        <el-descriptions-item label="客人数">{{ t.guestCount }}</el-descriptions-item>
        <el-descriptions-item label="会员营收">{{
          fmtMoney(t.memberRevenue, t.currency)
        }}</el-descriptions-item>
        <el-descriptions-item label="钟房营收">{{
          fmtMoney(t.clockRevenue, t.currency)
        }}</el-descriptions-item>
        <el-descriptions-item label="异常"
          >{{ t.anomalyCount }}（高 {{ t.anomalyHighCount }}）</el-descriptions-item
        >
      </el-descriptions>
      <el-table
        :data="data.stores"
        size="small"
        data-testid="brand-table"
        empty-text="区间内没有日报"
      >
        <el-table-column label="门店" prop="storeName" min-width="140" />
        <el-table-column label="天数" prop="days" width="60" />
        <el-table-column
          label="营收"
          width="120"
          sortable
          :sort-method="(a: any, b: any) => a.revenue - b.revenue"
        >
          <template #default="{ row }">{{ fmtMoney(row.revenue, row.currency) }}</template>
        </el-table-column>
        <el-table-column label="结清单" prop="paidBillCount" width="80" />
        <el-table-column label="客人数" prop="guestCount" width="80" />
        <el-table-column label="折扣" width="110">
          <template #default="{ row }">{{ fmtMoney(row.discountAmount, row.currency) }}</template>
        </el-table-column>
        <el-table-column label="会员营收" width="110">
          <template #default="{ row }">{{ fmtMoney(row.memberRevenue, row.currency) }}</template>
        </el-table-column>
        <el-table-column label="钟数" prop="clockCount" width="70" />
        <el-table-column label="提成" width="110">
          <template #default="{ row }">{{ fmtMoney(row.commissionAmount, row.currency) }}</template>
        </el-table-column>
        <el-table-column label="利用率" width="90">
          <template #default="{ row }">{{ fmtBps(row.roomUtilizationBps) }}</template>
        </el-table-column>
        <el-table-column label="异常（高）" width="100">
          <template #default="{ row }"
            >{{ row.anomalyCount }}（{{ row.anomalyHighCount }}）</template
          >
        </el-table-column>
        <el-table-column label="授权被拒" prop="authDeniedCount" width="90" />
      </el-table>
    </template>
    <el-empty v-else description="选择区间后查询" />
  </ContentWrap>
</template>

<script lang="ts" setup>
import { ref } from 'vue'
import * as AuditApi from '@/api/moozu/audit'
import type { BrandSummaryVO } from '@/api/moozu/audit'
import { fmtMoney } from '@/views/moozu/common'
import { fmtBps, todayStr } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'ReportBrand' })

const range = ref<[string, string]>([todayStr(-6), todayStr()])
const storeIds = ref<string[]>([])
const data = ref<BrandSummaryVO>()

const load = async () => {
  data.value = await AuditApi.getBrandSummary(range.value[0], range.value[1], storeIds.value)
}
const { moozuStore } = useStorePage(load)
</script>
