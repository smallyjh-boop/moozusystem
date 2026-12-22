<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <el-form inline @submit.prevent>
        <el-form-item label="营业日">
          <el-date-picker
            v-model="date"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            style="width: 150px"
            @change="load"
          />
        </el-form-item>
        <el-form-item label="类型">
          <el-select
            v-model="type"
            clearable
            placeholder="全部"
            style="width: 160px"
            @change="load"
          >
            <el-option v-for="(v, k) in TYPES" :key="k" :value="k" :label="v" />
          </el-select>
        </el-form-item>
        <el-form-item label="处理状态">
          <el-select
            v-model="status"
            clearable
            placeholder="全部"
            style="width: 120px"
            @change="load"
          >
            <el-option v-for="(v, k) in STATUSES" :key="k" :value="k" :label="v" />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-button @click="load">查询</el-button>
          <el-button type="warning" :loading="running" data-testid="anomaly-run" @click="doRun"
            >重新核对</el-button
          >
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        class="mb-8px"
        title="账实核对：开台时长 vs 继电器通电时长、通电但没开台、钟单下钟但没入账、有点歌但没开台。重新核对只刷新证据，不改已处理状态。"
      />
      <el-table :data="list" size="small" data-testid="anomaly-table">
        <el-table-column label="级别" width="70">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.level === 'HIGH' ? 'danger' : row.level === 'MEDIUM' ? 'warning' : 'info'"
            >
              {{ LEVELS[row.level] || row.level }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="130">
          <template #default="{ row }">{{ TYPES[row.anomalyType] || row.anomalyType }}</template>
        </el-table-column>
        <el-table-column label="说明" prop="title" min-width="200" />
        <el-table-column label="时长 / 金额" width="120">
          <template #default="{ row }">
            <span v-if="row.minutes">{{ row.minutes }} 分钟</span>
            <span v-if="row.amount"> {{ fmtMoney(row.amount) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="证据" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.evidence }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'OPEN' ? 'danger' : 'success'">{{
              STATUSES[row.status] || row.status
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处理说明" prop="handleNote" min-width="120" show-overflow-tooltip />
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" @click="openHandle(row)">处理</el-button>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </ContentWrap>

  <el-dialog v-model="handle.visible" title="处理异常" width="420px">
    <el-form label-width="70px" @submit.prevent>
      <el-form-item label="结论">
        <el-radio-group v-model="handle.status">
          <el-radio value="CONFIRMED">确认飞单</el-radio>
          <el-radio value="DISMISSED">误报忽略</el-radio>
          <el-radio value="RESOLVED">已追回</el-radio>
          <el-radio value="OPEN">重新打开</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="说明"
        ><el-input v-model="handle.note" type="textarea" :rows="2"
      /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="handle.visible = false">取消</el-button>
      <el-button type="primary" @click="doHandle">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as AuditApi from '@/api/moozu/audit'
import type { AnomalyVO } from '@/api/moozu/audit'
import { fmtMoney } from '@/views/moozu/common'
import { useStoreDay } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'AuditAnomaly' })

const TYPES: Record<string, string> = {
  SESSION_POWER_MISMATCH: '开台与通电不符',
  POWER_NO_SESSION: '通电无开台',
  CLOCK_NOT_BILLED: '钟单未入账',
  SONG_NO_SESSION: '点歌无开台',
  OFFLINE_MISMATCH: '断网收银金额不符',
  OFFLINE_REJECTED: '断网操作未补录'
}
const LEVELS: Record<string, string> = { HIGH: '高', MEDIUM: '中', LOW: '低' }
const STATUSES: Record<string, string> = {
  OPEN: '待处理',
  CONFIRMED: '已确认',
  DISMISSED: '已忽略',
  RESOLVED: '已解决'
}

const date = useStoreDay()
const type = ref('')
const status = ref('')
const list = ref<AnomalyVO[]>([])
const running = ref(false)
const handle = reactive({ visible: false, id: '', status: 'CONFIRMED', note: '' })

const load = async () => {
  list.value = await AuditApi.listAnomalies(date.value, type.value, status.value)
}
const { storeId } = useStorePage(load)

const doRun = async () => {
  running.value = true
  try {
    const r = await AuditApi.runAnomalyDetection(date.value)
    ElMessage.success(
      `核对完成：会话 ${r.sessionsChecked}、通电区间 ${r.powerIntervalsChecked}、钟单 ${r.clockOrdersChecked}，异常 ${r.anomalies.length}`
    )
    await load()
  } finally {
    running.value = false
  }
}

const openHandle = (row: AnomalyVO) =>
  Object.assign(handle, {
    visible: true,
    id: row.id,
    status: row.status === 'OPEN' ? 'CONFIRMED' : row.status,
    note: row.handleNote || ''
  })

const doHandle = async () => {
  await AuditApi.handleAnomaly({
    id: handle.id,
    status: handle.status,
    note: handle.note || undefined
  })
  handle.visible = false
  ElMessage.success('已保存')
  await load()
}
</script>
