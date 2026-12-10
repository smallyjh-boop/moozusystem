<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <div class="flex items-center gap-8px mb-8px">
        <span class="font-bold">待处理呼叫</span>
        <el-button size="small" @click="loadActive">刷新</el-button>
        <span class="text-12px text-gray-400">每 5 秒自动刷新；超时未接单标红</span>
        <el-button size="small" class="ml-auto" @click="openCreate">代顾客呼叫</el-button>
      </div>
      <el-table
        :data="active"
        size="small"
        data-testid="call-active-table"
        :row-class-name="rowClass"
      >
        <el-table-column label="包房" width="90">
          <template #default="{ row }">{{ roomNo(row.roomId) }}</template>
        </el-table-column>
        <el-table-column label="类型" width="100">
          <template #default="{ row }">{{ CALL_TYPES[row.callType] || row.callType }}</template>
        </el-table-column>
        <el-table-column label="备注" prop="note" min-width="160" />
        <el-table-column label="来源" width="70">
          <template #default="{ row }">{{ row.channel === 'GUEST' ? '顾客' : '员工' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.timedOut ? 'danger' : statusType(row.status)">
              {{ statusLabel(row.status) }}{{ row.timedOut ? '·超时' : '' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="呼叫时间" width="160">
          <template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'PENDING'"
              link
              type="primary"
              data-testid="call-accept"
              @click="doAccept(row.id)"
            >
              接单
            </el-button>
            <el-button link type="success" data-testid="call-done" @click="doDone(row.id)"
              >完成</el-button
            >
          </template>
        </el-table-column>
      </el-table>

      <div class="flex items-center gap-8px mt-16px mb-8px">
        <span class="font-bold">呼叫记录</span>
        <el-date-picker
          v-model="date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          style="width: 150px"
          @change="loadHistory"
        />
      </div>
      <el-table :data="history" size="small">
        <el-table-column label="包房" width="90">
          <template #default="{ row }">{{ roomNo(row.roomId) }}</template>
        </el-table-column>
        <el-table-column label="类型" width="100">
          <template #default="{ row }">{{ CALL_TYPES[row.callType] || row.callType }}</template>
        </el-table-column>
        <el-table-column label="备注" prop="note" min-width="140" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }"
            >{{ statusLabel(row.status) }}{{ row.timedOut ? '·超时' : '' }}</template
          >
        </el-table-column>
        <el-table-column label="呼叫" width="150">
          <template #default="{ row }">{{ fmtTime(row.createdAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="接单" width="150">
          <template #default="{ row }">{{ fmtTime(row.acceptedAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="完成" width="150">
          <template #default="{ row }">{{ fmtTime(row.doneAtUtc) }}</template>
        </el-table-column>
      </el-table>
    </template>
  </ContentWrap>

  <el-dialog v-model="create.visible" title="代顾客呼叫" width="420px">
    <el-form label-width="70px" @submit.prevent>
      <el-form-item label="包房">
        <el-select v-model="create.sessionId">
          <el-option
            v-for="s in sessions"
            :key="s.sessionId"
            :value="String(s.sessionId)"
            :label="s.roomNo"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="类型">
        <el-select v-model="create.callType">
          <el-option v-for="(v, k) in CALL_TYPES" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="create.note" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="create.visible = false">取消</el-button>
      <el-button type="primary" :disabled="!create.sessionId" @click="doCreate">呼叫</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onUnmounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as Api from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import * as SvcApi from '@/api/moozu/service'
import type { SvcCallVO } from '@/api/moozu/service'
import { fmtTime, statusLabel, statusType, useStoreDay } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'SvcCall' })

const CALL_TYPES: Record<string, string> = {
  WAITER: '呼叫服务员',
  WATER: '加水',
  BILL: '买单',
  TECHNICIAN: '叫技师',
  OTHER: '其他'
}

const rooms = ref<RoomStatusVO[]>([])
const active = ref<SvcCallVO[]>([])
const history = ref<SvcCallVO[]>([])
const date = useStoreDay()
const create = reactive({ visible: false, sessionId: '', callType: 'WAITER', note: '' })

const sessions = computed(() =>
  rooms.value.filter((r) => r.sessionId && String(r.sessionId) === String(r.occupyingSessionId))
)
const roomNo = (id: string) =>
  rooms.value.find((r) => String(r.roomId) === String(id))?.roomNo || id
const rowClass = ({ row }: { row: SvcCallVO }) => (row.timedOut ? 'call-timeout' : '')

const loadActive = async () => {
  active.value = await SvcApi.listActiveCalls()
}
const loadHistory = async () => {
  history.value = await SvcApi.listCalls(date.value)
}
const { storeId } = useStorePage(async () => {
  rooms.value = (await Api.getRoomStatus()).rooms
  await Promise.all([loadActive(), loadHistory()])
})

const timer = setInterval(() => {
  if (storeId.value) loadActive().catch(() => undefined)
}, 5000)
onUnmounted(() => clearInterval(timer))

const doAccept = async (id: string) => {
  await SvcApi.acceptCall(id)
  ElMessage.success('已接单')
  await Promise.all([loadActive(), loadHistory()])
}
const doDone = async (id: string) => {
  await SvcApi.doneCall(id)
  ElMessage.success('已完成')
  await Promise.all([loadActive(), loadHistory()])
}
const openCreate = async () => {
  rooms.value = (await Api.getRoomStatus()).rooms
  Object.assign(create, { visible: true, sessionId: '', callType: 'WAITER', note: '' })
}
const doCreate = async () => {
  await SvcApi.createSvcCall({
    sessionId: create.sessionId,
    callType: create.callType,
    note: create.note || undefined
  })
  create.visible = false
  ElMessage.success('已呼叫')
  await loadActive()
}
</script>

<style scoped>
:deep(.call-timeout) {
  --el-table-tr-bg-color: var(--el-color-danger-light-9);
}
</style>
