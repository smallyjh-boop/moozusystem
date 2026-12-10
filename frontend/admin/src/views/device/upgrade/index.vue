<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <span class="font-bold">升级批次（品牌级）</span>
      <el-button size="small" @click="load">刷新</el-button>
      <span class="text-12px text-gray-400"
        >灰度按设备编号稳定抽样；门店当地 18:00–04:00 晚高峰不派发</span
      >
      <el-button type="primary" size="small" class="ml-auto" @click="openCreate"
        >新建批次</el-button
      >
    </div>
    <el-table :data="batches" size="small" data-testid="upgrade-table">
      <el-table-column label="设备类型" width="100">
        <template #default="{ row }">{{ DEVICE_TYPES[row.deviceType] || row.deviceType }}</template>
      </el-table-column>
      <el-table-column label="目标版本" prop="targetVersion" width="110" />
      <el-table-column label="灰度" width="80">
        <template #default="{ row }">{{ row.grayPercent }}%</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">{{ row.status === 'ACTIVE' ? '进行中' : '暂停' }}</template>
      </el-table-column>
      <el-table-column label="安装包" prop="packageUrl" min-width="200" show-overflow-tooltip />
      <el-table-column label="备注" prop="note" min-width="120" />
      <el-table-column label="操作" width="260" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :disabled="!storeId || row.status !== 'ACTIVE'"
            @click="doDispatch(row)"
            >派发到本店</el-button
          >
          <el-button link @click="doGray(row)">调灰度</el-button>
          <el-button link @click="toggle(row)">{{
            row.status === 'ACTIVE' ? '暂停' : '恢复'
          }}</el-button>
          <el-button link :disabled="!storeId" @click="viewTasks(row)">本店任务</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div v-if="online.length" class="mt-16px">
      <div class="font-bold mb-8px">各门店在线</div>
      <el-table :data="online" size="small">
        <el-table-column label="门店" min-width="140">
          <template #default="{ row }">{{ storeName(row.storeId) }}</template>
        </el-table-column>
        <el-table-column label="总数" prop="total" width="80" />
        <el-table-column label="在线" prop="online" width="80" />
        <el-table-column label="离线" prop="offline" width="80" />
        <el-table-column label="吊销" prop="revoked" width="80" />
        <el-table-column label="待同步" prop="outOfSync" width="80" />
      </el-table>
    </div>
  </ContentWrap>

  <el-dialog v-model="form.visible" title="新建升级批次" width="480px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="设备类型">
        <el-select v-model="form.deviceType">
          <el-option v-for="(v, k) in DEVICE_TYPES" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="目标版本"><el-input v-model="form.targetVersion" /></el-form-item>
      <el-form-item label="安装包地址"><el-input v-model="form.packageUrl" /></el-form-item>
      <el-form-item label="SHA-256"><el-input v-model="form.packageSha256" /></el-form-item>
      <el-form-item label="灰度 %"
        ><el-input-number v-model="form.grayPercent" :min="1" :max="100"
      /></el-form-item>
      <el-form-item label="备注"><el-input v-model="form.note" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="form.visible = false">取消</el-button>
      <el-button type="primary" @click="doCreate">创建</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="tasksVisible" title="本店升级任务" width="640px">
    <el-table :data="tasks" size="small">
      <el-table-column label="设备" prop="deviceId" />
      <el-table-column label="原版本" prop="fromVersion" />
      <el-table-column label="目标" prop="targetVersion" />
      <el-table-column label="状态">
        <template #default="{ row }">{{ statusLabel(row.status) }}</template>
      </el-table-column>
      <el-table-column label="派发">
        <template #default="{ row }">{{ fmtTime(row.dispatchedAtUtc) }}</template>
      </el-table-column>
    </el-table>
  </el-dialog>
</template>

<script lang="ts" setup>
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as DeviceApi from '@/api/moozu/device'
import type { StoreOnlineSummaryVO, UpgradeBatchVO } from '@/api/moozu/device'
import { fmtTime, statusLabel } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuDeviceUpgrade' })

const DEVICE_TYPES: Record<string, string> = {
  GATEWAY: '门店网关',
  RELAY: '继电器',
  PLAYER_BOX: '播放盒',
  PRINTER: '打印机'
}

const batches = ref<UpgradeBatchVO[]>([])
const online = ref<StoreOnlineSummaryVO[]>([])
const tasks = ref<any[]>([])
const tasksVisible = ref(false)
const form = reactive({
  visible: false,
  deviceType: 'GATEWAY',
  targetVersion: '',
  packageUrl: '',
  packageSha256: '',
  grayPercent: 10,
  note: ''
})

const load = async () => {
  const [b, o] = await Promise.all([
    DeviceApi.listUpgradeBatches(),
    DeviceApi.getOnlineSummaryAllStores()
  ])
  batches.value = b
  online.value = o
}
const { storeId, moozuStore } = useStorePage(() => undefined)
load()
const storeName = (id: string) =>
  moozuStore.stores.find((s) => String(s.id) === String(id))?.name || id

const openCreate = () =>
  Object.assign(form, {
    visible: true,
    deviceType: 'GATEWAY',
    targetVersion: '',
    packageUrl: '',
    packageSha256: '',
    grayPercent: 10,
    note: ''
  })

const doCreate = async () => {
  if (!form.targetVersion || !form.packageUrl || !/^[0-9a-fA-F]{64}$/.test(form.packageSha256)) {
    return ElMessage.error('请填写目标版本、安装包地址和 64 位 SHA-256')
  }
  await DeviceApi.createUpgradeBatch({ ...form, note: form.note || undefined })
  form.visible = false
  ElMessage.success('已创建')
  await load()
}

const doDispatch = async (row: UpgradeBatchVO) => {
  const r = await DeviceApi.dispatchUpgrade(row.id)
  ElMessage.success(
    `当地 ${r.storeLocalTime}：候选 ${r.candidates}，抽中 ${r.selected}，派发 ${r.dispatched}，已是目标版本 ${r.alreadyAtTarget}`
  )
}

const doGray = async (row: UpgradeBatchVO) => {
  const { value } = await ElMessageBox.prompt('灰度百分比（1–100）', '调整灰度', {
    inputValue: String(row.grayPercent),
    inputPattern: /^(100|[1-9]\d?)$/,
    inputErrorMessage: '1–100'
  })
  await DeviceApi.updateUpgradeBatch(row.id, Number(value))
  await load()
}

const toggle = async (row: UpgradeBatchVO) => {
  await DeviceApi.updateUpgradeBatch(
    row.id,
    undefined,
    row.status === 'ACTIVE' ? 'PAUSED' : 'ACTIVE'
  )
  await load()
}

const viewTasks = async (row: UpgradeBatchVO) => {
  tasks.value = await DeviceApi.listUpgradeTasks(row.id)
  tasksVisible.value = true
}
</script>
