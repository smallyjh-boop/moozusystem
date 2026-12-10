<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <el-tabs v-else v-model="tab">
      <el-tab-pane label="提成存档（按营业日）" name="daily">
        <div class="flex items-center gap-8px mb-12px">
          <el-date-picker v-model="date" type="date" value-format="YYYY-MM-DD" :clearable="false" style="width: 150px" />
          <el-button @click="loadDaily">查询</el-button>
          <span class="ml-auto text-13px">合计提成 <b>{{ fmtMoney(total) }}</b>，{{ list.length }} 个钟</span>
        </div>
        <el-table v-loading="loading" :data="list" data-testid="commission-table">
          <el-table-column label="技师" width="120">
            <template #default="{ row }">{{ techLabel(row.technicianId) }}</template>
          </el-table-column>
          <el-table-column label="等级" prop="technicianLevel" width="90" />
          <el-table-column label="点钟" width="70">
            <template #default="{ row }">{{ row.requested ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column label="项目金额" width="110">
            <template #default="{ row }">{{ fmtMoney(row.itemAmount, row.currency) }}</template>
          </el-table-column>
          <el-table-column label="提成" width="110">
            <template #default="{ row }">{{ fmtMoney(row.commissionAmount, row.currency) }}</template>
          </el-table-column>
          <el-table-column label="规则" width="160">
            <template #default="{ row }">{{ row.ruleId ? row.ruleId + ' v' + row.ruleVersion : '-' }}</template>
          </el-table-column>
          <el-table-column label="计价过程" prop="detail" min-width="200" show-overflow-tooltip />
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="技师业绩" name="perf">
        <div class="flex items-center gap-8px mb-12px">
          <el-select v-model="techId" placeholder="选择技师" style="width: 180px">
            <el-option v-for="t in techs" :key="t.technician.id" :label="`${t.technician.techNo} ${t.technician.name}`" :value="String(t.technician.id)" />
          </el-select>
          <el-date-picker v-model="range" type="daterange" value-format="YYYY-MM-DD" :clearable="false" />
          <el-button :disabled="!techId" @click="loadPerf">查询</el-button>
        </div>
        <el-descriptions v-if="perf" :column="3" border>
          <el-descriptions-item label="钟数">{{ perf.clocks }}</el-descriptions-item>
          <el-descriptions-item label="点钟">{{ perf.requestedClocks }}</el-descriptions-item>
          <el-descriptions-item label="项目金额">{{ fmtMoney(perf.itemAmount, perf.currency || 'CNY') }}</el-descriptions-item>
          <el-descriptions-item label="提成">{{ fmtMoney(perf.commission, perf.currency || 'CNY') }}</el-descriptions-item>
        </el-descriptions>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref } from 'vue'
import * as ClockApi from '@/api/moozu/clock'
import type { TechnicianView } from '@/api/moozu/clock'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { fmtMoney, runSafe, sameId, storeBusinessDate, todayStr } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'ClockCommission' })

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const tab = ref('daily')
const date = ref(storeBusinessDate(moozuStore.currentStore as any))
const loading = ref(false)
const list = ref<any[]>([])
const techs = ref<TechnicianView[]>([])
const techId = ref<string>()
const range = ref<[string, string]>([todayStr().slice(0, 8) + '01', todayStr()])
const perf = ref<any>()
const total = computed(() => list.value.reduce((s, c) => s + (c.commissionAmount || 0), 0))
const techLabel = (id: any) => {
  const t = techs.value.find((x) => sameId(x.technician.id, id))
  return t ? `${t.technician.techNo} ${t.technician.name}` : id
}

const loadDaily = async () => {
  if (!storeId.value) return
  loading.value = true
  try {
    list.value = await ClockApi.getCommissionList(date.value)
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}
const loadPerf = async () => {
  perf.value = await runSafe(() =>
    ClockApi.getPerformance({ technicianId: techId.value!, from: range.value[0], to: range.value[1] })
  )
}

onMounted(async () => {
  try {
    techs.value = await ClockApi.getTechnicianList()
  } catch {
    techs.value = []
  }
  await loadDaily()
})
</script>
