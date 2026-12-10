<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <span class="font-bold">次卡卡种</span>
      <span class="text-12px text-gray-500">
        一个次数池为次卡，多个次数池为套餐卡；次数池可按编号选商品 / 服务项目（优先匹配），也可填名称（兼容老明细、"*" 为任意）。已售出的卡按购卡时快照，不受修改影响
      </span>
      <el-button class="ml-auto" type="primary" v-hasPermi="['member:card-type:update']" data-testid="cardtype-add" @click="openForm()">
        新增卡种
      </el-button>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="cardtype-table">
      <el-table-column label="编码" prop="code" width="110" />
      <el-table-column label="名称" prop="name" min-width="140" />
      <el-table-column label="类型" width="90">
        <template #default="{ row }">{{ row.cardKind === 'PACKAGE' ? '套餐卡' : '次卡' }}</template>
      </el-table-column>
      <el-table-column label="次数池" min-width="220">
        <template #default="{ row }">
          <div v-for="(e, i) in entriesOf(row)" :key="i" class="text-13px">
            {{ entryLabel(e) }} × {{ e.times }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="有效期" width="90">
        <template #default="{ row }">{{ row.validDays }} 天</template>
      </el-table-column>
      <el-table-column label="售价" width="100">
        <template #default="{ row }">{{ fmtMoney(row.price, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="适用门店" min-width="120">
        <template #default="{ row }">{{ storeNames(row.storeIds) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="70">
        <template #default="{ row }">
          <el-tag size="small" :type="row.status === 0 ? 'success' : 'info'">{{ row.status === 0 ? '在售' : '停售' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="80">
        <template #default="{ row }">
          <el-button link type="primary" v-hasPermi="['member:card-type:update']" @click="openForm(row)">修改</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="formVisible" :title="editing ? '修改卡种' : '新增卡种'" width="760px">
    <el-form :model="form" label-width="90px">
      <el-form-item label="编码" required>
        <el-input v-model="form.code" :disabled="editing" maxlength="32" style="width: 160px" data-testid="cardtype-code" />
      </el-form-item>
      <el-form-item label="名称" required><el-input v-model="form.name" data-testid="cardtype-name" /></el-form-item>
      <el-form-item label="次数池" required>
        <div class="w-full">
          <div v-for="(e, i) in form.entries" :key="i" class="moozu-pool mb-8px">
            <div class="flex items-center gap-6px mb-4px">
              <span class="w-60px text-12px text-gray-500">按编号</span>
              <el-select
                v-model="e.refKeys"
                multiple
                filterable
                placeholder="选商品 / 服务项目（按编号匹配，优先）"
                style="width: 420px"
                :data-testid="'cardtype-refs-' + i"
              >
                <el-option-group v-for="g in refGroups" :key="g.label" :label="g.label">
                  <el-option v-for="o in g.options" :key="o.key" :label="o.label" :value="o.key" />
                </el-option-group>
              </el-select>
            </div>
            <div class="flex items-center gap-6px">
              <span class="w-60px text-12px text-gray-500">按名称</span>
              <el-select
                v-model="e.items"
                multiple
                filterable
                allow-create
                default-first-option
                placeholder="明细名称（可多个，* 为任意）"
                style="width: 300px"
                :data-testid="'cardtype-items-' + i"
              >
                <el-option v-for="n in itemNames" :key="n" :label="n" :value="n" />
              </el-select>
              <span>×</span>
              <el-input-number v-model="e.times" :min="1" :max="999" size="small" :data-testid="'cardtype-times-' + i" />
              <span>次</span>
              <el-button link type="danger" :disabled="form.entries.length === 1" @click="form.entries.splice(i, 1)"
                >删除</el-button
              >
            </div>
          </div>
          <el-button link type="primary" @click="form.entries.push({ items: [], refKeys: [], times: 1 })"
            >+ 加一个次数池（套餐卡）</el-button
          >
        </div>
      </el-form-item>
      <el-form-item label="有效天数" required><el-input-number v-model="form.validDays" :min="1" :max="3650" /></el-form-item>
      <el-form-item label="售价（元）" required>
        <el-input v-model="priceYuan" style="width: 140px" data-testid="cardtype-price" />
        <el-select v-model="form.currency" class="ml-8px" style="width: 90px">
          <el-option v-for="c in ['CNY', 'HKD', 'THB', 'SGD', 'MYR', 'USD']" :key="c" :label="c" :value="c" />
        </el-select>
      </el-form-item>
      <el-form-item label="适用门店">
        <el-select v-model="form.storeIds" multiple clearable placeholder="不选 = 全品牌通用" style="width: 360px">
          <el-option v-for="s in moozuStore.stores" :key="s.id" :label="s.name" :value="String(s.id)" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">在售</el-radio>
          <el-radio :value="1">停售</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="cardtype-save" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref } from 'vue'
import * as MemberApi from '@/api/moozu/member'
import type { CardItemRef, CardTypeVO } from '@/api/moozu/member'
import * as ClockApi from '@/api/moozu/clock'
import * as ServiceApi from '@/api/moozu/service'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { FormError, fmtMoney, money, parseJson, runSafe, sameId } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'MemberCardType' })

