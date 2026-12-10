<template>
  <ContentWrap>
    <div class="font-bold mb-8px">名下品牌</div>
    <el-table
      :data="brands"
      size="small"
      data-testid="agent-portal-brands"
      empty-text="当前账号没有绑定代理商或名下没有品牌"
    >
      <el-table-column label="品牌" prop="brandName" min-width="140" />
      <el-table-column label="订阅状态" width="100">
        <template #default="{ row }">{{ statusLabel(row.subscriptionStatus) }}</template>
      </el-table-column>
      <el-table-column label="付费至" width="170">
        <template #default="{ row }">{{ fmtTime(row.paidUntilUtc) }}</template>
      </el-table-column>
      <el-table-column label="门店" prop="storeCount" width="70" />
      <el-table-column label="包房" prop="roomCount" width="70" />
      <el-table-column label="在线门店" prop="onlineStoreCount" width="90" />
      <el-table-column label="今日营业额" min-width="140">
        <template #default="{ row }">
          <span v-for="(v, c) in row.todayRevenue || {}" :key="c" class="mr-8px">{{
            fmtMoney(v, String(c))
          }}</span>
        </template>
      </el-table-column>
    </el-table>
    <div class="font-bold mt-16px mb-8px">我的分成</div>
    <el-table :data="commissions" size="small">
      <el-table-column label="品牌" prop="brandTenantId" width="110" />
      <el-table-column label="平台账单" prop="billId" min-width="170" />
      <el-table-column label="账单金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.billAmount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="比例" width="80">
        <template #default="{ row }">{{ fmtBps(row.commissionBps) }}</template>
      </el-table-column>
      <el-table-column label="分成" width="110">
        <template #default="{ row }">{{ fmtMoney(row.commissionAmount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">{{ statusLabel(row.status) }}</template>
      </el-table-column>
    </el-table>
    <el-text type="info" size="small" class="mt-8px"
      >为名下品牌开店请联系平台运营（接口 /platform/agent-portal/store-setup
      已就绪，界面待补）。</el-text
    >
  </ContentWrap>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue'
import * as PlatformApi from '@/api/moozu/platform'
import type { AgentCommissionVO } from '@/api/moozu/platform'
import { fmtMoney } from '@/views/moozu/common'
import { fmtBps, fmtTime, statusLabel } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformAgentPortal' })

const brands = ref<any[]>([])
const commissions = ref<AgentCommissionVO[]>([])

onMounted(async () => {
  // 非代理商账号调用会被后端拒绝（全局提示），这里各自容错
  brands.value = await PlatformApi.listAgentPortalBrands().catch(() => [])
  commissions.value = await PlatformApi.listAgentPortalCommissions().catch(() => [])
})
</script>
