<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <el-empty
      v-else-if="noProfile"
      description="当前登录账号没有技师档案（请在「技师档案」里关联后台用户），或没有本店技师端权限"
    />
    <template v-else>
      <!-- 我的状态 + 排队 -->
      <el-card shadow="never" class="mb-12px">
        <template #header>
          <div class="flex items-center gap-8px">
            <span class="font-bold">我的状态</span>
            <span v-if="my" class="text-13px text-gray-500">工号 {{ my.techNo }}</span>
            <el-button class="ml-auto" size="small" :loading="loading" @click="load">刷新</el-button>
          </div>
        </template>
        <div v-if="my" class="flex flex-wrap items-center gap-16px" data-testid="tech-my">
          <el-tag :type="WORK_STATUS[my.workStatus]?.type || 'info'" size="large">
            {{ WORK_STATUS[my.workStatus]?.label || my.workStatus }}
          </el-tag>
          <span v-if="my.workStatus === 'IDLE'" data-testid="tech-queue">
            排队第 <b class="text-18px">{{ my.queuePosition ?? '-' }}</b> 位，共 {{ my.idleCount }} 人空闲排队
          </span>
          <span v-else class="text-13px text-gray-500">当前空闲排队 {{ my.idleCount }} 人</span>
          <div class="ml-auto flex gap-8px">
            <el-button
              v-if="my.workStatus === 'OFF' || my.workStatus === 'RESTING'"
              type="success"
              :loading="busy"
              data-testid="tech-checkin"
              @click="setStatus('IDLE')"
              >{{ my.workStatus === 'OFF' ? '上班签到' : '休息回来' }}</el-button
            >
            <el-button v-if="my.workStatus === 'IDLE'" type="warning" :loading="busy" @click="setStatus('RESTING')"
              >休息</el-button
            >
            <el-button
              v-if="my.workStatus === 'IDLE' || my.workStatus === 'RESTING'"
              :loading="busy"
              @click="setStatus('OFF')"
              >下班</el-button
            >
          </div>
        </div>
      </el-card>

      <!-- 我的钟 -->
      <el-card shadow="never" class="mb-12px">
        <template #header><span class="font-bold">我的钟</span></template>
        <el-empty v-if="!clock" :image-size="60" description="当前没有钟" />
        <template v-else>
          <el-descriptions :column="3" border size="small" data-testid="tech-clock">
            <el-descriptions-item label="包房">{{ clock.roomNo || '-' }} {{ clock.roomName || '' }}</el-descriptions-item>
            <el-descriptions-item label="项目">{{ clock.itemName }}</el-descriptions-item>
            <el-descriptions-item label="状态">{{ ORDER_STATUS[clock.status] || clock.status }}</el-descriptions-item>
            <el-descriptions-item label="类型">{{ DISPATCH_TYPES[clock.dispatchType] || clock.dispatchType }}</el-descriptions-item>
            <el-descriptions-item label="派钟时间">{{ fmtTime(clock.dispatchedAtUtc) }}</el-descriptions-item>
            <el-descriptions-item label="上钟时间">{{ fmtTime(clock.startedAtUtc) }}</el-descriptions-item>
            <el-descriptions-item label="已加钟">{{ clock.extensionUnits }}</el-descriptions-item>
            <el-descriptions-item label="预计下钟">{{ fmtTime(clock.plannedEndAtUtc) }}</el-descriptions-item>
            <el-descriptions-item label="剩余">
              <span :class="(remaining ?? 1) < 0 ? 'text-red-500 font-bold' : ''">{{ fmtSeconds(remaining) }}</span>
              <el-tag v-if="clock.pendingExtension" type="warning" size="small" class="ml-4px">加钟待顾客确认</el-tag>
            </el-descriptions-item>
          </el-descriptions>
          <div class="mt-12px flex gap-8px">
            <el-button
              v-if="clock.status === 'DISPATCHED'"
              type="primary"
              :loading="busy"
              data-testid="tech-start"
              @click="reportStart"
              >报钟开始（上钟）</el-button
            >
            <el-button
              v-if="clock.status === 'IN_SERVICE'"
              :disabled="clock.pendingExtension"
              @click="openExtension"
              >发起加钟</el-button
            >
            <el-button
              v-if="clock.status === 'IN_SERVICE'"
              type="danger"
              :loading="busy"
              data-testid="tech-finish"
              @click="reportFinish"
              >报钟结束（下钟）</el-button
            >
          </div>
        </template>
      </el-card>

      <!-- 业绩 -->
      <el-card shadow="never">
        <template #header><span class="font-bold">我的业绩（本门店，按营业日）</span></template>
        <el-table v-if="perf" :data="perfRows" size="small" data-testid="tech-performance">
          <el-table-column label="期间" prop="label" width="90" />
          <el-table-column label="日期" min-width="180">
            <template #default="{ row }">{{ fmtDate(row.p.from) }} ~ {{ fmtDate(row.p.to) }}</template>
          </el-table-column>
          <el-table-column label="钟数" width="80">
            <template #default="{ row }">{{ row.p.clocks }}</template>
          </el-table-column>
          <el-table-column label="点钟" width="80">
            <template #default="{ row }">{{ row.p.requestedClocks }}</template>
          </el-table-column>
          <el-table-column label="项目金额" width="120">
            <template #default="{ row }">{{ fmtMoney(row.p.itemAmount, row.p.currency || 'CNY') }}</template>
          </el-table-column>
          <el-table-column label="提成" width="120">
            <template #default="{ row }">{{ fmtMoney(row.p.commission, row.p.currency || 'CNY') }}</template>
          </el-table-column>
        </el-table>
      </el-card>
    </template>
  </ContentWrap>

  <el-dialog v-model="extVisible" title="发起加钟" width="460px">
    <template v-if="!extResult">
      <el-form label-width="80px">
        <el-form-item label="加钟数"><el-input-number v-model="extUnits" :min="1" :max="10" /></el-form-item>
      </el-form>
      <div class="text-12px text-gray-500">顾客确认后才计费；超时未确认自动作废</div>
    </template>
    <el-result
      v-else
      :icon="extResult.applied ? 'success' : 'info'"
      :title="extResult.applied ? '已生效（品牌关闭了顾客确认）' : '等待顾客确认'"
    >
      <template #sub-title>
        <div v-if="extResult.token" class="text-12px break-all">一次性确认令牌：{{ extResult.token }}</div>
        <div class="text-12px">顾客在包房小程序「确认加钟」，或扫技师端出示的确认码</div>
      </template>
    </el-result>
    <template #footer>
      <el-button @click="extVisible = false">关闭</el-button>
      <el-button v-if="!extResult" type="primary" :loading="busy" @click="doExtension">发起</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import * as ClockApi from '@/api/moozu/clock'
