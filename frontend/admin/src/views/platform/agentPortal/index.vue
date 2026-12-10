<template>
  <ContentWrap>
    <div class="font-bold mb-8px">名下品牌</div>
    <el-table
      :data="brands"
      size="small"
      data-testid="agent-portal-brands"
      empty-text="当前账号没有绑定代理商或名下没有品牌"
    >
      <el-table-column label="品牌" prop="brandName" min-width="140" />
      <el-table-column label="订阅状态" width="100">
        <template #default="{ row }">{{ statusLabel(row.subscriptionStatus) }}</template>
      </el-table-column>
      <el-table-column label="付费至" width="170">
        <template #default="{ row }">{{ fmtTime(row.paidUntilUtc) }}</template>
      </el-table-column>
      <el-table-column label="门店" prop="storeCount" width="70" />
      <el-table-column label="包房" prop="roomCount" width="70" />
      <el-table-column label="在线门店" prop="onlineStoreCount" width="90" />
      <el-table-column label="今日营业额" min-width="140">
        <template #default="{ row }">
          <span v-for="(v, c) in row.todayRevenue || {}" :key="c" class="mr-8px">{{
            fmtMoney(v, String(c))
          }}</span>
        </template>
      </el-table-column>
      <el-table-column label="实施" width="100" fixed="right">
        <template #default="{ row }">
          <el-button
            v-hasPermi="['platform:agent-portal:implement']"
            link
            type="primary"
            data-testid="agent-portal-open-store"
            @click="openSetup(row)"
            >为其开店</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <div class="font-bold mt-16px mb-8px">我的分成</div>
    <el-table :data="commissions" size="small">
      <el-table-column label="品牌" prop="brandTenantId" width="110" />
      <el-table-column label="平台账单" prop="billId" min-width="170" />
      <el-table-column label="账单金额" width="110">
        <template #default="{ row }">{{ fmtMoney(row.billAmount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="比例" width="80">
        <template #default="{ row }">{{ fmtBps(row.commissionBps) }}</template>
      </el-table-column>
      <el-table-column label="分成" width="110">
        <template #default="{ row }">{{ fmtMoney(row.commissionAmount, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">{{ statusLabel(row.status) }}</template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <!-- 实施：为名下品牌开店（品牌的门店配额照常生效） -->
  <el-dialog
    v-model="setupVisible"
    :title="'为「' + (setupBrand?.brandName || '') + '」开店'"
    width="820px"
    :close-on-click-modal="false"
  >
    <el-form :model="w" label-width="120px" data-testid="agent-setup-form">
      <el-form-item label="经营主体" required>
        <el-select v-model="w.legalEntityId" placeholder="选择经营主体" style="width: 320px" data-testid="agent-setup-entity">
          <el-option
            v-for="e in entities"
            :key="e.id"
            :label="e.status === 1 ? e.name + '（已停用）' : e.name"
            :value="String(e.id)"
            :disabled="e.status === 1"
          />
        </el-select>
        <el-button link type="primary" class="ml-8px" @click="entityVisible = true">登记新主体</el-button>
      </el-form-item>
      <el-form-item label="门店编码" required>
        <el-input v-model="w.code" maxlength="32" style="width: 200px" data-testid="agent-setup-code" />
      </el-form-item>
      <el-form-item label="门店名称" required>
        <el-input v-model="w.name" style="width: 320px" data-testid="agent-setup-name" />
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
      </el-form-item>
      <el-form-item label="房号规则">
        <el-input v-model="w.roomNoPattern" style="width: 200px" />
        <span class="ml-8px text-12px text-gray-500">{floor} 楼层号、{seq} 层内序号（两位）</span>
      </el-form-item>
      <el-form-item label="地址"><el-input v-model="w.address" /></el-form-item>
      <el-form-item label="联系电话"><el-input v-model="w.contactPhone" style="width: 200px" /></el-form-item>
      <el-form-item label="楼层与包房">
        <div class="w-full">
          <div v-for="(f, fi) in w.floors" :key="fi" class="mb-8px">
            <div class="flex items-center gap-8px mb-4px">
              <span>楼层号</span>
              <el-input-number v-model="f.floorNo" :min="-5" :max="200" size="small" />
              <el-input v-model="f.name" size="small" style="width: 120px" :placeholder="f.floorNo + 'F'" />
              <el-button link type="danger" @click="w.floors.splice(fi, 1)">删除楼层</el-button>
            </div>
            <div v-for="(g, gi) in f.roomGroups" :key="gi" class="flex items-center gap-8px mb-4px pl-16px">
              <el-select v-model="g.roomType" size="small" style="width: 150px">
                <el-option v-for="(l, v) in ROOM_TYPES" :key="v" :label="l" :value="v" />
              </el-select>
              <span>数量</span>
              <el-input-number v-model="g.count" :min="1" :max="200" size="small" />
              <span>每间客位</span>
              <el-input-number v-model="g.seatCount" :min="0" :max="20" size="small" placeholder="默认" />
              <el-button link type="danger" @click="f.roomGroups.splice(gi, 1)">移除</el-button>
            </div>
            <el-button
              link
              type="primary"
              class="pl-16px"
              @click="f.roomGroups.push({ roomType: 'KTV_MEDIUM', count: 1 })"
              >+ 加一组房型</el-button
            >
          </div>
          <el-button size="small" @click="addFloor">+ 添加楼层</el-button>
          <span class="ml-8px text-12px text-gray-500">共 {{ totalRooms }} 间；客位留空按房型默认</span>
        </div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="setupVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="agent-setup-submit" @click="submitSetup">开店</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="entityVisible" title="登记经营主体" width="460px" append-to-body>
    <el-form :model="entity" label-width="100px">
      <el-form-item label="主体名称" required>
        <el-input v-model="entity.name" data-testid="agent-entity-name" />
      </el-form-item>
      <el-form-item label="主体类型">
        <el-radio-group v-model="entity.entityType">
          <el-radio :value="1">企业</el-radio>
          <el-radio :value="2">个体工商户</el-radio>
          <el-radio :value="3">境外主体</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="统一信用代码"><el-input v-model="entity.creditCode" /></el-form-item>
      <el-form-item label="国家代码">
        <el-input v-model="entity.countryCode" maxlength="2" style="width: 80px" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="entityVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="agent-entity-save" @click="createEntity">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref } from 'vue'
