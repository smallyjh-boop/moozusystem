<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <div v-else-if="overview" v-loading="loading">
      <el-alert
        v-for="n in notices"
        :key="n.text"
        :type="n.type"
        :closable="false"
        show-icon
        class="mb-8px"
        :title="n.text"
        :data-testid="n.id"
      />
      <div class="flex flex-wrap items-center gap-8px mb-12px">
        <el-select v-model="sizeKey" style="width: 290px" data-testid="rc-size">
          <el-option v-for="s in STICKER_SIZES" :key="s.key" :label="s.label" :value="s.key" />
        </el-select>
        <el-button
          v-hasPermi="['app:room-code:print']"
          type="primary"
          :loading="preparing"
          :disabled="!printable.length"
          data-testid="rc-print"
          @click="doPrint"
          >打印 {{ printable.length }} 张</el-button
        >
        <el-button v-hasPermi="['app:room-code:manage']" data-testid="rc-wifi" @click="openWifi">{{
          overview.wifi.ssid ? '店内 Wi-Fi：' + overview.wifi.ssid : '填写店内 Wi-Fi'
        }}</el-button>
        <span class="text-12px text-gray-500">{{ size.hint }}</span>
      </div>

      <div class="flex items-center gap-8px mb-4px">
        <el-checkbox
          :model-value="selected.length === overview.rooms.length && selected.length > 0"
          :indeterminate="selected.length > 0 && selected.length < overview.rooms.length"
          data-testid="rc-all"
          @change="(v) => pick(overview!.rooms, !!v)"
          >全部包房</el-checkbox
        >
        <el-button
          v-if="outdated.length && outdated.length < overview.rooms.length"
          link
          type="primary"
          data-testid="rc-only-outdated"
          @click="selected = outdated.map((r) => String(r.roomId))"
          >只选需要打印的 {{ outdated.length }} 间</el-button
        >
      </div>
      <div v-for="f in floors" :key="f.key" class="flex items-start gap-12px mb-4px">
        <el-checkbox
          class="w-90px"
          :model-value="f.rooms.every((r) => isPicked(r))"
          :indeterminate="f.rooms.some((r) => isPicked(r)) && !f.rooms.every((r) => isPicked(r))"
          @change="(v) => pick(f.rooms, !!v)"
          >{{ f.label }}</el-checkbox
        >
        <el-checkbox-group v-model="selected" class="flex flex-wrap flex-1">
          <el-checkbox
            v-for="r in f.rooms"
            :key="r.roomId"
            :value="String(r.roomId)"
            :data-testid="'rc-room-' + r.roomNo"
          >
            {{ r.roomNo }}
            <el-tooltip v-if="r.reasons.length" :content="reasonText(r)">
              <el-tag size="small" :type="neverPrinted(r) ? 'info' : 'warning'">{{
                neverPrinted(r) ? '未打印' : '需重打'
              }}</el-tag>
            </el-tooltip>
            <el-button
              v-hasPermi="['app:room-code:manage']"
              link
              size="small"
              :data-testid="'rc-rotate-' + r.roomNo"
              @click.prevent.stop="doRotate(r)"
              >换码</el-button
            >
          </el-checkbox>
        </el-checkbox-group>
      </div>
      <el-empty v-if="!overview.rooms.length" description="本店还没有包房" />

      <template v-if="canPrint">
        <el-divider content-position="left">
          预览{{ preparing ? `（生成中 ${loadedCount} / ${selected.length}）` : '' }}
        </el-divider>
        <div v-if="sheet.stickers.length" class="preview" data-testid="rc-preview">
          <StickerPages :sheet="sheet" :size="size" />
        </div>
      </template>
    </div>
  </ContentWrap>

  <!-- 打印内容直接放在 body 下，打印时隐藏其余部分 -->
  <Teleport v-if="active && sheet.stickers.length" to="body">
    <div id="room-code-print">
      <component :is="'style'">{{ pageCss }}</component>
      <StickerPages :sheet="sheet" :size="size" />
    </div>
  </Teleport>

  <el-dialog v-model="wifi.visible" title="店内 Wi-Fi（印在贴纸上）" width="480px">
    <el-alert
      type="info"
      :closable="false"
      class="mb-12px"
      title="请填给顾客用的 Wi-Fi：名称和密码会印在包房里，任何顾客都看得到。不要填收银、监控专用的 Wi-Fi。密码超过 24 位时只印二维码、不印文字。"
    />
    <el-form label-width="80px" autocomplete="off" @submit.prevent>
      <el-form-item label="名称">
        <el-input
          v-model="wifi.ssid"
          placeholder="与手机上显示的一字不差；留空则不印 Wi-Fi"
          data-testid="rc-wifi-ssid"
        />
      </el-form-item>
      <template v-if="wifi.ssid">
        <el-form-item label="加密">
          <el-radio-group v-model="wifi.security">
            <el-radio value="WPA">有密码</el-radio>
            <el-radio value="OPEN">无密码</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="wifi.security === 'WPA'" label="密码">
          <el-input
            v-model="wifi.password"
            autocomplete="off"
            :placeholder="overview?.wifi.hasPassword ? '不填 = 不改原密码' : '8–63 位'"
            data-testid="rc-wifi-password"
          />
        </el-form-item>
        <el-form-item label="隐藏网络">
          <el-switch v-model="wifi.hidden" />
          <span class="ml-8px text-12px text-gray-500">手机搜不到名称时才打开</span>
        </el-form-item>
      </template>
    </el-form>
    <template #footer>
      <el-button @click="wifi.visible = false">取消</el-button>
      <el-button type="primary" data-testid="rc-wifi-save" @click="saveWifi">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import {
  computed,
  nextTick,
  onActivated,
  onBeforeUnmount,
  onDeactivated,
  reactive,
  ref,
  watch
} from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as Api from '@/api/moozu/roomCode'
import type {
  OfflineState,
  ReprintReason,
  RoomCodeOverviewVO,
  RoomCodeRoomVO,
  StickerSheetVO,
  StickerVO
} from '@/api/moozu/roomCode'
import { hasPermission } from '@/directives/permission/hasPermi'
import { runSafe } from '@/views/moozu/adminHelpers'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'
import StickerPages from './StickerPages.vue'
import { STICKER_SIZES } from './sizes'

