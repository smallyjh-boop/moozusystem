<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <template v-else>
      <div class="flex flex-wrap items-center gap-8px mb-12px">
        <el-tag type="info">共 {{ devices.length }} 台</el-tag>
        <el-tag type="danger">已停用 {{ devices.filter((d) => d.status !== 0).length }}</el-tag>
        <el-button @click="load">刷新</el-button>
        <el-button
          v-hasPermi="['karaoke:device:manage']"
          type="primary"
          class="ml-auto"
          data-testid="karaoke-device-register-open"
          @click="openRegister"
          >登记播放盒</el-button
        >
      </div>
      <el-alert
        type="info"
        :closable="false"
        class="mb-12px"
        title="登记或轮换密钥后显示登记二维码（含密钥，只显示一次）：在播放盒设置页点“扫登记二维码”即可一次填好云端地址、租户、门店、设备编号、密钥和包房号。设备被停用或密钥轮换后，播放盒大屏会提示重新绑定。"
      />
      <el-table :data="devices" size="small" data-testid="karaoke-device-table">
        <el-table-column label="设备编号" prop="deviceCode" min-width="140" />
        <el-table-column label="包房" width="100">
          <template #default="{ row }">{{ row.roomNo || roomNo(row.roomId) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 0 ? 'success' : 'danger'">{{
              row.status === 0 ? '启用' : '已停用'
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="最近在线" width="170">
          <template #default="{ row }">{{ fmtTime(row.lastSeenAtUtc) }}</template>
        </el-table-column>
        <el-table-column label="密钥版本" prop="secretVersion" width="90" />
        <el-table-column label="操作" width="220" fixed="right">
          <template #default="{ row }">
            <el-button
              v-hasPermi="['karaoke:device:manage']"
              link
              type="primary"
              @click="doRotate(row)"
              >{{ row.status === 0 ? '轮换密钥并出码' : '重新启用并出码' }}</el-button
            >
            <el-button
              v-if="row.status === 0"
              v-hasPermi="['karaoke:device:manage']"
              link
              type="danger"
              @click="doDisable(row)"
              >停用</el-button
            >
          </template>
        </el-table-column>
      </el-table>
    </template>
  </ContentWrap>

  <el-dialog v-model="reg.visible" title="登记播放盒" width="440px">
    <el-form label-width="90px" @submit.prevent>
      <el-form-item label="包房" required>
        <el-select
          v-model="reg.roomId"
          filterable
          placeholder="选择包房"
          data-testid="karaoke-device-room"
        >
          <el-option
            v-for="r in rooms"
            :key="r.roomId"
            :value="String(r.roomId)"
            :label="r.roomNo"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="设备编号" required>
        <el-input
          v-model="reg.deviceCode"
          placeholder="门店内唯一，字母数字 _ -，如 BOX-V301"
          data-testid="karaoke-device-code"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="reg.visible = false">取消</el-button>
      <el-button type="primary" data-testid="karaoke-device-register" @click="doRegister"
        >登记并出码</el-button
      >
    </template>
  </el-dialog>

  <el-dialog
    v-model="qrVisible"
    title="播放盒登记二维码（只显示这一次）"
    width="560px"
    :close-on-click-modal="false"
    @closed="credential = undefined"
  >
    <template v-if="credential">
      <el-alert
        type="warning"
        :closable="false"
        class="mb-8px"
        title="二维码含设备密钥：请当场让播放盒扫码，不要截图外传；关闭后无法再次查看，丢失只能轮换密钥"
      />
      <div class="flex gap-16px items-start">
        <Qrcode :text="bindUri" :width="220" data-testid="karaoke-device-qr" />
        <el-descriptions :column="1" border size="small" class="flex-1">
          <el-descriptions-item label="设备编号">{{ credential.deviceCode }}</el-descriptions-item>
          <el-descriptions-item label="包房">{{ credential.roomNo || '-' }}</el-descriptions-item>
          <el-descriptions-item label="租户 / 门店"
            >{{ credential.tenantId }} / {{ credential.storeId }}</el-descriptions-item
          >
          <el-descriptions-item label="密钥版本">{{ credential.secretVersion }}</el-descriptions-item>
        </el-descriptions>
      </div>
      <el-form label-width="90px" class="mt-12px" @submit.prevent>
        <el-form-item label="云端地址">
          <el-input
            v-model="baseUrl"
            placeholder="播放盒访问云端的地址，如 http://192.168.1.10:48080"
            data-testid="karaoke-device-base"
          />
          <div class="text-12px text-gray-400"
            >播放盒在门店网络里访问不到这个地址时，改成它能访问的地址，二维码随之更新</div
          >
        </el-form-item>
        <el-form-item label="密钥">
          <el-button v-if="!showSecretText" link type="primary" @click="showSecretText = true"
            >显示密钥（手工填写时用）</el-button
          >
          <code v-else class="break-all" data-testid="karaoke-device-secret">{{
            credential.secret
          }}</code>
        </el-form-item>
      </el-form>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Qrcode } from '@/components/Qrcode'
