<template>
  <ContentWrap>
    <div class="flex flex-wrap items-center gap-8px mb-12px">
      <span class="font-bold">积分</span>
      <MemberPicker v-model="memberId" data-testid="points-member" />
      <el-button :disabled="!memberId" @click="load">刷新</el-button>
      <el-button
        class="ml-auto"
        type="primary"
        :disabled="!memberId"
        v-hasPermi="['member:points:update']"
        data-testid="points-adjust-open"
        @click="openAdjust"
      >
        调整积分
      </el-button>
    </div>
    <el-empty v-if="!memberId" description="先选择会员" />
    <template v-else>
      <el-descriptions v-if="summary" :column="4" border size="small" class="mb-12px" data-testid="points-summary">
        <el-descriptions-item label="余额">{{ summary.balance }}</el-descriptions-item>
        <el-descriptions-item label="可用（未过期）">{{ summary.available }}</el-descriptions-item>
        <el-descriptions-item label="累计获得">{{ summary.totalEarned }}</el-descriptions-item>
        <el-descriptions-item label="累计使用">{{ summary.totalUsed }}</el-descriptions-item>
        <el-descriptions-item label="累计过期">{{ summary.totalExpired }}</el-descriptions-item>
        <el-descriptions-item label="最近到期">
          {{ summary.nextExpiringPoints ? summary.nextExpiringPoints + ' 分于 ' + fmtDate(summary.nextExpiringOn) : '-' }}
        </el-descriptions-item>
      </el-descriptions>
      <el-table v-loading="loading" :data="ledger" data-testid="points-ledger">
        <el-table-column label="时间" width="150"><template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template></el-table-column>
        <el-table-column label="类型" width="100">
          <template #default="{ row }">{{ POINTS_LEDGER_TYPES[row.entryType] || row.entryType }}</template>
        </el-table-column>
        <el-table-column label="变动" width="90">
          <template #default="{ row }">
            <span :class="row.pointsDelta >= 0 ? 'text-green-600' : 'text-red-500'">{{ row.pointsDelta > 0 ? '+' : '' }}{{ row.pointsDelta }}</span>
          </template>
        </el-table-column>
        <el-table-column label="变动后" prop="balanceAfter" width="90" />
        <el-table-column label="业务" width="140">
          <template #default="{ row }">{{ row.bizType || '-' }}</template>
        </el-table-column>
        <el-table-column label="门店" width="120">
          <template #default="{ row }">{{ storeName(row.occurredStoreId) }}</template>
        </el-table-column>
        <el-table-column label="规则" width="120">
          <template #default="{ row }">{{ row.ruleId ? row.ruleId + ' v' + row.ruleVersion : '-' }}</template>
        </el-table-column>
        <el-table-column label="说明" prop="detail" min-width="160" show-overflow-tooltip />
      </el-table>
    </template>
  </ContentWrap>

  <el-dialog v-model="adjustVisible" title="手工调整积分" width="420px">
    <el-form label-width="80px">
      <el-form-item label="调整">
        <el-input-number v-model="adjust.delta" :step="10" data-testid="points-delta" />
        <span class="ml-8px text-12px text-gray-500">正数补发、负数扣减</span>
      </el-form-item>
      <el-form-item label="原因" required>
        <el-input v-model="adjust.reason" maxlength="250" data-testid="points-reason" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="adjustVisible = false">取消</el-button>
      <el-button type="primary" :loading="busy" data-testid="points-adjust-confirm" @click="doAdjust">确认</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import * as MemberApi from '@/api/moozu/member'
import { POINTS_LEDGER_TYPES } from '@/api/moozu/member'
import type { PointsSummaryVO } from '@/api/moozu/member'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, IdempotentAction, fmtDate, fmtTime, runSafe, sameId } from '@/views/moozu/adminHelpers'
import MemberPicker from '../components/MemberPicker.vue'

defineOptions({ name: 'MemberPoints' })

const route = useRoute()
const moozuStore = useMoozuStore()
const storeName = (id: any) => (id ? moozuStore.stores.find((s) => sameId(s.id, id))?.name || id : '-')
const actions = new IdempotentAction()
const memberId = ref<string | undefined>(route.query.memberId ? String(route.query.memberId) : undefined)
const loading = ref(false)
const busy = ref(false)
const summary = ref<PointsSummaryVO>()
const ledger = ref<any[]>([])

const load = async () => {
  if (!memberId.value) return
  loading.value = true
  try {
    const [s, l] = await Promise.all([MemberApi.getPointsSummary(memberId.value), MemberApi.getPointsLedger(memberId.value)])
    summary.value = s
    ledger.value = l
  } catch {
    ledger.value = []
  } finally {
    loading.value = false
  }
}
watch(memberId, load)

const adjustVisible = ref(false)
const adjust = reactive({ delta: 0, reason: '' })
const openAdjust = () => {
  adjust.delta = 0
  adjust.reason = ''
  actions.reset('adjust')
  adjustVisible.value = true
}
watch(() => [adjust.delta, adjust.reason], () => actions.reset('adjust'))
const doAdjust = async () => {
  busy.value = true
  const r = await runSafe(async () => {
    if (!adjust.delta) throw new FormError('调整数量不能为 0')
    if (!adjust.reason.trim()) throw new FormError('请填写原因')
    return actions.run('adjust', (k) =>
      MemberApi.adjustPoints({ memberId: memberId.value!, delta: adjust.delta, reason: adjust.reason.trim(), idempotencyKey: k })
    )
  }, '已调整')
  busy.value = false
  if (r) {
    adjustVisible.value = false
    await load()
  }
}

onMounted(load)
</script>