import * as PlatformApi from '@/api/moozu/platform'
import type { AgentCommissionVO } from '@/api/moozu/platform'
import { ROOM_TYPES, fmtMoney } from '@/views/moozu/common'
import { FormError, runSafe } from '@/views/moozu/adminHelpers'
import { fmtBps, fmtTime, statusLabel } from '@/views/moozu/backoffice/labels'

defineOptions({ name: 'PlatformAgentPortal' })

const TIMEZONES = [
  'Asia/Shanghai',
  'Asia/Hong_Kong',
  'Asia/Bangkok',
  'Asia/Singapore',
  'Asia/Kuala_Lumpur',
  'Asia/Ho_Chi_Minh',
  'Asia/Jakarta',
  'Asia/Tokyo'
]
const CURRENCIES = ['CNY', 'HKD', 'THB', 'SGD', 'MYR', 'VND', 'IDR', 'USD']

const brands = ref<any[]>([])
const commissions = ref<AgentCommissionVO[]>([])

const loadBrands = async () => {
  // 非代理商账号调用会被后端拒绝（全局提示），这里各自容错
  brands.value = await PlatformApi.listAgentPortalBrands().catch(() => [])
}

onMounted(async () => {
  await loadBrands()
  commissions.value = await PlatformApi.listAgentPortalCommissions().catch(() => [])
})

// ==================== 实施：为名下品牌开店 ====================

