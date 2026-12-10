<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
    <div v-else class="flex flex-wrap items-center gap-8px">
      <el-select v-model="floorId" placeholder="选择楼层" style="width: 220px" data-testid="map-floor">
        <el-option v-for="f in summaries" :key="f.floorId" :value="String(f.floorId)" :label="floorLabel(f)" />
      </el-select>
      <el-button v-hasPermi="['store:floor-map:update']" @click="doGenerate">生成方格草稿</el-button>
      <el-dropdown v-hasPermi="['store:floor-map:update']" :disabled="!draft" @command="addElement">
        <el-button :disabled="!draft">添加元素</el-button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item v-for="(t, k) in ELEMENT_TYPES" :key="k" :command="k">{{ t.label }}</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
      <el-button :disabled="!selected" type="danger" plain @click="removeSelected">删除选中</el-button>
      <el-button
        v-hasPermi="['store:floor-map:update']"
        type="primary"
        :disabled="!draft"
        :loading="busy"
        data-testid="map-save"
        @click="doSave"
      >
        保存草稿{{ dirty ? '*' : '' }}
      </el-button>
      <el-button
        v-hasPermi="['store:floor-map:publish']"
        type="success"
        :disabled="!draft"
        :loading="busy"
        data-testid="map-publish"
        @click="doPublish"
      >
        发布
      </el-button>
      <span v-if="draft" class="text-12px text-gray-500 ml-auto">
        草稿修订 {{ draft.revision }} · 基于已发布 v{{ draft.version }} · 当前已发布
        {{ currentSummary?.publishedVersion ? 'v' + currentSummary.publishedVersion : '无' }}
      </span>
    </div>
  </ContentWrap>

  <el-row v-if="storeId" :gutter="12">
    <el-col :span="17">
      <ContentWrap>
        <el-empty v-if="!draft" description="该楼层还没有草稿：点「生成方格草稿」按楼层和包房自动排布" />
        <div v-show="draft" ref="container" class="moozu-editor" data-testid="map-canvas"></div>
        <div v-if="draft" class="text-12px text-gray-500 mt-4px">
          拖动元素调整位置；点击元素在右侧编辑；虚线为仅员工可见（顾客版不显示）
        </div>
      </ContentWrap>
    </el-col>
    <el-col :span="7">
      <ContentWrap>
        <div class="font-bold mb-8px">元素属性</div>
        <el-empty v-if="!selected" description="点击画布上的元素" :image-size="60" />
        <el-form v-else label-width="80px" size="small" @submit.prevent>
          <el-form-item label="类型">{{ ELEMENT_TYPES[selected.type]?.label || selected.type }}</el-form-item>
          <el-form-item label="文字">
            <el-input v-model="selected.label" maxlength="64" @input="touch" />
          </el-form-item>
          <el-form-item label="X / Y">
            <el-input-number v-model="selected.x" :min="0" :max="draft!.canvasWidth" controls-position="right" style="width: 90px" @change="touch" />
            <el-input-number v-model="selected.y" :min="0" :max="draft!.canvasHeight" controls-position="right" style="width: 90px" class="ml-4px" @change="touch" />
          </el-form-item>
          <el-form-item v-if="selected.shape !== 'POLYGON'" label="宽 / 高">
            <el-input-number v-model="selected.width" :min="10" :max="draft!.canvasWidth" controls-position="right" style="width: 90px" @change="touch" />
            <el-input-number v-model="selected.height" :min="10" :max="draft!.canvasHeight" controls-position="right" style="width: 90px" class="ml-4px" @change="touch" />
          </el-form-item>
          <template v-if="selected.type === 'ROOM'">
            <el-form-item label="关联包房">
              <el-select v-model="selected.roomId" filterable clearable placeholder="选择包房" @change="onRoomChange">
                <el-option v-for="r in floorRooms" :key="r.id" :label="`${r.roomNo}（${ROOM_TYPES[r.roomType] || r.roomType}）`" :value="String(r.id)" />
              </el-select>
            </el-form-item>
            <el-form-item label="文字指引">
              <el-input
                v-model="selected.guide"
                type="textarea"
                :rows="3"
                maxlength="500"
                placeholder="如：出 3 楼电梯右转，B 区第 3 间"
                data-testid="map-guide"
                @input="touch"
              />
            </el-form-item>
          </template>
          <el-form-item label="仅员工">
            <el-switch v-model="selected.staffOnly" @change="touch" />
          </el-form-item>
          <el-form-item label="员工备注">
            <el-input v-model="selected.staffNote" maxlength="255" placeholder="顾客版不显示" @input="touch" />
          </el-form-item>
        </el-form>
        <el-divider />
        <div class="text-12px text-gray-500">
          本层包房 {{ floorRooms.length }} 间，已上图 {{ placedRoomIds.size }} 间
          <span v-if="unplacedRooms.length">；未上图：{{ unplacedRooms.map((r) => r.roomNo).join('、') }}</span>
        </div>
      </ContentWrap>
    </el-col>
  </el-row>
