<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <span class="font-bold">效果统计</span>
      <el-select v-model="campaignId" placeholder="选择活动" style="width: 240px" data-testid="stats-campaign">
        <el-option v-for="c in campaigns" :key="c.id" :label="`${c.name}（${CAMPAIGN_TYPES[c.campaignType] || c.campaignType}）`" :value="String(c.id)" />
      </el-select>
      <el-button :disabled="!campaignId" @click="load">刷新</el-button>
      <span class="text-12px text-gray-500">到店归因：触达后在归因窗口内到店结账计入</span>
    </div>
    <el-empty v-if="!stats" description="选择一个活动" />
    <template v-else>
      <div class="moozu-kpis" data-testid="stats-kpis">
        <div v-for="k in kpis" :key="k.label" class="moozu-kpi">
          <div class="text-12px text-gray-500">{{ k.label }}</div>
          <div class="text-20px font-bold">{{ k.value }}</div>
        </div>
      </div>
      <el-descriptions :column="4" border size="small" class="mt-12px">
        <el-descriptions-item label="触达记录">{{ stats.touches }}</el-descriptions-item>
        <el-descriptions-item label="失败">{{ stats.failed }}</el-descriptions-item>
        <el-descriptions-item label="频控跳过">{{ stats.skippedFreq }}</el-descriptions-item>
        <el-descriptions-item label="退订跳过">{{ stats.skippedUnsub }}</el-descriptions-item>
        <el-descriptions-item label="无联系方式">{{ stats.skippedNoContact }}</el-descriptions-item>
        <el-descriptions-item label="仅发券">{{ stats.couponOnly }}</el-descriptions-item>
        <el-descriptions-item label="券抵扣">{{ fmtMoney(stats.couponDiscount) }}</el-descriptions-item>
        <el-descriptions-item label="充值赠送">{{ fmtMoney(stats.rechargeBonus) }}</el-descriptions-item>
      </el-descriptions>
      <div class="font-bold mt-16px mb-8px">执行批次</div>
      <el-table :data="stats.runs || []" size="small">
        <el-table-column label="批次" prop="runKey" width="120" />
        <el-table-column label="状态" prop="status" width="90" />
        <el-table-column label="目标" prop="targeted" width="70" />
        <el-table-column label="发送" prop="sent" width="70" />
        <el-table-column label="跳过" prop="skipped" width="70" />
        <el-table-column label="失败" prop="failed" width="70" />
        <el-table-column label="发券" prop="couponsIssued" width="70" />
        <el-table-column label="开始" width="150"><template #default="{ row }">{{ fmtTime(row.startedAtUtc) }}</template></el-table-column>
        <el-table-column label="完成" width="150"><template #default="{ row }">{{ fmtTime(row.finishedAtUtc) }}</template></el-table-column>
      </el-table>
    </template>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import * as MktApi from '@/api/moozu/marketing'
import { CAMPAIGN_TYPES } from '@/api/moozu/marketing'
import type { CampaignStatsVO, CampaignVO } from '@/api/moozu/marketing'
import { fmtMoney, fmtTime, runSafe } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'MarketingStats' })

const route = useRoute()
const campaigns = ref<CampaignVO[]>([])
const campaignId = ref<string | undefined>(route.query.campaignId ? String(route.query.campaignId) : undefined)
const stats = ref<CampaignStatsVO>()
const kpis = computed(() => {
  const s = stats.value!
  const pct = (a: number, b: number) => (b ? Math.round((a / b) * 1000) / 10 + '%' : '-')
  return [
    { label: '已发送', value: s.sent },
    { label: '发券', value: s.couponsIssued },
    { label: '核销', value: `${s.couponsUsed}（${pct(s.couponsUsed, s.couponsIssued)}）` },
    { label: '带来到店', value: s.visits },
    { label: '带来消费', value: fmtMoney(s.revenue) },
    { label: '充值', value: `${s.recharges} 笔 ${fmtMoney(s.rechargePrincipal)}` }
  ]
})

const load = async () => {
  if (!campaignId.value) return
  stats.value = await runSafe(() => MktApi.getCampaignStats(campaignId.value!))
}
watch(campaignId, load)

onMounted(async () => {
  try {
    campaigns.value = await MktApi.getCampaignList()
  } catch {
    campaigns.value = []
  }
  if (!campaignId.value && campaigns.value.length) campaignId.value = String(campaigns.value[0].id)
  else await load()
})
</script>

<style scoped>
.moozu-kpis {
  display: grid;
  grid-template-columns: repeat(6, 1fr);
  gap: 10px;
}

.moozu-kpi {
  padding: 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}
</style>
