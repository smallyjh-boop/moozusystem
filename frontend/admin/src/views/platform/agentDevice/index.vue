<template>
  <ContentWrap>
    <el-form inline @submit.prevent>
      <el-form-item label="品牌">
        <el-select
          v-model="brandId"
          placeholder="名下品牌"
          style="width: 180px"
          data-testid="agent-device-brand"
          @change="onBrand"
        >
          <el-option
            v-for="b in brands"
            :key="b.brandTenantId"
            :value="String(b.brandTenantId)"
            :label="b.brandName"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="门店">
        <el-select
          v-model="storeId"
          placeholder="选择门店"
          style="width: 180px"
          data-testid="agent-device-store"
          @change="onStore"
        >
          <el-option v-for="s in stores" :key="s.id" :value="String(s.id)" :label="s.name" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button :disabled="!storeId" @click="load">刷新</el-button>
        <el-button
          type="primary"
          :disabled="!storeId"
          data-testid="agent-device-register-open"
          @click="openRegister"
          >登记设备</el-button
        >
      </el-form-item>
    </el-form>
    <el-empty v-if="!storeId" description="选择名下品牌和门店后查看、登记设备" />
    <el-table v-else :data="devices" size="small" data-testid="agent-device-table">
      <el-table-column label="编号" prop="deviceCode" min-width="140" />
      <el-table-column label="类型" width="100">
        <template #default="{ row }">{{ DEVICE_TYPES[row.deviceType] || row.deviceType }}</template>
      </el-table-column>
      <el-table-column label="名称" prop="name" min-width="120" />
      <el-table-column label="绑定包房" width="100">
        <template #default="{ row }">{{ row.roomId ? roomNo(row.roomId) : '-' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag v-if="row.status === 'REVOKED'" type="danger">已吊销</el-tag>
          <el-tag v-else :type="row.online ? 'success' : 'info'">{{
            row.online ? '在线' : '离线'
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="最后在线" width="170">
        <template #default="{ row }">{{ fmtTime(row.lastSeenAtUtc) }}</template>
      </el-table-column>
      <el-table-column label="固件" prop="firmwareVersion" width="100" />
    </el-table>
    <el-text type="info" size="small" class="mt-8px" style="display: block"
      >只能为名下品牌的门店登记，需有实施权限；吊销、轮换密钥请品牌管理员在"设备"页操作。</el-text
    >
  </ContentWrap>

  <el-dialog v-model="reg.visible" title="登记设备" width="480px">
    <el-form label-width="90px">
      <el-form-item label="设备编号">
        <el-input
          v-model="reg.deviceCode"
          placeholder="留空自动生成；字母数字 . _ -"
          data-testid="agent-device-code"
        />
      </el-form-item>
      <el-form-item label="类型">
        <el-select v-model="reg.deviceType">
          <el-option v-for="(v, k) in DEVICE_TYPES" :key="k" :value="k" :label="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="名称">
        <el-input v-model="reg.name" />
      </el-form-item>
      <el-form-item label="绑定包房">
        <el-select v-model="reg.roomId" clearable filterable placeholder="继电器 / 播放盒需要">
          <el-option v-for="r in rooms" :key="r.id" :value="String(r.id)" :label="r.roomNo" />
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
      <el-button type="primary" data-testid="agent-device-register" @click="doRegister"
        >登记</el-button
      >
    </template>
  </el-dialog>

  <el-dialog v-model="secretVisible" title="设备密钥（只显示这一次）" width="520px">
    <template v-if="credential">
      <el-alert
        type="warning"
        :closable="false"
        title="请立即写入设备配置；关闭后无法再次查看，丢失需品牌管理员轮换密钥"
        class="mb-8px"
      />
      <el-descriptions :column="1" border size="small" data-testid="agent-device-credential">
        <el-descriptions-item label="设备编号">{{ credential.deviceCode }}</el-descriptions-item>
        <el-descriptions-item label="租户 / 门店"
          >{{ credential.tenantId }} / {{ credential.storeId }}</el-descriptions-item
        >
        <el-descriptions-item label="密钥版本">{{ credential.secretVersion }}</el-descriptions-item>
        <el-descriptions-item label="密钥"
          ><code class="break-all">{{ credential.secret }}</code></el-descriptions-item
        >
      </el-descriptions>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, reactive, ref } from 'vue'
import * as PlatformApi from '@/api/moozu/platform'
import * as AgentDeviceApi from '@/api/moozu/agentDevice'
import type { AgentDeviceVO, AgentRoomVO, AgentStoreVO } from '@/api/moozu/agentDevice'
import type { DeviceCredentialVO } from '@/api/moozu/device'
import { fmtTime } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformAgentDevice' })

const DEVICE_TYPES: Record<string, string> = {
  GATEWAY: '门店网关',
  RELAY: '继电器',
  PLAYER_BOX: '播放盒',
  PRINTER: '打印机'
}

const brands = ref<any[]>([])
const stores = ref<AgentStoreVO[]>([])
const rooms = ref<AgentRoomVO[]>([])
const devices = ref<AgentDeviceVO[]>([])
const brandId = ref('')
const storeId = ref('')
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

const roomNo = (id: string) => rooms.value.find((r) => String(r.id) === String(id))?.roomNo || id

const onBrand = async () => {
  storeId.value = ''
  devices.value = []
  rooms.value = []
  stores.value = brandId.value ? await AgentDeviceApi.listAgentStores(brandId.value) : []
}

const onStore = async () => {
  if (!storeId.value) return
  rooms.value = await AgentDeviceApi.listAgentRooms(brandId.value, storeId.value)
  await load()
}

const load = async () => {
  if (!storeId.value) return
  devices.value = await AgentDeviceApi.listAgentDevices(brandId.value, storeId.value)
}

const openRegister = () =>
  Object.assign(reg, {
    visible: true,
    deviceCode: '',
    deviceType: 'RELAY',
    name: '',
    roomId: '',
    parentDeviceCode: ''
  })

const doRegister = async () => {
  const c = await AgentDeviceApi.registerAgentDevice({
    brandTenantId: brandId.value,
    storeId: storeId.value,
    device: {
      deviceCode: reg.deviceCode.trim() || undefined,
      deviceType: reg.deviceType,
      name: reg.name || undefined,
      roomId: reg.roomId || undefined,
      parentDeviceCode: reg.parentDeviceCode || undefined
    }
  })
  reg.visible = false
  credential.value = c
  secretVisible.value = true
  await load()
}

onMounted(async () => {
  // 非代理商账号会被后端拒绝（全局提示）
  brands.value = await PlatformApi.listAgentPortalBrands().catch(() => [])
})
</script>