import { DISPATCH_TYPES, ORDER_STATUS, WORK_STATUS } from '@/api/moozu/clock'
import type { TechMyStatusVO, TechPerformanceVO } from '@/api/moozu/clock'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { IdempotentAction, fmtDate, fmtMoney, fmtSeconds, fmtTime, runSafe } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'ClockTech' })

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const loading = ref(false)
const busy = ref(false)
const noProfile = ref(false)
const my = ref<TechMyStatusVO>()
const perf = ref<{ today: TechPerformanceVO; month: TechPerformanceVO }>()
const clock = computed(() => my.value?.currentClock || null)
const perfRows = computed(() =>
  perf.value
    ? [
        { label: '今日', p: perf.value.today },
        { label: '本月', p: perf.value.month }
      ]
    : []
)
const actions = new IdempotentAction()

// 剩余时间按接口返回的秒数在本地倒数（每 30 秒重新拉一次状态校准）
const remaining = ref<number | null>(null)
const syncRemaining = () => {
  remaining.value = clock.value?.remainingSeconds ?? null
}

const load = async () => {
  if (!storeId.value) return
  loading.value = true
  try {
    my.value = await ClockApi.getTechMy()
    noProfile.value = false
    syncRemaining()
    perf.value = await ClockApi.getTechPerformance().catch(() => undefined)
  } catch {
    // 没有技师档案 / 没有权限：后端已提示
    noProfile.value = true
    my.value = undefined
  } finally {
    loading.value = false
  }
}

const setStatus = async (workStatus: string) => {
  busy.value = true
  const ok = await runSafe(() => ClockApi.setTechWorkStatus(workStatus), '已更新')
  busy.value = false
  if (ok !== undefined) await load()
}

const reportStart = async () => {
  if (!clock.value) return
  busy.value = true
  const ok = await runSafe(() => ClockApi.techReportStart(clock.value!.orderId), '已上钟')
  busy.value = false
  if (ok) await load()
}

const reportFinish = async () => {
  if (!clock.value) return
  try {
    await ElMessageBox.confirm('确认下钟？下钟后写入包房账单并计提成。', '报钟结束', { type: 'warning' })
  } catch {
    return
  }
  busy.value = true
  const ok = await runSafe(() => ClockApi.techReportFinish(clock.value!.orderId), '已下钟')
  busy.value = false
  if (ok) await load()
}

const extVisible = ref(false)
const extUnits = ref(1)
const extResult = ref<{ token?: string; applied: boolean }>()
const openExtension = () => {
  extUnits.value = 1
  extResult.value = undefined
  actions.reset('ext')
  extVisible.value = true
}
const doExtension = async () => {
  if (!clock.value) return
  const orderId = clock.value.orderId
  busy.value = true
  const r = await runSafe(() =>
    actions.run('ext', (k) => ClockApi.techRequestExtension({ orderId, units: extUnits.value, idempotencyKey: k }))
  )
  busy.value = false
  if (!r) return
  extResult.value = r
  await load()
}

let tick: ReturnType<typeof setInterval> | undefined
let n = 0
onMounted(() => {
  load()
  tick = setInterval(() => {
    if (remaining.value !== null) remaining.value -= 1
    if (++n % 30 === 0 && !busy.value) load()
  }, 1000)
})
onUnmounted(() => tick && clearInterval(tick))
watch(storeId, load)
</script>
