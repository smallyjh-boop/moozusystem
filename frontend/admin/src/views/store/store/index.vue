<template>
  <ContentWrap>
    <div class="flex items-center mb-12px">
      <span class="font-bold">门店</span>
      <span class="ml-8px text-12px text-gray-500">品牌下我可访问的门店；新开门店用开店向导一次建好楼层、包房和客位</span>
      <el-button
        class="ml-auto"
        type="primary"
        v-hasPermi="['store:store:create']"
        data-testid="store-wizard-open"
        @click="openWizard"
      >
        开店向导
      </el-button>
    </div>
    <div class="flex flex-wrap items-center gap-8px mb-12px">
      <el-input
        v-model="query.keyword"
        clearable
        placeholder="名称 / 编码"
        style="width: 180px"
        data-testid="store-keyword"
        @keyup.enter="load"
        @clear="load"
      />
      <el-select v-model="query.status" clearable placeholder="全部状态" style="width: 120px" @change="load">
        <el-option label="营业" :value="0" />
        <el-option label="停用" :value="1" />
      </el-select>
      <el-select v-model="query.legalEntityId" clearable placeholder="全部经营主体" style="width: 200px" @change="load">
        <el-option v-for="e in entities" :key="e.id" :label="e.name" :value="String(e.id)" />
      </el-select>
      <el-button data-testid="store-search" @click="load">查询</el-button>
      <span class="text-12px text-gray-500">共 {{ list.length }} 家</span>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="store-table">
      <el-table-column label="编码" prop="code" width="110" />
      <el-table-column label="名称" min-width="160">
        <template #default="{ row }">
          {{ row.name }}
          <el-tag v-if="sameId(row.id, moozuStore.currentStoreId)" size="small" class="ml-4px">当前</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag :type="row.status === 0 ? 'success' : 'info'" size="small">
            {{ row.status === 0 ? '营业' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="经营主体" prop="legalEntityName" min-width="150" />
      <el-table-column label="包房" width="90">
        <template #default="{ row }">
          {{ row.roomCount }}<span v-if="row.disabledRoomCount" class="text-gray-400">（停 {{ row.disabledRoomCount }}）</span>
        </template>
      </el-table-column>
      <el-table-column label="客位" prop="seatCount" width="70" />
      <el-table-column label="时区" prop="timezone" width="140" />
      <el-table-column label="币种" prop="currency" width="70" />
      <el-table-column label="营业日切换" width="100">
        <template #default="{ row }">{{ fmtLocalTime(row.businessDayCutover) }}</template>
      </el-table-column>
      <el-table-column label="包房配额" width="90">
        <template #default="{ row }">{{ row.roomQuota ?? '不限' }}</template>
      </el-table-column>
      <el-table-column label="地址" prop="address" min-width="160" />
      <el-table-column label="操作" width="150">
        <template #default="{ row }">
          <el-button link type="primary" @click="switchTo(row.id)">设为当前</el-button>
          <el-button link type="primary" v-hasPermi="['store:store:update']" @click="openEdit(row.id)">修改</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <!-- 修改门店 -->
  <el-dialog v-model="editVisible" title="修改门店" width="560px">
    <el-form v-if="edit" :model="edit" label-width="110px">
      <el-form-item label="名称" required><el-input v-model="edit.name" /></el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="edit.status">
          <el-radio :value="0">营业</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="时区"><el-select v-model="edit.timezone" filterable allow-create>
        <el-option v-for="z in TIMEZONES" :key="z" :label="z" :value="z" />
      </el-select></el-form-item>
      <el-form-item label="营业日切换">
        <el-time-select v-model="edit.businessDayCutover" start="00:00" step="00:30" end="12:00" />
      </el-form-item>
      <el-form-item label="包房配额"><el-input-number v-model="edit.roomQuota" :min="1" /></el-form-item>
      <el-form-item label="房费规则编号"><el-input v-model="edit.roomPricingRuleId" /></el-form-item>
      <el-form-item label="地址"><el-input v-model="edit.address" /></el-form-item>
      <el-form-item label="联系电话"><el-input v-model="edit.contactPhone" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="editVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="saveEdit">保存</el-button>
    </template>
  </el-dialog>

  <!-- 开店向导 -->
  <el-dialog v-model="wizardVisible" title="开店向导" width="860px" :close-on-click-modal="false">
    <el-steps :active="step" finish-status="success" simple class="mb-16px">
      <el-step title="基本信息" />
      <el-step title="楼层与包房" />
      <el-step title="确认" />
    </el-steps>

    <!-- 1. 基本信息 -->
    <el-form v-show="step === 0" :model="w" label-width="120px">
      <el-form-item label="经营主体" required>
        <el-select v-model="w.legalEntityId" placeholder="选择经营主体" data-testid="wizard-entity" style="width: 320px">
          <el-option
            v-for="e in entities"
            :key="e.id"
            :label="e.status === 1 ? e.name + '（已停用）' : e.name"
            :value="String(e.id)"
            :disabled="e.status === 1"
          />
        </el-select>
        <el-button link type="primary" class="ml-8px" @click="quickEntityVisible = true">新建主体</el-button>
      </el-form-item>
      <el-form-item label="门店编码" required>
        <el-input v-model="w.code" maxlength="32" style="width: 200px" data-testid="wizard-code" />
      </el-form-item>
      <el-form-item label="门店名称" required>
        <el-input v-model="w.name" style="width: 320px" data-testid="wizard-name" />
      </el-form-item>
      <el-form-item label="国家 / 时区 / 币种">
        <el-input v-model="w.countryCode" maxlength="2" style="width: 70px" />
        <el-select v-model="w.timezone" filterable allow-create class="ml-8px" style="width: 200px">
          <el-option v-for="z in TIMEZONES" :key="z" :label="z" :value="z" />
        </el-select>
        <el-select v-model="w.currency" class="ml-8px" style="width: 100px">
          <el-option v-for="c in CURRENCIES" :key="c" :label="c" :value="c" />
        </el-select>
      </el-form-item>
      <el-form-item label="营业日切换">
        <el-time-select v-model="w.businessDayCutover" start="00:00" step="00:30" end="12:00" />
        <span class="ml-8px text-12px text-gray-500">切换时刻之前的消费算前一营业日</span>
      </el-form-item>
      <el-form-item label="房号规则">
        <el-input v-model="w.roomNoPattern" style="width: 200px" />
        <span class="ml-8px text-12px text-gray-500">{floor} 楼层号、{seq} 层内序号（两位），如 V{floor}{seq} → V308</span>
      </el-form-item>
      <el-form-item label="包房配额"><el-input-number v-model="w.roomQuota" :min="1" placeholder="不限" /></el-form-item>
      <el-form-item label="地址"><el-input v-model="w.address" /></el-form-item>
      <el-form-item label="联系电话"><el-input v-model="w.contactPhone" style="width: 200px" /></el-form-item>
    </el-form>

    <!-- 2. 楼层与包房 -->
    <div v-show="step === 1">
      <div v-for="(f, fi) in w.floors" :key="fi" class="moozu-floor" :data-testid="'wizard-floor-' + fi">
        <div class="flex items-center gap-8px mb-8px">
          <span>楼层号</span>
          <el-input-number v-model="f.floorNo" :min="-5" :max="200" size="small" />
          <span>名称</span>
          <el-input v-model="f.name" size="small" style="width: 140px" :placeholder="f.floorNo + 'F'" />
          <el-button link type="danger" class="ml-auto" @click="w.floors.splice(fi, 1)">删除楼层</el-button>
        </div>
        <div v-for="(g, gi) in f.roomGroups" :key="gi" class="flex items-center gap-8px mb-6px pl-16px">
          <el-select v-model="g.roomType" size="small" style="width: 150px" :data-testid="`wizard-type-${fi}-${gi}`">
            <el-option v-for="(l, v) in ROOM_TYPES" :key="v" :label="l" :value="v" />
          </el-select>
          <span>数量</span>
          <el-input-number v-model="g.count" :min="1" :max="200" size="small" :data-testid="`wizard-count-${fi}-${gi}`" />
          <span>每间客位</span>
          <el-input-number v-model="g.seatCount" :min="0" :max="20" size="small" placeholder="默认" />
          <el-button link type="danger" @click="f.roomGroups.splice(gi, 1)">移除</el-button>
        </div>
        <el-button link type="primary" class="pl-16px" @click="f.roomGroups.push({ roomType: 'KTV_MEDIUM', count: 1 })">
          + 加一组房型
        </el-button>
      </div>
      <el-button data-testid="wizard-add-floor" @click="addFloor">+ 添加楼层</el-button>
      <div class="text-12px text-gray-500 mt-8px">客位留空按房型默认：足疗房、K歌+足疗房 2 位，K歌包房 0 位</div>
    </div>

    <!-- 3. 确认 -->
    <div v-show="step === 2" data-testid="wizard-summary">
      <el-descriptions :column="2" border>
        <el-descriptions-item label="门店">{{ w.code }} · {{ w.name }}</el-descriptions-item>
        <el-descriptions-item label="主体">{{ entities.find((e) => sameId(e.id, w.legalEntityId))?.name }}</el-descriptions-item>
        <el-descriptions-item label="时区 / 币种">{{ w.timezone }} / {{ w.currency }}</el-descriptions-item>
        <el-descriptions-item label="营业日切换">{{ w.businessDayCutover }}</el-descriptions-item>
        <el-descriptions-item label="楼层数">{{ w.floors.length }}</el-descriptions-item>
        <el-descriptions-item label="包房总数">{{ totalRooms }}</el-descriptions-item>
      </el-descriptions>
      <el-table :data="previewRows" size="small" class="mt-12px" max-height="300">
        <el-table-column label="楼层" prop="floor" width="100" />
        <el-table-column label="房型" prop="type" />
        <el-table-column label="数量" prop="count" width="80" />
        <el-table-column label="房号示例" prop="sample" />
      </el-table>
    </div>

    <template #footer>
      <el-button v-if="step > 0" @click="step--">上一步</el-button>
      <el-button v-if="step < 2" type="primary" data-testid="wizard-next" @click="next">下一步</el-button>
      <el-button v-else type="primary" :loading="saving" data-testid="wizard-submit" @click="submitWizard">
        开店
      </el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="quickEntityVisible" title="新建经营主体" width="420px" append-to-body>
    <el-input v-model="quickEntityName" placeholder="主体名称" data-testid="wizard-entity-name" />
    <template #footer>
      <el-button @click="quickEntityVisible = false">取消</el-button>
      <el-button type="primary" data-testid="wizard-entity-save" @click="createEntity">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import * as StoreApi from '@/api/moozu/storeBase'
import type { LegalEntityVO, StoreBrandVO, StoreSetupReq, StoreUpdateReq } from '@/api/moozu/storeBase'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { ROOM_TYPES, FormError, fmtLocalTime, runSafe, sameId } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'StoreStore' })