defineOptions({ name: 'MoozuRoomCode' })

const BATCH = 10
const SIZE_KEY = 'moozu-room-code-size'

const REASONS: Record<ReprintReason, string> = {
  NEVER_PRINTED: '还没打印过',
  ROOM_CODE_CHANGED: '包房码换过，旧贴纸已失效',
  ROOM_NO_CHANGED: '包房号改过',
  OFFLINE_CODE_MISSING: '装了网关，贴纸上还没有断网码',
  GATEWAY_KEY_CHANGED: '网关密钥换过，断网码已失效',
  GATEWAY_ADDRESS_CHANGED: '网关店内地址变了，断网码打不开',
  GATEWAY_REVOKED: '网关已吊销，断网码已失效',
  WIFI_CHANGED: 'Wi-Fi 名称或密码改过'
}

const OFFLINE_NOTICE: Record<OfflineState, string> = {
  READY: '',
  NO_GATEWAY: '本店没有登记门店网关，贴纸上不印断网码（装好网关后再来补打）。',
  REVOKED: '本店的门店网关已吊销，贴纸上不印断网码。登记新网关后请重新打印。',
  NO_ADDRESS:
    '门店网关还没有上报店内地址，贴纸上不印断网码。请确认网关已开机并连上店内网络，几秒后刷新本页。',
  NOT_CONFIGURED: '云端没有配置设备主密钥，不能生成断网码，请联系平台。'
}

const overview = ref<RoomCodeOverviewVO>()
const loading = ref(false)
const selected = ref<string[]>([])
const active = ref(true)
const stickers = ref(new Map<string, StickerVO>())
const common = ref<Omit<StickerSheetVO, 'stickers'>>({ storeName: '' })
const preparing = ref(false)
const sizeKey = ref(localStorage.getItem(SIZE_KEY) || STICKER_SIZES[0].key)
const size = computed(() => STICKER_SIZES.find((s) => s.key === sizeKey.value) || STICKER_SIZES[0])
watch(sizeKey, (v) => localStorage.setItem(SIZE_KEY, v))

const canPrint = computed(() => hasPermission(['app:room-code:print']))
const isPicked = (r: RoomCodeRoomVO) => selected.value.includes(String(r.roomId))
const neverPrinted = (r: RoomCodeRoomVO) => r.reasons.includes('NEVER_PRINTED')
const reasonText = (r: RoomCodeRoomVO) => r.reasons.map((x) => REASONS[x]).join('；')
const outdated = computed(() => overview.value?.rooms.filter((r) => r.reasons.length) || [])
const pick = (rooms: RoomCodeRoomVO[], on: boolean) => {
  const ids = rooms.map((r) => String(r.roomId))
  const rest = selected.value.filter((id) => !ids.includes(id))
  selected.value = on ? [...rest, ...ids] : rest
}

