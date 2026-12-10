<template>
  <ContentWrap>
    <div class="flex flex-wrap items-center gap-12px">
      <el-radio-group v-model="view" data-testid="view-switch">
        <el-radio-button value="list">列表</el-radio-button>
        <el-radio-button value="grid">网格</el-radio-button>
        <el-radio-button value="map">地图</el-radio-button>
      </el-radio-group>
      <el-select v-model="floorFilter" clearable placeholder="全部楼层" style="width: 140px">
        <el-option v-for="f in floors" :key="f.id" :label="f.name" :value="String(f.id)" />
      </el-select>
      <el-button :loading="loading" @click="refresh">刷新</el-button>
      <span class="text-12px text-gray-500">每 {{ POLL_SECONDS }} 秒自动刷新</span>
      <div class="flex flex-wrap gap-6px ml-auto">
        <el-tag
          v-for="(n, s) in summary"
          :key="s"
          :color="BASE_STATUS[s]?.color"
          effect="dark"
          style="border: none"
        >
          {{ BASE_STATUS[s]?.label || s }} {{ n }}
        </el-tag>
      </div>
    </div>
  </ContentWrap>

  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <!-- 列表 -->
    <el-table v-else-if="view === 'list'" :data="filteredRooms" data-testid="room-table" @row-click="openAction">
      <el-table-column label="房号" prop="roomNo" width="100" />
      <el-table-column label="楼层" prop="floorName" width="80" />
      <el-table-column label="房型" width="120">
        <template #default="{ row }">{{ ROOM_TYPES[row.roomType] || row.roomType }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :color="BASE_STATUS[row.baseStatus]?.color" effect="dark" style="border: none">
            {{ BASE_STATUS[row.baseStatus]?.label || row.baseStatus }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="标记" min-width="160">
        <template #default="{ row }">
          <el-tag
            v-for="o in row.overlays"
            :key="o"
            :type="OVERLAYS[o]?.type"
            size="small"
            class="mr-4px"
            :class="{ 'moozu-blink': BLINK_OVERLAYS.includes(o) }"
          >
            {{ OVERLAYS[o]?.label || o }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="人数" prop="guestCount" width="70" />
      <el-table-column label="开台时长" width="120">
        <template #default="{ row }">{{ row.sessionId ? fmtMinutes(row.openMinutes) : '' }}</template>
      </el-table-column>
      <el-table-column label="应收预估" width="120">
        <template #default="{ row }">{{ row.sessionId ? fmtMoney(row.estimatedDue, row.currency) : '' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="90" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click.stop="openAction(row)">操作</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 网格 -->
    <div v-else-if="view === 'grid'" class="moozu-room-grid" data-testid="room-grid">
      <div v-for="g in groupedByFloor" :key="g.floorId" class="mb-16px">
        <div class="font-bold mb-8px">{{ g.floorName || '未分配楼层' }}</div>
        <div class="flex flex-wrap gap-10px">
          <div
            v-for="r in g.rooms"
            :key="r.roomId"
            class="moozu-room-card"
            :class="{ 'moozu-blink': r.overlays.some((o) => BLINK_OVERLAYS.includes(o)) }"
            :style="{ background: BASE_STATUS[r.baseStatus]?.color }"
            :data-testid="'room-card-' + r.roomNo"
            @click="openAction(r)"
          >
            <div class="text-16px font-bold">{{ r.roomNo }}</div>
            <div class="text-12px">{{ BASE_STATUS[r.baseStatus]?.label }}</div>
            <div v-if="r.sessionId" class="text-12px">
              {{ fmtMinutes(r.openMinutes) }} · {{ fmtMoney(r.estimatedDue, r.currency) }}
            </div>
            <div class="mt-2px">
              <span v-for="o in r.overlays" :key="o" class="moozu-overlay">{{ OVERLAYS[o]?.label || o }}</span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- 地图 -->
    <div v-else data-testid="room-map">
      <el-empty v-if="publishedMaps.length === 0" description="还没有发布的楼层地图，请到「门店管理 → 楼层地图」生成并发布" />
      <template v-else>
        <el-radio-group v-model="mapFloorId" class="mb-8px">
          <el-radio-button v-for="m in publishedMaps" :key="m.floorId" :value="String(m.floorId)">
            {{ m.floorName }}（v{{ m.version }}）
          </el-radio-button>
        </el-radio-group>
        <div ref="mapContainer" class="moozu-map-container"></div>
        <div class="text-12px text-gray-500 mt-4px">点击包房进行操作；虚线为仅员工可见的区域</div>
      </template>
    </div>
  </ContentWrap>

  <RoomActionDialog ref="actionDialog" :rooms="rooms" @changed="refresh" />
</template>

<script lang="ts" setup>
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import Konva from 'konva'
import * as Api from '@/api/moozu'
import type { RoomStatusVO, PublishedFloorMapVO, FloorVO } from '@/api/moozu'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { BASE_STATUS, OVERLAYS, BLINK_OVERLAYS, ROOM_TYPES, fmtMinutes, fmtMoney } from '../common'
import { fitStage, renderFloorMap } from '../mapRender'
import RoomActionDialog from './RoomActionDialog.vue'

defineOptions({ name: 'MoozuRoomStatus' })

// TODO 实时推送（WebSocket 网关，架构方案第 7 节）做好后改为订阅房态变化，轮询只做兜底
const POLL_SECONDS = 8

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const view = ref<'list' | 'grid' | 'map'>('grid')
const loading = ref(false)
const rooms = ref<RoomStatusVO[]>([])
const summary = ref<Record<string, number>>({})
const floors = ref<FloorVO[]>([])
const floorFilter = ref<string>()
const publishedMaps = ref<PublishedFloorMapVO[]>([])
const mapFloorId = ref<string>()
const mapContainer = ref<HTMLDivElement>()
const actionDialog = ref<InstanceType<typeof RoomActionDialog>>()
let timer: ReturnType<typeof setInterval> | undefined
let blinkTimer: ReturnType<typeof setInterval> | undefined
let stage: Konva.Stage | undefined
let layer: Konva.Layer | undefined
let blinkNodes: Konva.Node[] = []

const filteredRooms = computed(() =>
  floorFilter.value ? rooms.value.filter((r) => String(r.floorId) === floorFilter.value) : rooms.value
)
const groupedByFloor = computed(() => {
  const groups: { floorId: string; floorName?: string; rooms: RoomStatusVO[] }[] = []
  for (const r of filteredRooms.value) {
    let g = groups.find((x) => x.floorId === String(r.floorId))
    if (!g) {
      g = { floorId: String(r.floorId), floorName: r.floorName, rooms: [] }
      groups.push(g)
    }
    g.rooms.push(r)
  }
  return groups
})
const roomById = computed(() => new Map(rooms.value.map((r) => [String(r.roomId), r])))

const refresh = async () => {
  if (!storeId.value) return
  loading.value = true
  try {
    const data = await Api.getRoomStatus()
    rooms.value = data.rooms
    summary.value = Object.fromEntries(Object.entries(data.summary).filter(([, n]) => n > 0))
    if (view.value === 'map') drawMap()
  } finally {
    loading.value = false
  }
}

const loadStatic = async () => {
  if (!storeId.value) return
  floors.value = await Api.getFloorList()
  publishedMaps.value = await Api.getPublishedFloorMaps('STAFF')
  if (!mapFloorId.value && publishedMaps.value.length > 0) {
    mapFloorId.value = String(publishedMaps.value[0].floorId)
  }
}

const openAction = (r: RoomStatusVO) => actionDialog.value?.open(r)

const drawMap = async () => {
  await nextTick()
  const map = publishedMaps.value.find((m) => String(m.floorId) === mapFloorId.value)
  if (!map || !mapContainer.value) return
  if (!stage || stage.container() !== mapContainer.value) {
    stage?.destroy()
    stage = new Konva.Stage({ container: mapContainer.value, width: 800, height: 600 })
    layer = new Konva.Layer()
    stage.add(layer)
  }
  fitStage(stage, mapContainer.value, map.canvas)
  const result = renderFloorMap(layer!, map.canvas, map.elements, {
    hideStaffOnly: false,
    roomFill: (id) => BASE_STATUS[roomById.value.get(id)?.baseStatus || '']?.color,
    roomSubtitle: (id) => {
      const r = roomById.value.get(id)
      if (!r) return '未知包房'
      const label = BASE_STATUS[r.baseStatus]?.label || r.baseStatus
      return r.sessionId ? `${label} ${fmtMinutes(r.openMinutes)}` : label
    },
    roomBlink: (id) => (roomById.value.get(id)?.overlays || []).some((o) => BLINK_OVERLAYS.includes(o)),
    onElementClick: (el) => {
      const r = el.roomId ? roomById.value.get(String(el.roomId)) : undefined
      if (r) openAction(r)
    }
  })
  blinkNodes = result.blinkNodes
}

watch([view, mapFloorId], () => {
  if (view.value === 'map') drawMap()
})
watch(storeId, async () => {
  await loadStatic()
  await refresh()
})

onMounted(async () => {
  try {
    await moozuStore.load()
  } catch {
    /* 顶栏会提示 */
  }
  await loadStatic()
  await refresh()
  startPolling()
  let on = true
  blinkTimer = setInterval(() => {
    on = !on
    blinkNodes.forEach((n) => n.opacity(on ? 1 : 0.35))
    layer?.batchDraw()
  }, 600)
})

const startPolling = () => {
  if (!timer) timer = setInterval(refresh, POLL_SECONDS * 1000)
}
const stopPolling = () => {
  if (timer) clearInterval(timer)
  timer = undefined
}
// 页签缓存（keep-alive）：切走时停轮询，切回时立即刷新并恢复
onActivated(() => {
  if (timer === undefined && rooms.value.length > 0) {
    refresh()
    startPolling()
  }
})
onDeactivated(stopPolling)

onBeforeUnmount(() => {
  stopPolling()
  if (blinkTimer) clearInterval(blinkTimer)
  stage?.destroy()
})
</script>

<style scoped>
.moozu-room-card {
  width: 140px;
  min-height: 92px;
  padding: 8px;
  color: #fff;
  cursor: pointer;
  border-radius: 8px;
  box-shadow: 0 1px 4px rgb(0 0 0 / 15%);
}

.moozu-overlay {
  display: inline-block;
  padding: 0 4px;
  margin-right: 4px;
  font-size: 11px;
  color: #f56c6c;
  background: #fff;
  border-radius: 3px;
}

.moozu-map-container {
  width: 100%;
  overflow: auto;
}

.moozu-blink {
  animation: moozu-blink 1.2s infinite;
}

@keyframes moozu-blink {
  50% {
    opacity: 0.45;
  }
}
</style>