const TIMEZONES = ['Asia/Shanghai', 'Asia/Hong_Kong', 'Asia/Bangkok', 'Asia/Singapore', 'Asia/Kuala_Lumpur', 'Asia/Ho_Chi_Minh', 'Asia/Jakarta', 'Asia/Tokyo']
const CURRENCIES = ['CNY', 'HKD', 'THB', 'SGD', 'MYR', 'VND', 'IDR', 'USD']

const moozuStore = useMoozuStore()
const loading = ref(false)
const saving = ref(false)
const entities = ref<LegalEntityVO[]>([])
const list = ref<StoreBrandVO[]>([])
const query = ref<{ keyword?: string; status?: number; legalEntityId?: string }>({})

const load = async () => {
  loading.value = true
  try {
    // 品牌门店列表（按可访问门店过滤，附包房 / 客位统计）；同时刷新顶栏门店切换
    const q = query.value
    const [stores] = await Promise.all([
      StoreApi.getBrandStoreList({
        keyword: q.keyword?.trim() || undefined,
        status: q.status ?? undefined,
        legalEntityId: q.legalEntityId || undefined
      }),
      moozuStore.load(true)
    ])
    list.value = stores
  } catch {
    // 无门店权限
    list.value = []
  } finally {
    loading.value = false
  }
}