const moozuStore = useMoozuStore()
const loading = ref(false)
const saving = ref(false)
const list = ref<CardTypeVO[]>([])
const itemNames = ref<string[]>([])
/** 可按编号登记的适用项：服务项目（CLOCK_ITEM）、包房服务商品（SVC_PRODUCT）；键 = 类型:编号 */
const refOptions = ref<CardItemRef[]>([])
const refKey = (r: { refType: string; refId: any }) => `${r.refType}:${r.refId}`
const refLabel = (r: CardItemRef) => [r.code, r.name].filter(Boolean).join(' ') || refKey(r)
const refGroups = computed(() => {
  const group = (t: string) =>
    refOptions.value.filter((r) => r.refType === t).map((r) => ({ key: refKey(r), label: refLabel(r) }))
  return [
    { label: '服务项目（钟房）', options: group('CLOCK_ITEM') },
    { label: '商品（包房服务）', options: group('SVC_PRODUCT') }
  ].filter((g) => g.options.length)
})
const formVisible = ref(false)
const editing = ref(false)
const priceYuan = ref('')
const newForm = () => ({
  code: '',
  name: '',
  entries: [{ items: [] as string[], refKeys: [] as string[], times: 10 }],
  validDays: 365,
  price: 0,
  currency: 'CNY',
  storeIds: [] as string[],
  status: 0
})
const form = ref(newForm())

const entriesOf = (row: CardTypeVO) =>
  parseJson<{ items?: string[]; refs?: CardItemRef[]; times: number }[]>(row.entries, [])
const entryLabel = (e: { items?: string[]; refs?: CardItemRef[] }) =>
  [...(e.refs || []).map((r) => '[' + refLabel(r) + ']'), ...(e.items || [])].join(' / ')
const storeNames = (v: any) => {
  const ids = parseJson<any[]>(v, [])
  if (!ids.length) return '全品牌'
  return ids.map((id) => moozuStore.stores.find((s) => sameId(s.id, id))?.name || id).join('、')
}

const load = async () => {
  loading.value = true
  try {
    list.value = await MemberApi.getCardTypeList()
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

/** 次数池候选：服务项目、商品（没有钟房 / 包房服务权限时只能手工输入名称） */
const loadItemNames = async () => {
  const [items, products] = await Promise.all([
    ClockApi.getItemList().catch(() => []),
    ServiceApi.listSvcProducts().catch(() => [])
  ])
  itemNames.value = [...items.map((i) => i.name), ...products.map((p) => p.product.name)]
  refOptions.value = [
    ...items.map((i) => ({ refType: 'CLOCK_ITEM', refId: String(i.id), code: i.code, name: i.name })),
    ...products.map((p) => ({
      refType: 'SVC_PRODUCT',
      refId: String(p.product.id),
      code: p.product.code,
      name: p.product.name
    }))
  ]
}

/** 已登记但候选里没有的适用项（商品 / 项目已删除）：补进候选，保证编辑时能显示和保留 */
const keepStoredRefs = (refs: CardItemRef[]) => {
  for (const r of refs) {
    if (!refOptions.value.some((o) => refKey(o) === refKey(r))) {
      refOptions.value.push({ ...r, refId: String(r.refId) })
    }
  }
}

const openForm = (row?: CardTypeVO) => {
  editing.value = !!row
  if (row) {
    form.value = {
      code: row.code,
      name: row.name,
      entries: parseJson<any[]>(row.entries, []).map((e) => {
        keepStoredRefs(e.refs || [])
        return { items: [...(e.items || [])], refKeys: (e.refs || []).map(refKey), times: e.times }
      }),
      validDays: row.validDays,
      price: row.price,
      currency: row.currency,
      storeIds: parseJson<any[]>(row.storeIds, []).map(String),
      status: row.status ?? 0
    }
    priceYuan.value = String(row.price / 100)
  } else {
    form.value = newForm()
    priceYuan.value = ''
  }
  formVisible.value = true
}

const save = async () => {
  saving.value = true
  const ok = await runSafe(async () => {
    const f = form.value
    if (!f.code.trim() || !f.name.trim()) throw new FormError('编码和名称必填')
    if (f.entries.some((e) => e.items.length === 0 && e.refKeys.length === 0))
      throw new FormError('每个次数池至少选一个商品 / 服务项目，或填一个名称')
    const entries = f.entries.map((e) => ({
      items: e.items,
      refs: e.refKeys
        .map((k) => refOptions.value.find((o) => refKey(o) === k))
        .filter((r): r is CardItemRef => !!r)
        .map((r) => ({ refType: r.refType, refId: r.refId, code: r.code, name: r.name })),
      times: e.times
    }))
    return MemberApi.saveCardType({
      ...f,
      entries,
      code: f.code.trim(),
      price: money(priceYuan.value, '售价')
    })
  }, '已保存')
  saving.value = false
  if (ok) {
    formVisible.value = false
    await load()
  }
}

onMounted(async () => {
  await Promise.all([load(), loadItemNames(), moozuStore.load().catch(() => undefined)])
})
</script>

<style scoped>
.moozu-pool {
  padding: 6px 8px;
  border: 1px dashed var(--el-border-color);
  border-radius: 4px;
}
</style>