interface SetupForm {
  legalEntityId: string
  code: string
  name: string
  countryCode: string
  timezone: string
  currency: string
  businessDayCutover: string
  roomNoPattern: string
  address?: string
  contactPhone?: string
  floors: {
    floorNo: number
    name?: string
    roomGroups: { roomType: string; count: number; seatCount?: number }[]
  }[]
}
const newForm = (): SetupForm => ({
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
const setupVisible = ref(false)
const setupBrand = ref<any>()
const saving = ref(false)
const w = ref<SetupForm>(newForm())
const entities = ref<{ id: string; name: string; status?: number }[]>([])
const entityVisible = ref(false)
const entity = ref({ name: '', entityType: 1, creditCode: '', countryCode: 'CN' })
const totalRooms = computed(() =>
  w.value.floors.reduce((sum, f) => sum + f.roomGroups.reduce((s, g) => s + (g.count || 0), 0), 0)
)

const loadEntities = async () => {
  entities.value = await PlatformApi.listAgentPortalLegalEntities(setupBrand.value.brandTenantId).catch(
    () => []
  )
}

const openSetup = async (brand: any) => {
  setupBrand.value = brand
  w.value = newForm()
  setupVisible.value = true
  await loadEntities()
  const usable = entities.value.filter((e) => e.status !== 1)
  if (usable.length === 1) w.value.legalEntityId = String(usable[0].id)
}

const createEntity = async () => {
  const e = entity.value
  saving.value = true
  const id = await runSafe(async () => {
    if (!e.name.trim()) throw new FormError('请填写主体名称')
    return PlatformApi.agentPortalSaveLegalEntity({
      brandTenantId: setupBrand.value.brandTenantId,
      entity: {
        name: e.name.trim(),
        entityType: e.entityType,
        creditCode: e.creditCode.trim() || undefined,
        countryCode: (e.countryCode || 'CN').toUpperCase()
      }
    })
  }, '已登记')
  saving.value = false
  if (id === undefined) return
  entityVisible.value = false
  entity.value = { name: '', entityType: 1, creditCode: '', countryCode: 'CN' }
  await loadEntities()
  w.value.legalEntityId = String(id)
}

const addFloor = () => {
  const max = w.value.floors.reduce((m, f) => Math.max(m, f.floorNo), 0)
  w.value.floors.push({ floorNo: max + 1, roomGroups: [{ roomType: 'KTV_MEDIUM', count: 1 }] })
}

const submitSetup = async () => {
  const v = w.value
  saving.value = true
  const id = await runSafe(async () => {
    if (!v.legalEntityId) throw new FormError('请选择经营主体')
    if (!v.code.trim()) throw new FormError('请填写门店编码')
    if (!v.name.trim()) throw new FormError('请填写门店名称')
    if (v.floors.length === 0) throw new FormError('至少一层')
    const nos = v.floors.map((f) => f.floorNo)
    if (new Set(nos).size !== nos.length) throw new FormError('楼层号重复')
    if (v.floors.some((f) => f.roomGroups.length === 0)) throw new FormError('每层至少一组包房')
    return PlatformApi.agentPortalSetupStore({
      brandTenantId: setupBrand.value.brandTenantId,
      setup: {
        ...v,
        code: v.code.trim(),
        name: v.name.trim(),
        countryCode: (v.countryCode || 'CN').toUpperCase(),
        businessDayCutover: v.businessDayCutover ? v.businessDayCutover + ':00' : undefined,
        address: v.address || undefined,
        contactPhone: v.contactPhone || undefined,
        floors: v.floors.map((f) => ({
          floorNo: f.floorNo,
          name: f.name || undefined,
          roomGroups: f.roomGroups.map((g) => ({
            roomType: g.roomType,
            count: g.count,
            seatCount: g.seatCount === null ? undefined : g.seatCount
          }))
        }))
      }
    })
  }, '门店已开通')
  saving.value = false
  if (id === undefined) return
  setupVisible.value = false
  await loadBrands()
}
</script>