const switchTo = (id: string) => {
  moozuStore.select(String(id))
  ElMessage.success('已切换当前门店')
}

// ==================== 修改 ====================
const editVisible = ref(false)
const edit = ref<StoreUpdateReq & { businessDayCutover?: string }>()
const openEdit = async (id: string) => {
  const s = await runSafe(() => StoreApi.getStore(id))
  if (!s) return
  edit.value = {
    id: s.id,
    name: s.name,
    status: s.status,
    timezone: s.timezone,
    businessDayCutover: fmtLocalTime(s.businessDayCutover),
    roomQuota: s.roomQuota,
    roomPricingRuleId: s.roomPricingRuleId,
    address: s.address,
    contactPhone: s.contactPhone
  }
  editVisible.value = true
}
const saveEdit = async () => {
  if (!edit.value) return
  saving.value = true
  const e = edit.value
  const ok = await runSafe(
    () =>
      StoreApi.updateStore({
        ...e,
        businessDayCutover: e.businessDayCutover ? e.businessDayCutover + ':00' : undefined,
        roomQuota: e.roomQuota || undefined
      }),
    '已保存'
  )
  saving.value = false
  if (ok !== undefined) {
    editVisible.value = false
    await load()
  }
}

// ==================== 开店向导 ====================
interface WizardForm extends Omit<StoreSetupReq, 'floors'> {
  floors: { floorNo: number; name?: string; roomGroups: { roomType: string; count: number; seatCount?: number }[] }[]
}
const wizardVisible = ref(false)
const step = ref(0)
const newWizard = (): WizardForm => ({
  legalEntityId: '',
  code: '',
  name: '',
  countryCode: 'CN',
  timezone: 'Asia/Shanghai',
  currency: 'CNY',
  businessDayCutover: '06:00',
  roomNoPattern: 'V{floor}{seq}',
  floors: [{ floorNo: 1, roomGroups: [{ roomType: 'KTV_MEDIUM', count: 4 }] }]
})
const w = ref<WizardForm>(newWizard())
const quickEntityVisible = ref(false)
const quickEntityName = ref('')