const floors = computed(() => {
  const o = overview.value
  if (!o) return []
  return o.floors
    .map((f) => ({
      key: String(f.floorId),
      label: f.name || (f.floorNo < 0 ? 'B' + -f.floorNo : f.floorNo + 'F'),
      rooms: o.rooms.filter((r) => String(r.floorId) === String(f.floorId))
    }))
    .filter((f) => f.rooms.length)
})

/** 按楼层、包房顺序排好的已生成贴纸（没有主码的不印） */
const printable = computed(() =>
  floors.value
    .flatMap((f) => f.rooms)
    .filter(isPicked)
    .map((r) => stickers.value.get(String(r.roomId)))
    .filter((s): s is StickerVO => !!s && s.codeType !== 'NONE')
)
const loadedCount = computed(() => selected.value.filter((id) => stickers.value.has(id)).length)
const sheet = computed<StickerSheetVO>(() => ({ ...common.value, stickers: printable.value }))

const notices = computed(() => {
  const o = overview.value
  if (!o) return []
  const out: { id: string; type: 'warning' | 'info' | 'error'; text: string }[] = []
  const changed = outdated.value.filter((r) => !neverPrinted(r))
  if (changed.length) {
    const why = [...new Set(changed.flatMap((r) => r.reasons))].map((x) => REASONS[x]).join('；')
    out.push({
      id: 'rc-notice-reprint',
      type: 'warning',
      text: `有 ${changed.length} 间包房的贴纸需要重新打印：${why}。`
    })
  }
  if (o.codeType === 'NONE')
    out.push({
      id: 'rc-notice-nocode',
      type: 'error',
      text: '小程序和 H5 地址都没有配置，暂时不能生成包房码，请联系平台。'
    })
  if (o.codeType === 'H5')
    out.push({
      id: 'rc-notice-h5',
      type: o.h5Unreachable ? 'error' : 'info',
      text: o.h5Unreachable
        ? '微信小程序未接通，当前印的是网页二维码，而且网页地址是测试地址，顾客手机打不开：请勿正式张贴，先联系平台配置。'
        : '微信小程序未接通，当前印的是网页二维码（顾客扫码打开网页，功能相同）。接通小程序后旧贴纸照常能用。'
    })
  if ([...stickers.value.values()].some((s) => s.fallback))
    out.push({
      id: 'rc-notice-fallback',
      type: 'warning',
      text: '部分小程序码没取到（微信接口出错），这些贴纸改用网页二维码，可以正常使用；想要小程序码请稍后刷新再打印。'
    })
  if (o.offlineState !== 'READY')
    out.push({ id: 'rc-notice-offline', type: 'info', text: OFFLINE_NOTICE[o.offlineState] })
  else if (!o.wifi.ssid)
    out.push({
      id: 'rc-notice-wifi',
      type: 'warning',
      text: '断网码要先连店内 Wi-Fi 才能用：填写店内 Wi-Fi 后，贴纸上会多印一个“扫码连 Wi-Fi”，顾客不用问密码。'
    })
  if (o.gatewayCount > 1)
    out.push({
      id: 'rc-notice-gateways',
      type: 'info',
      text: `本店登记了 ${o.gatewayCount} 台网关，断网码按最近在线的 ${o.gatewayCode} 生成；不用的网关请到“设备”里吊销。`
    })
  return out
})

/** 分批取贴纸内容；切换门店 / 重新加载后，旧请求的结果丢弃 */
let loadSeq = 0
let unmounted = false
const prepare = async () => {
  if (!canPrint.value || overview.value?.codeType === 'NONE') return
  const seq = loadSeq
  if (preparing.value) return
  preparing.value = true
  try {
    for (;;) {
      const todo = selected.value.filter((id) => !stickers.value.has(id)).slice(0, BATCH)
      if (!todo.length) break
      const r = await Api.getStickerSheet(todo)
      if (seq !== loadSeq) break
      const { stickers: list, ...rest } = r
      common.value = rest
      list.forEach((s) => stickers.value.set(String(s.roomId), s))
    }
  } catch {
    /* 接口错误已弹窗；保留已取到的 */
  } finally {
    preparing.value = false
    if (seq !== loadSeq && !unmounted) prepare()
  }
}
watch(selected, prepare)

