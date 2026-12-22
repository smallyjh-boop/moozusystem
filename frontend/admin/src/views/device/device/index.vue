<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <div class="flex flex-wrap items-center gap-8px mb-12px">
        <el-tag v-if="summary" type="info">共 {{ summary.total }}</el-tag>
        <el-tag v-if="summary" type="success">在线 {{ summary.online }}</el-tag>
        <el-tag v-if="summary" type="warning">离线 {{ summary.offline }}</el-tag>
        <el-tag v-if="summary" type="danger">已吊销 {{ summary.revoked }}</el-tag>
        <el-tag v-if="summary" :type="summary.outOfSync ? 'warning' : 'info'"
          >待同步 {{ summary.outOfSync }}</el-tag
        >
        <el-select
          v-model="typeFilter"
          clearable
          placeholder="全部类型"
          style="width: 130px"
          @change="load"
        >
          <el-option v-for="(v, k) in DEVICE_TYPES" :key="k" :value="k" :label="v" />
        </el-select>
        <el-button @click="load">刷新</el-button>
        <el-button @click="doReconcile">对账重发</el-button>
        <el-button
          type="primary"
          class="ml-auto"
          data-testid="device-register-open"
          @click="openRegister"
          >注册设备</el-button
        >
      </div>
      <el-table :data="devices" size="small" data-testid="device-table">
        <el-table-column label="编号" prop="deviceCode" min-width="130" />
        <el-table-column label="类型" width="90">
          <template #default="{ row }">{{
            DEVICE_TYPES[row.deviceType] || row.deviceType
          }}</template>
        </el-table-column>
        <el-table-column label="名称" prop="name" min-width="100" />
        <el-table-column label="绑定包房" width="90">
          <template #default="{ row }">{{ row.roomId ? roomNo(row.roomId) : '-' }}</template>
        </el-table-column>
        <el-table-column label="上级网关" width="120">
          <template #default="{ row }">{{
            row.parentDeviceId ? codeOf(row.parentDeviceId) : '-'
          }}</template>
        </el-table-column>
        <el-table-column label="在线" width="80">
          <template #default="{ row }">
            <el-tag v-if="row.status === 'REVOKED'" size="small" type="danger">已吊销</el-tag>
            <el-tag v-else size="small" :type="row.online ? 'success' : 'info'">{{
              row.online ? '在线' : '离线'
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最后心跳" width="160">
          <template #default="{ row }"
            >{{ fmtTime(row.lastSeenAtUtc) }}
            {{ row.lastSeenVia ? '· ' + row.lastSeenVia : '' }}</template
          >
        </el-table-column>
        <el-table-column label="固件" prop="firmwareVersion" width="90" />
        <el-table-column label="密钥版本" prop="secretVersion" width="80" />
        <el-table-column label="影子" width="110">
          <template #default="{ row }">
            <span v-if="row.desiredVersion"
              >v{{ row.desiredVersion }} {{ row.inSync ? '已同步' : '待同步' }}</span
            >
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status !== 'REVOKED'">
              <el-button link type="primary" @click="doRotate(row)">轮换密钥</el-button>
              <el-button link type="danger" @click="doRevoke(row)">吊销</el-button>
            </template>
            <span v-else class="text-12px text-gray-400">{{ row.revokeReason }}</span>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </ContentWrap>

  <el-dialog v-model="reg.visible" title="注册设备" width="460px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="设备编号" required>
        <el-input
          v-model="reg.deviceCode"
          placeholder="门店内唯一，如 relay-v101"
          data-testid="device-code"
        />
      </el-form-item>
      <el-form-item label="类型">
        <el-select v-model="reg.deviceType" data-testid="device-type">
          <el-option v-for="(v, k) in DEVICE_TYPES" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="名称">
        <el-input v-model="reg.name" />
      </el-form-item>
      <el-alert
        v-if="reg.deviceType === 'PLAYER_BOX'"
        type="info"
        :closable="false"
        class="mb-8px"
        title="点歌播放盒（playerbox 外壳）请到“点歌 → 播放盒”登记：那里会直接生成登记二维码供盒子扫码。这里注册的播放盒只用于设备通道（升级 / 在线）。"
      />
      <el-form-item label="绑定包房">
        <el-select v-model="reg.roomId" clearable filterable placeholder="继电器 / 播放盒需要">
          <el-option
            v-for="r in rooms"
            :key="r.roomId"
            :value="String(r.roomId)"
            :label="r.roomNo"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="上级网关">
        <el-select v-model="reg.parentDeviceCode" clearable placeholder="由网关代管时选择">
          <el-option
            v-for="g in devices.filter((d) => d.deviceType === 'GATEWAY' && d.status !== 'REVOKED')"
            :key="g.id"
            :value="g.deviceCode"
            :label="g.deviceCode"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="reg.visible = false">取消</el-button>
      <el-button type="primary" data-testid="device-register" @click="doRegister">注册</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="secretVisible" title="设备密钥（只显示这一次）" width="520px">
    <template v-if="credential">
      <el-alert
        type="warning"
        :closable="false"
        title="请立即写入设备配置；关闭后无法再次查看，丢失只能轮换密钥"
        class="mb-8px"
      />
      <el-descriptions :column="1" border size="small" data-testid="device-credential">
        <el-descriptions-item label="设备编号">{{ credential.deviceCode }}</el-descriptions-item>
        <el-descriptions-item label="租户 / 门店"
          >{{ credential.tenantId }} / {{ credential.storeId }}</el-descriptions-item
        >
        <el-descriptions-item label="密钥版本">{{ credential.secretVersion }}</el-descriptions-item>
        <el-descriptions-item label="密钥"
          ><code class="break-all">{{ credential.secret }}</code></el-descriptions-item
        >
      </el-descriptions>
      <div
        v-if="credential.deviceType === 'GATEWAY'"
        v-hasPermi="['app:room-code:query']"
        class="mt-8px text-12px"
      >
        网关上线后，请到
        <el-button
          link
          type="primary"
          size="small"
          @click="((secretVisible = false), $router.push('/moozu-store/room-code'))"
          >包房二维码</el-button
        >
        打印带断网码的贴纸；网关密钥换过的，旧贴纸上的断网码已失效，也要重新打印。
      </div>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as Api from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import * as DeviceApi from '@/api/moozu/device'
import type { DeviceCredentialVO, DeviceViewVO, StoreOnlineSummaryVO } from '@/api/moozu/device'
import { fmtTime } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuDevice' })

const DEVICE_TYPES: Record<string, string> = {
  GATEWAY: '门店网关',
  RELAY: '继电器',
  PLAYER_BOX: '播放盒',
  PRINTER: '打印机'
}

const devices = ref<DeviceViewVO[]>([])
const rooms = ref<RoomStatusVO[]>([])
const summary = ref<StoreOnlineSummaryVO>()
const typeFilter = ref('')
const credential = ref<DeviceCredentialVO>()
const secretVisible = ref(false)
const reg = reactive({
  visible: false,
  deviceCode: '',
  deviceType: 'RELAY',
  name: '',
  roomId: '',
  parentDeviceCode: ''
})

const roomNo = (id: string) =>
  rooms.value.find((r) => String(r.roomId) === String(id))?.roomNo || id
const codeOf = (id: string) =>
  devices.value.find((d) => String(d.id) === String(id))?.deviceCode || id

const load = async () => {
  const [d, s] = await Promise.all([
    DeviceApi.listDevices(typeFilter.value),
    DeviceApi.getDeviceSummary()
  ])
  devices.value = d
  summary.value = s
}
const { storeId } = useStorePage(async () => {
  rooms.value = (await Api.getRoomStatus()).rooms
  await load()
})

const openRegister = () =>
  Object.assign(reg, {
    visible: true,
    deviceCode: '',
    deviceType: 'RELAY',
    name: '',
    roomId: '',
    parentDeviceCode: ''
  })

const showSecret = (c: DeviceCredentialVO) => {
  credential.value = c
  secretVisible.value = true
}

const doRegister = async () => {
  if (!reg.deviceCode.trim()) return ElMessage.error('请填写设备编号')
  const c = await DeviceApi.registerDevice({
    deviceCode: reg.deviceCode.trim(),
    deviceType: reg.deviceType,
    name: reg.name || undefined,
    roomId: reg.roomId || undefined,
    parentDeviceCode: reg.parentDeviceCode || undefined
  })
  reg.visible = false
  showSecret(c)
  await load()
}

const doRotate = async (row: DeviceViewVO) => {
  await ElMessageBox.confirm(
    `轮换 ${row.deviceCode} 的密钥？旧密钥立即失效，设备需写入新密钥`,
    '轮换密钥'
  )
  showSecret(await DeviceApi.rotateDeviceKey(row.id))
  await load()
}

const doRevoke = async (row: DeviceViewVO) => {
  const { value } = await ElMessageBox.prompt(
    `吊销后 ${row.deviceCode} 的一切请求都会被拒绝，原因：`,
    '吊销设备',
    {
      inputValidator: (v) => !!v && v.trim().length > 0,
      inputErrorMessage: '请填写原因'
    }
  )
  await DeviceApi.revokeDevice({ id: row.id, reason: value.trim() })
  ElMessage.success('已吊销')
  await load()
}

const doReconcile = async () => {
  const r = await DeviceApi.reconcileDevices()
  ElMessage.success(
    `对账：修复漂移 ${r.driftRepaired}，重发 ${r.resent}，离线积压 ${r.offlineBacklog}`
  )
  await load()
}
</script>