const loadEntities = async () => {
  try {
    entities.value = await StoreApi.getLegalEntityList()
  } catch {
    entities.value = []
  }
}

const openWizard = async () => {
  w.value = newWizard()
  step.value = 0
  wizardVisible.value = true
  await loadEntities()
  if (entities.value.length === 1) w.value.legalEntityId = String(entities.value[0].id)
}

const createEntity = async () => {
  const name = quickEntityName.value.trim()
  if (!name) return
  const id = await runSafe(() => StoreApi.saveLegalEntity({ name, entityType: 1, countryCode: w.value.countryCode || 'CN' }))
  if (id === undefined) return
  quickEntityVisible.value = false
  quickEntityName.value = ''
  await loadEntities()
  w.value.legalEntityId = String(id)
}

const addFloor = () => {
  const max = w.value.floors.reduce((m, f) => Math.max(m, f.floorNo), 0)
  w.value.floors.push({ floorNo: max + 1, roomGroups: [{ roomType: 'KTV_MEDIUM', count: 1 }] })
}

const totalRooms = computed(() =>
  w.value.floors.reduce((sum, f) => sum + f.roomGroups.reduce((s, g) => s + (g.count || 0), 0), 0)
)
const previewRows = computed(() => {
  const rows: { floor: string; type: string; count: number; sample: string }[] = []
  for (const f of w.value.floors) {
    let seq = 0
    for (const g of f.roomGroups) {
      const first = seq + 1
      seq += g.count || 0
      const no = (n: number) =>
        (w.value.roomNoPattern || 'V{floor}{seq}').replace('{floor}', String(f.floorNo)).replace('{seq}', String(n).padStart(2, '0'))
      rows.push({
        floor: f.name || f.floorNo + 'F',
        type: ROOM_TYPES[g.roomType] || g.roomType,
        count: g.count,
        sample: g.count > 1 ? `${no(first)} … ${no(seq)}` : no(first)
      })
    }
  }
  return rows
})

const validateStep = (s: number) => {
  if (s === 0) {
    if (!w.value.legalEntityId) throw new FormError('请选择经营主体')
    if (!w.value.code.trim()) throw new FormError('请填写门店编码')
    if (!w.value.name.trim()) throw new FormError('请填写门店名称')
  }
  if (s === 1) {
    if (w.value.floors.length === 0) throw new FormError('至少一层')
    const nos = w.value.floors.map((f) => f.floorNo)
    if (new Set(nos).size !== nos.length) throw new FormError('楼层号重复')
    if (w.value.floors.some((f) => f.roomGroups.length === 0)) throw new FormError('每层至少一组包房')
  }
}

const next = async () => {
  await runSafe(async () => {
    validateStep(step.value)
    step.value++
  })
}

const submitWizard = async () => {
  saving.value = true
  const v = w.value
  const id = await runSafe(
    () =>
      StoreApi.setupStore({
        ...v,
        code: v.code.trim(),
        name: v.name.trim(),
        businessDayCutover: v.businessDayCutover ? v.businessDayCutover + ':00' : undefined,
        roomQuota: v.roomQuota || undefined,
        floors: v.floors.map((f) => ({
          floorNo: f.floorNo,
          name: f.name || undefined,
          roomGroups: f.roomGroups.map((g) => ({
            roomType: g.roomType,
            count: g.count,
            seatCount: g.seatCount === null ? undefined : g.seatCount
          }))
        }))
      }),
    '开店成功'
  )
  saving.value = false
  if (id === undefined) return
  wizardVisible.value = false
  await load()
  // 还没有当前门店时，自动选中新门店
  if (!moozuStore.currentStoreId || moozuStore.stores.length === 1) moozuStore.select(String(id))
}

onMounted(() => {
  load()
  loadEntities()
})
</script>

<style scoped>
.moozu-floor {
  padding: 10px;
  margin-bottom: 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
}
</style>
