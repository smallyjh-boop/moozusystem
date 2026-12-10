<template>
  <ContentWrap>
    <el-empty v-if="!storeId" description="请先在顶栏选择门店（还没有门店：到「门店」用开店向导开店）" />
    <el-tabs v-else v-model="tab">
      <!-- 楼层 -->
      <el-tab-pane label="楼层" name="floor">
        <el-alert
          type="info"
          :closable="false"
          class="mb-12px"
          title="楼层在开店向导中创建；后端暂未提供楼层新增 / 修改接口，需要加层时请联系平台"
        />
        <el-table :data="floors" data-testid="floor-table">
          <el-table-column label="楼层号" prop="floorNo" width="100" />
          <el-table-column label="名称" prop="name" />
          <el-table-column label="包房数" width="100">
            <template #default="{ row }">{{ rooms.filter((r) => sameId(r.floorId, row.id)).length }}</template>
          </el-table-column>
          <el-table-column label="客位数" width="100">
            <template #default="{ row }">
              {{ rooms.filter((r) => sameId(r.floorId, row.id)).reduce((s, r) => s + (r.seatCount || 0), 0) }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{ row }">
              <el-button link type="primary" @click="filterFloor = String(row.id); tab = 'room'">看包房</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 包房 -->
      <el-tab-pane label="包房" name="room">
        <div class="flex flex-wrap items-center gap-8px mb-12px">
          <el-select v-model="filterFloor" clearable placeholder="全部楼层" style="width: 140px">
            <el-option v-for="f in floors" :key="f.id" :label="f.name || f.floorNo + 'F'" :value="String(f.id)" />
          </el-select>
          <el-select v-model="filterType" clearable placeholder="全部房型" style="width: 140px">
            <el-option v-for="(l, v) in ROOM_TYPES" :key="v" :label="l" :value="v" />
          </el-select>
          <span class="text-12px text-gray-500">共 {{ shownRooms.length }} 间，已选 {{ selected.length }} 间</span>
          <div class="ml-auto flex gap-8px">
            <el-button v-hasPermi="['store:room:update']" :disabled="!selected.length" @click="batchStatus(0)">批量启用</el-button>
            <el-button v-hasPermi="['store:room:update']" :disabled="!selected.length" @click="batchStatus(1)">批量停用</el-button>
            <el-button v-hasPermi="['store:room:create']" @click="openForm()">新增包房</el-button>
            <el-button type="primary" v-hasPermi="['store:room:create']" data-testid="room-batch-open" @click="openBatch">
              批量新增
            </el-button>
          </div>
        </div>
        <el-table :data="shownRooms" data-testid="room-table" @selection-change="(v: RoomVO[]) => (selected = v)">
          <el-table-column type="selection" width="40" />
          <el-table-column label="房号" prop="roomNo" width="100" />
          <el-table-column label="名称" prop="name" />
          <el-table-column label="楼层" width="90">
            <template #default="{ row }">{{ floorName(row.floorId) }}</template>
          </el-table-column>
          <el-table-column label="房型" width="120">
            <template #default="{ row }">{{ ROOM_TYPES[row.roomType] || row.roomType }}</template>
          </el-table-column>
          <el-table-column label="客位" prop="seatCount" width="70" />
          <el-table-column label="状态" width="80">
            <template #default="{ row }">
              <el-tag :type="row.status === 0 ? 'success' : 'info'" size="small">{{ row.status === 0 ? '正常' : '停用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="130">
            <template #default="{ row }">
              <el-button link type="primary" v-hasPermi="['store:room:update']" @click="openForm(row)">修改</el-button>
              <el-button link type="danger" v-hasPermi="['store:room:delete']" @click="remove(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <!-- 客位 -->
      <el-tab-pane label="客位" name="seat">
        <el-alert
          type="info"
          :closable="false"
          class="mb-12px"
          title="客位（足疗床位）在新增包房时按客位数自动生成 1…N 号床，派钟时按客位选择。后端暂未提供客位增删改接口（修改包房不改客位数）"
        />
        <el-table :data="rooms" data-testid="seat-table">
          <el-table-column label="房号" prop="roomNo" width="100" />
          <el-table-column label="楼层" width="90">
            <template #default="{ row }">{{ floorName(row.floorId) }}</template>
          </el-table-column>
          <el-table-column label="房型" width="130">
            <template #default="{ row }">{{ ROOM_TYPES[row.roomType] || row.roomType }}</template>
          </el-table-column>
          <el-table-column label="客位">
            <template #default="{ row }">
              <el-tag v-for="n in row.seatCount || 0" :key="n" size="small" class="mr-4px">{{ n }}号床</el-tag>
              <span v-if="!row.seatCount" class="text-gray-400">无客位</span>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <!-- 新增 / 修改 -->
  <el-dialog v-model="formVisible" :title="form.id ? '修改包房' : '新增包房'" width="480px">
    <el-form :model="form" label-width="90px">
      <el-form-item label="楼层" required>
        <el-select v-model="form.floorId">
          <el-option v-for="f in floors" :key="f.id" :label="f.name || f.floorNo + 'F'" :value="String(f.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="房号" required><el-input v-model="form.roomNo" /></el-form-item>
      <el-form-item label="名称"><el-input v-model="form.name" /></el-form-item>
      <el-form-item label="房型" required>
        <el-select v-model="form.roomType">
          <el-option v-for="(l, v) in ROOM_TYPES" :key="v" :label="l" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="客位数">
        <el-input-number v-model="form.seatCount" :min="0" :max="20" :disabled="!!form.id" />
        <span v-if="form.id" class="ml-8px text-12px text-gray-500">客位数只在新增时生效</span>
      </el-form-item>
      <el-form-item label="排序"><el-input-number v-model="form.sort" :min="0" /></el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">正常</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="saveForm">保存</el-button>
    </template>
  </el-dialog>

  <!-- 批量新增 -->
  <el-dialog v-model="batchVisible" title="批量新增包房" width="520px">
    <el-form :model="batch" label-width="100px">
      <el-form-item label="楼层" required>
        <el-select v-model="batch.floorId" data-testid="batch-floor">
          <el-option v-for="f in floors" :key="f.id" :label="f.name || f.floorNo + 'F'" :value="String(f.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="房型" required>
        <el-select v-model="batch.roomType">
          <el-option v-for="(l, v) in ROOM_TYPES" :key="v" :label="l" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="房号前缀"><el-input v-model="batch.prefix" style="width: 120px" /></el-form-item>
      <el-form-item label="起始序号"><el-input-number v-model="batch.start" :min="1" /></el-form-item>
      <el-form-item label="数量"><el-input-number v-model="batch.count" :min="1" :max="100" data-testid="batch-count" /></el-form-item>
      <el-form-item label="每间客位"><el-input-number v-model="batch.seatCount" :min="0" :max="20" placeholder="房型默认" /></el-form-item>
      <el-form-item label="房号预览">
        <span class="text-13px">{{ batchNos.slice(0, 6).join('、') }}{{ batchNos.length > 6 ? ' …' : '' }}</span>
      </el-form-item>
    </el-form>
    <el-progress v-if="batchProgress.total" :percentage="Math.round((batchProgress.done / batchProgress.total) * 100)" />
    <template #footer>
      <el-button @click="batchVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="batch-confirm" @click="saveBatch">新增</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as StoreApi from '@/api/moozu/storeBase'
import type { FloorVO, RoomVO } from '@/api/moozu/storeBase'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { ROOM_TYPES, FormError, runSafe, sameId } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'StoreRoom' })

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const tab = ref('room')
const floors = ref<FloorVO[]>([])
const rooms = ref<RoomVO[]>([])
const filterFloor = ref<string>()
const filterType = ref<string>()
const selected = ref<RoomVO[]>([])
const saving = ref(false)

const shownRooms = computed(() =>
  rooms.value.filter(
    (r) => (!filterFloor.value || sameId(r.floorId, filterFloor.value)) && (!filterType.value || r.roomType === filterType.value)
  )
)
const floorName = (id: any) => {
  const f = floors.value.find((x) => sameId(x.id, id))
  return f ? f.name || f.floorNo + 'F' : '-'
}

const load = async () => {
  if (!storeId.value) return
  try {
    const [f, r] = await Promise.all([StoreApi.getFloorList(), StoreApi.getRoomList()])
    floors.value = f
    rooms.value = r
  } catch {
    floors.value = []
    rooms.value = []
  }
}

// ==================== 单个 ====================
const formVisible = ref(false)
const form = ref<RoomVO>({ floorId: '', roomNo: '', roomType: 'KTV_MEDIUM', seatCount: undefined, status: 0, sort: 0 })
const openForm = (row?: RoomVO) => {
  form.value = row
    ? { ...row, floorId: String(row.floorId) }
    : { floorId: filterFloor.value || (floors.value[0] ? String(floors.value[0].id) : ''), roomNo: '', roomType: 'KTV_MEDIUM', seatCount: undefined, status: 0, sort: 0 }
  formVisible.value = true
}
const saveForm = async () => {
  saving.value = true
  const ok = await runSafe(async () => {
    if (!form.value.floorId || !form.value.roomNo.trim()) throw new FormError('楼层和房号必填')
    return form.value.id ? StoreApi.updateRoom(form.value) : StoreApi.createRoom(form.value)
  }, '已保存')
  saving.value = false
  if (ok !== undefined) {
    formVisible.value = false
    await load()
  }
}
const remove = async (row: RoomVO) => {
  const ok = await runSafe(async () => {
    await ElMessageBox.confirm(`删除包房 ${row.roomNo}？有在台会话、楼层地图引用时后端会拒绝`, '确认')
    return StoreApi.deleteRoom(row.id!)
  }, '已删除')
  if (ok !== undefined) await load()
}

const batchStatus = async (status: number) => {
  let done = 0
  for (const r of selected.value) {
    if (r.status === status) continue
    const ok = await runSafe(() => StoreApi.updateRoom({ ...r, status }))
    if (ok !== undefined) done++
  }
  ElMessage.success(`已更新 ${done} 间`)
  await load()
}

// ==================== 批量新增 ====================
const batchVisible = ref(false)
const batch = reactive({ floorId: '', roomType: 'KTV_MEDIUM', prefix: 'V', start: 1, count: 4, seatCount: undefined as number | undefined })
const batchProgress = reactive({ done: 0, total: 0 })
const batchNos = computed(() => {
  const f = floors.value.find((x) => sameId(x.id, batch.floorId))
  const list: string[] = []
  for (let i = 0; i < batch.count; i++) {
    list.push(`${batch.prefix}${f ? f.floorNo : ''}${String(batch.start + i).padStart(2, '0')}`)
  }
  return list
})
const openBatch = () => {
  batch.floorId = filterFloor.value || (floors.value[0] ? String(floors.value[0].id) : '')
  // 起始序号默认接在该层现有房号后面
  batch.start = rooms.value.filter((r) => sameId(r.floorId, batch.floorId)).length + 1
  batchProgress.done = 0
  batchProgress.total = 0
  batchVisible.value = true
}
watch(
  () => batch.floorId,
  (id) => (batch.start = rooms.value.filter((r) => sameId(r.floorId, id)).length + 1)
)
const saveBatch = async () => {
  if (!batch.floorId) return ElMessage.error('请选择楼层')
  const existing = new Set(rooms.value.map((r) => r.roomNo))
  const dup = batchNos.value.filter((n) => existing.has(n))
  if (dup.length) return ElMessage.error('房号已存在：' + dup.join('、'))
  saving.value = true
  batchProgress.total = batchNos.value.length
  batchProgress.done = 0
  let failed = 0
  // 后端只有单间新增接口：逐间提交，失败的继续下一间
  for (const roomNo of batchNos.value) {
    const ok = await runSafe(() =>
      StoreApi.createRoom({ floorId: batch.floorId, roomNo, roomType: batch.roomType, seatCount: batch.seatCount, status: 0, sort: 0 })
    )
    if (ok === undefined) failed++
    batchProgress.done++
  }
  saving.value = false
  if (failed) ElMessage.warning(`新增 ${batchProgress.total - failed} 间，失败 ${failed} 间`)
  else ElMessage.success(`已新增 ${batchProgress.total} 间`)
  batchVisible.value = false
  await load()
}

onMounted(load)
</script>
