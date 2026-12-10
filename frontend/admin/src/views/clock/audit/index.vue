<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <div class="flex flex-wrap items-center gap-8px mb-12px">
        <span class="font-bold">钟房审计</span>
        <span class="text-12px text-gray-500">加钟发起 / 确认 / 作废、退钟、超时未确认、提前下钟（防飞单）</span>
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          class="ml-auto"
          style="width: 150px"
          data-testid="audit-date"
        />
        <el-select v-model="eventType" clearable placeholder="全部事件" style="width: 140px">
          <el-option v-for="(l, v) in CLOCK_AUDIT_EVENTS" :key="v" :label="l" :value="v" />
        </el-select>
        <el-button @click="load">查询</el-button>
      </div>
      <div class="flex gap-8px mb-12px">
        <el-tag v-for="(n, k) in counts" :key="k" :type="RISKY.includes(String(k)) ? 'danger' : 'info'">
          {{ CLOCK_AUDIT_EVENTS[k] || k }} {{ n }}
        </el-tag>
      </div>
      <el-table v-loading="loading" :data="shown" data-testid="clock-audit-table">
        <el-table-column label="时间" width="150">
          <template #default="{ row }">{{ fmtTime(row.occurredAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="事件" width="130">
          <template #default="{ row }">
            <el-tag size="small" :type="RISKY.includes(row.eventType) ? 'danger' : 'info'">
              {{ CLOCK_AUDIT_EVENTS[row.eventType] || row.eventType }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="技师" width="120">
          <template #default="{ row }">{{ techLabel(row.technicianId) }}</template>
        </el-table-column>
        <el-table-column label="钟单" prop="orderId" width="190" />
        <el-table-column label="操作人" width="120">
          <template #default="{ row }">{{ userName(row.operatorUserId) }}</template>
        </el-table-column>
        <el-table-column label="说明" prop="detail" min-width="200" />
      </el-table>
    </template>
  </ContentWrap>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref } from 'vue'
import * as ClockApi from '@/api/moozu/clock'
import { CLOCK_AUDIT_EVENTS } from '@/api/moozu/clock'
import type { TechnicianView } from '@/api/moozu/clock'
import * as UserApi from '@/api/system/user'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { fmtTime, sameId, storeBusinessDate } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'ClockAudit' })

/** 需要店长关注的事件 */
const RISKY = ['ORDER_CANCELLED_OVERRIDE', 'OVERTIME_UNCONFIRMED', 'EARLY_FINISH', 'EXTENSION_EXPIRED']

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const date = ref(storeBusinessDate(moozuStore.currentStore as any))
const eventType = ref<string>()
const loading = ref(false)
const list = ref<any[]>([])
const techs = ref<TechnicianView[]>([])
const users = ref<any[]>([])
const shown = computed(() => list.value.filter((a) => !eventType.value || a.eventType === eventType.value))
const counts = computed(() => {
  const c: Record<string, number> = {}
  for (const a of list.value) c[a.eventType] = (c[a.eventType] || 0) + 1
  return c
})
const techLabel = (id: any) => {
  const t = techs.value.find((x) => sameId(x.technician.id, id))
  return t ? `${t.technician.techNo} ${t.technician.name}` : id ?? '-'
}
const userName = (id: any) => (id ? users.value.find((u) => sameId(u.id, id))?.nickname || id : '顾客 / 系统')

const load = async () => {
  if (!storeId.value) return
  loading.value = true
  try {
    list.value = await ClockApi.getClockAuditList(date.value)
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  try {
    ;[techs.value, users.value] = await Promise.all([ClockApi.getTechnicianList(), UserApi.getSimpleUserList()])
  } catch {
    // 只影响名字显示
  }
  await load()
})
</script>