</template>

<script lang="ts" setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import Konva from 'konva'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as Api from '@/api/moozu'
import type { FloorMapDraftVO, FloorMapSummaryVO, MapElement, RoomVO } from '@/api/moozu'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { ROOM_TYPES } from '../common'
import { ELEMENT_TYPES, fitStage, renderFloorMap } from '../mapRender'

defineOptions({ name: 'MoozuFloorMap' })

/**
 * 楼层地图编辑器（Konva.js）：加载草稿或按楼层与包房生成方格草稿 → 拖动包房与地标、编辑文字指引 → 保存草稿（修订号乐观锁）→ 发布。
 * 发布时后端校验每个包房元素都关联本门店本楼层的包房且不重复，并生成员工版与顾客版。
 * TODO 底图上传（平面图照片）、多边形顶点编辑、按位置自动重算文字指引、定位码在画布上摆放（目前用接口维护）。
 */
const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const summaries = ref<FloorMapSummaryVO[]>([])
const floorId = ref<string>()
const draft = ref<FloorMapDraftVO | null>(null)
const floorRooms = ref<RoomVO[]>([])
const selectedId = ref<string>()
const dirty = ref(false)
const busy = ref(false)
const container = ref<HTMLDivElement>()
let stage: Konva.Stage | undefined
let layer: Konva.Layer | undefined

const selected = computed(() => draft.value?.elements.find((e) => e.id === selectedId.value))
const currentSummary = computed(() => summaries.value.find((s) => String(s.floorId) === floorId.value))
const placedRoomIds = computed(
  () => new Set((draft.value?.elements || []).filter((e) => e.roomId).map((e) => String(e.roomId)))
)
const unplacedRooms = computed(() => floorRooms.value.filter((r) => !placedRoomIds.value.has(String(r.id))))

const floorLabel = (f: FloorMapSummaryVO) =>
  `${f.floorName}${f.publishedVersion ? ' · 已发布 v' + f.publishedVersion : ''}${f.hasDraft ? '' : ' · 无草稿'}`

const loadSummaries = async () => {
  summaries.value = await Api.getFloorMapSummary()
  if (!floorId.value && summaries.value.length) floorId.value = String(summaries.value[0].floorId)
}

const loadDraft = async () => {
  if (!floorId.value) return
  selectedId.value = undefined
  dirty.value = false
  const [d, rooms] = await Promise.all([Api.getFloorMapDraft(floorId.value), Api.getRoomList(floorId.value)])
  draft.value = d
  floorRooms.value = rooms
  await draw()
}

const draw = async () => {
  await nextTick()
  if (!draft.value || !container.value) return
  if (!stage) {
    stage = new Konva.Stage({ container: container.value, width: 800, height: 600 })
    layer = new Konva.Layer()
    stage.add(layer)
  }
  const canvas = { width: draft.value.canvasWidth, height: draft.value.canvasHeight }
  fitStage(stage, container.value, canvas)
  renderFloorMap(layer!, canvas, draft.value.elements, {
    draggable: true,
    selectedId: selectedId.value,
    onElementClick: (el) => {
      selectedId.value = el.id
      draw()
    },
    onDragEnd: (el, x, y) => {
      el.x = x
      el.y = y
      selectedId.value = el.id
      touch()
      draw()
    }
  })
}

const touch = () => {
  dirty.value = true
}