import * as Api from '@/api/moozu'
import type { RoomStatusVO } from '@/api/moozu'
import * as KApi from '@/api/moozu/karaokeDevice'
import type { KaraokeDeviceSecretVO, KaraokeDeviceVO } from '@/api/moozu/karaokeDevice'
import { fmtTime } from '@/views/moozu/backoffice/labels'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'MoozuKaraokeDevice' })

const devices = ref<KaraokeDeviceVO[]>([])
const rooms = ref<RoomStatusVO[]>([])
const credential = ref<KaraokeDeviceSecretVO>()
const qrVisible = ref(false)
const showSecretText = ref(false)
const baseUrl = ref('')
const reg = reactive({ visible: false, roomId: '', deviceCode: '' })

const roomNo = (id: string) =>
  rooms.value.find((r) => String(r.roomId) === String(id))?.roomNo || id

const bindUri = computed(() =>
  credential.value ? KApi.buildBindUri({ ...credential.value, baseUrl: baseUrl.value }) : ''
)

const load = async () => {
  devices.value = await KApi.listKaraokeDevices()
}
const { storeId } = useStorePage(async () => {
  rooms.value = (await Api.getRoomStatus()).rooms
  await load()
})

const showQr = (c: KaraokeDeviceSecretVO) => {
  credential.value = c
  baseUrl.value = c.baseUrl || window.location.origin
  showSecretText.value = false
  qrVisible.value = true
}

const openRegister = () => Object.assign(reg, { visible: true, roomId: '', deviceCode: '' })

const doRegister = async () => {
  if (!reg.roomId) return ElMessage.error('请选择包房')
  const code = reg.deviceCode.trim()
  if (!/^[A-Za-z0-9_-]{1,64}$/.test(code)) return ElMessage.error('设备编号只能用字母、数字、_、-')
  const c = await KApi.registerKaraokeDevice({ roomId: reg.roomId, deviceCode: code })
  reg.visible = false
  showQr(c)
  await load()
}

const doRotate = async (row: KaraokeDeviceVO) => {
  await ElMessageBox.confirm(
    `${row.status === 0 ? '轮换' : '重新启用'} ${row.deviceCode}？旧密钥立即失效，播放盒需重新扫码绑定`,
    '生成新的登记二维码'
  )
  showQr(await KApi.rotateKaraokeDeviceKey(row.deviceCode))
  await load()
}

const doDisable = async (row: KaraokeDeviceVO) => {
  await ElMessageBox.confirm(
    `停用后 ${row.deviceCode} 的请求一律拒绝，大屏提示“设备已停用，请联系管理员重新绑定”。重新启用需轮换密钥并重新扫码。`,
    '停用播放盒',
    { type: 'warning' }
  )
  await KApi.disableKaraokeDevice(row.deviceCode)
  ElMessage.success('已停用')
  await load()
}
</script>