const load = async (keep?: string[]) => {
  loadSeq++
  loading.value = true
  overview.value = undefined
  selected.value = []
  stickers.value = new Map()
  common.value = { storeName: '' }
  try {
    const o = await Api.getRoomCodeOverview()
    overview.value = o
    selected.value = keep || o.rooms.map((r) => String(r.roomId))
  } finally {
    loading.value = false
  }
}
const { storeId } = useStorePage(() => load())

// 页面被缓存（切到别的页签）时撤掉打印内容，否则在别的页面打印会印出贴纸
let left = false
onDeactivated(() => {
  left = true
  active.value = false
})
onActivated(() => {
  active.value = true
  if (left && storeId.value) load()
  left = false
})
onBeforeUnmount(() => {
  unmounted = true
  loadSeq++
})

const pageCss = computed(
  () =>
    `@media print { @page { size: ${size.value.page[0]}mm ${size.value.page[1]}mm; margin: 0; } }`
)

const doPrint = async () => {
  const versions = printable.value.map((s) => s.version)
  await nextTick()
  await Promise.all(
    [...document.querySelectorAll<HTMLImageElement>('#room-code-print img')].map((i) =>
      i.decode().catch(() => undefined)
    )
  )
  window.print()
  // 浏览器不告诉网页有没有真的打出来，问一次才记，免得取消打印后漏掉重打提醒
  const ok = await ElMessageBox.confirm(
    `${versions.length} 张贴纸都打印出来了吗？确认后，以后贴纸过时会自动提醒您重打。`,
    '打印完成',
    { confirmButtonText: '都打出来了', cancelButtonText: '没有' }
  ).catch(() => false)
  if (!ok) return
  await runSafe(() => Api.markStickersPrinted(versions), '已记录')
  const o = await runSafe(() => Api.getRoomCodeOverview())
  if (o) overview.value = o
}

const doRotate = async (r: RoomCodeRoomVO) => {
  const ok = await ElMessageBox.confirm(
    `怀疑 ${r.roomNo} 的码被拍照滥用时才需要换。换码后：旧贴纸立即失效；正在用旧码的顾客会退出，需扫新贴纸重新进入。` +
      `请准备好马上打印并贴上新贴纸。${overview.value?.offlineState === 'READY' ? '（断网码不受影响；断网码要换，请到“设备”里轮换网关密钥。）' : ''}`,
    `更换 ${r.roomNo} 的包房码`,
    { type: 'warning', confirmButtonText: '换码', cancelButtonText: '取消' }
  ).catch(() => false)
  if (!ok) return
  if ((await runSafe(() => Api.rotateRoomCode(r.roomId))) === undefined) return
  await load([String(r.roomId)])
  ElMessage.success({ message: `${r.roomNo} 已换码，已为您选中这一间，请点“打印”`, duration: 6000 })
}

const wifi = reactive({ visible: false, ssid: '', security: 'WPA', password: '', hidden: false })
const openWifi = () => {
  const w = overview.value!.wifi
  Object.assign(wifi, {
    visible: true,
    ssid: w.ssid,
    security: w.security,
    password: '',
    hidden: w.hidden
  })
}
const saveWifi = async () => {
  const r = await runSafe(
    () =>
      Api.saveGuestWifi({
        ssid: wifi.ssid,
        security: wifi.security,
        password: wifi.password || undefined,
        hidden: wifi.hidden
      }),
    '已保存，贴纸已更新'
  )
  wifi.password = ''
  if (!r) return
  wifi.visible = false
  await load([...selected.value])
}
</script>

<style lang="scss" scoped>
.preview {
  max-height: 70vh;
  padding: 12px;
  overflow: auto;
  background: #e5e7eb;

  :deep(.sticker-page) {
    margin: 0 auto 12px;
    box-shadow: 0 1px 4px rgb(0 0 0 / 25%);
  }
}
</style>

<!-- 全局：打印时只留贴纸 -->
<style lang="scss">
#room-code-print {
  display: none;
}

@media print {
  body:has(> #room-code-print) {
    height: auto !important;
    min-height: 0 !important;
    padding: 0 !important;
    margin: 0 !important;
    overflow: visible !important;
    background: #fff !important;

    > *:not(#room-code-print) {
      display: none !important;
    }
  }

  html:has(> body > #room-code-print) {
    height: auto !important;
    overflow: visible !important;
  }

  #room-code-print {
    display: block;
    print-color-adjust: exact;

    .sticker-page {
      break-after: page;
      break-inside: avoid;
    }

    .sticker-page:last-child {
      break-after: auto;
    }
  }
}
</style>