const onRoomChange = (roomId?: string) => {
  const room = floorRooms.value.find((r) => String(r.id) === roomId)
  if (selected.value && room) selected.value.label = room.roomNo
  touch()
  draw()
}

watch(selected, () => draw(), { deep: true })
watch(floorId, async (_n, o) => {
  if (o && dirty.value) {
    // 切楼层前提醒保存（不阻断）
    ElMessage.warning('上一楼层有未保存的修改，已丢弃')
  }
  await loadDraft()
})
watch(storeId, async () => {
  floorId.value = undefined
  draft.value = null
  await loadSummaries()
})

const addElement = (type: string) => {
  if (!draft.value) return
  const id = `${type.toLowerCase()}-${Date.now().toString(36)}`
  const el: MapElement = {
    id,
    type,
    shape: 'RECT',
    x: 20,
    y: 20,
    width: type === 'ROOM' ? 140 : 100,
    height: type === 'ROOM' ? 90 : 60,
    rotation: 0,
    label: ELEMENT_TYPES[type]?.label || type,
    staffOnly: false
  }
  if (type === 'ROOM' && unplacedRooms.value.length) {
    el.roomId = String(unplacedRooms.value[0].id)
    el.label = unplacedRooms.value[0].roomNo
  }
  draft.value.elements.push(el)
  selectedId.value = id
  touch()
  draw()
}

const removeSelected = () => {
  if (!draft.value || !selectedId.value) return
  draft.value.elements = draft.value.elements.filter((e) => e.id !== selectedId.value)
  selectedId.value = undefined
  touch()
  draw()
}

/** 只提交后端认识的字段（非包房不能带 roomId / guide） */
const cleanElements = (els: MapElement[]) =>
  els.map((e) => ({
    id: e.id,
    type: e.type,
    shape: e.shape || 'RECT',
    x: Math.round(e.x),
    y: Math.round(e.y),
    width: e.width,
    height: e.height,
    rotation: e.rotation || 0,
    points: e.points,
    label: e.label,
    roomId: e.type === 'ROOM' ? e.roomId || undefined : undefined,
    guide: e.type === 'ROOM' ? e.guide || undefined : undefined,
    staffOnly: !!e.staffOnly,
    staffNote: e.staffNote || undefined
  }))

const doSave = async () => {
  if (!draft.value) return
  busy.value = true
  try {
    const revision = await Api.saveFloorMapDraft({
      floorId: floorId.value!,
      revision: draft.value.revision,
      canvasWidth: draft.value.canvasWidth,
      canvasHeight: draft.value.canvasHeight,
      backgroundUrl: draft.value.backgroundUrl,
      elements: cleanElements(draft.value.elements)
    })
    draft.value.revision = revision
    dirty.value = false
    ElMessage.success(`草稿已保存（修订 ${revision}）`)
    await loadSummaries()
  } finally {
    busy.value = false
  }
}

const doGenerate = async () => {
  if (!floorId.value) return
  const hasDraft = !!draft.value
  if (hasDraft) {
    await ElMessageBox.confirm('该楼层已有草稿，重新生成会覆盖草稿（已发布版本不受影响），继续？', '覆盖确认')
  }
  busy.value = true
  try {
    await Api.generateFloorMapDraft({ floorId: floorId.value, overwrite: hasDraft })
    ElMessage.success('已生成方格草稿')
    await loadSummaries()
    await loadDraft()
  } finally {
    busy.value = false
  }
}

const doPublish = async () => {
  if (!draft.value) return
  if (dirty.value) await doSave()
  busy.value = true
  try {
    const r = await Api.publishFloorMap(floorId.value!)
    ElMessage.success(`已发布 v${r.version}（员工版与顾客版已生成）`)
    if (r.warnings?.length) ElMessage.warning(r.warnings.join('；'))
    await loadSummaries()
    await loadDraft()
  } finally {
    busy.value = false
  }
}

const onResize = () => draw()

onMounted(async () => {
  try {
    await moozuStore.load()
  } catch {
    /* 顶栏会提示 */
  }
  if (storeId.value) await loadSummaries()
  window.addEventListener('resize', onResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  stage?.destroy()
})
</script>

<style scoped>
.moozu-editor {
  width: 100%;
  overflow: auto;
}
</style>
