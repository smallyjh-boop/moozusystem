<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <span class="text-16px font-bold">平台看板</span>
      <el-button size="small" @click="load">刷新</el-button>
    </div>
    <template v-if="data">
      <el-descriptions :column="4" border data-testid="platform-dashboard">
        <el-descriptions-item label="品牌数">
          <b data-testid="dash-brands">{{ data.brandCount }}</b>
        </el-descriptions-item>
        <el-descriptions-item label="已订阅品牌">{{
          data.subscribedBrandCount
        }}</el-descriptions-item>
        <el-descriptions-item label="门店数">{{ data.storeCount }}</el-descriptions-item>
        <el-descriptions-item label="在线门店（90 秒内心跳）">{{
          data.onlineStoreCount
        }}</el-descriptions-item>
        <el-descriptions-item label="今日营业额">
          <span v-for="(v, c) in data.todayRevenue" :key="c" class="mr-12px">{{
            fmtMoney(v, String(c))
          }}</span>
          <span v-if="!Object.keys(data.todayRevenue).length">-</span>
        </el-descriptions-item>
        <el-descriptions-item label="订阅状态" :span="3">
          <el-tag
            v-for="(n, s) in data.subscriptionStatusCounts"
            :key="s"
            class="mr-4px"
            :type="statusType(String(s))"
          >
            {{ statusLabel(String(s)) }} {{ n }}
          </el-tag>
        </el-descriptions-item>
      </el-descriptions>
      <div class="font-bold mt-16px mb-8px">到期提醒</div>
      <el-table :data="data.expiring" size="small" empty-text="近期没有到期的品牌">
        <el-table-column label="品牌" prop="brandName" min-width="140" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">{{ statusLabel(row.status) }}</template>
        </el-table-column>
        <el-table-column label="付费至" width="170">
          <template #default="{ row }">{{ fmtTime(row.paidUntilUtc) }}</template>
        </el-table-column>
        <el-table-column label="宽限期结束" width="170">
          <template #default="{ row }">{{ fmtTime(row.graceEndUtc) }}</template>
        </el-table-column>
      </el-table>
    </template>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue'
import * as PlatformApi from '@/api/moozu/platform'
import type { PlatformDashboardVO } from '@/api/moozu/platform'
import { fmtMoney } from '@/views/moozu/common'
import { fmtTime, statusLabel, statusType } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformDashboard' })

const data = ref<PlatformDashboardVO>()
const load = async () => {
  data.value = await PlatformApi.getPlatformDashboard()
}
onMounted(load)
</script>
