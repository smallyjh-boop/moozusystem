<template>
  <ContentWrap>
    <el-tabs v-model="tab">
      <!-- 品牌菜单：分类、商品、规格 -->
      <el-tab-pane label="品牌商品" name="brand">
        <el-row :gutter="12">
          <el-col :span="6">
            <div class="flex items-center justify-between mb-8px">
              <span class="font-bold">分类</span>
              <el-button link type="primary" data-testid="category-add" @click="openCategory()"
                >新增</el-button
              >
            </div>
            <div
              v-for="c in categories"
              :key="c.id"
              class="cat"
              :class="{ active: String(c.id) === categoryFilter }"
              @click="categoryFilter = String(c.id) === categoryFilter ? '' : String(c.id)"
            >
              <span>{{ c.name }}</span>
              <el-tag v-if="c.status !== 0" size="small" type="info">停用</el-tag>
              <el-button link size="small" class="ml-auto" @click.stop="openCategory(c)"
                >编辑</el-button
              >
            </div>
          </el-col>
          <el-col :span="18">
            <div class="flex items-center justify-between mb-8px">
              <span class="font-bold">商品</span>
              <el-button
                type="primary"
                :disabled="!categories.length"
                data-testid="product-add"
                @click="openProduct()"
              >
                新增商品
              </el-button>
            </div>
            <el-table :data="filteredProducts" size="small" data-testid="product-table">
              <el-table-column label="编码" prop="product.code" width="100" />
              <el-table-column label="名称" prop="product.name" min-width="120" />
              <el-table-column label="分类" width="100">
                <template #default="{ row }">{{ categoryName(row.product.categoryId) }}</template>
              </el-table-column>
              <el-table-column label="出品档口" width="90">
                <template #default="{ row }">{{
                  STATIONS[row.product.station] || row.product.station
                }}</template>
              </el-table-column>
              <el-table-column label="规格与价格" min-width="220">
                <template #default="{ row }">
                  <el-tag
                    v-for="k in row.skus"
                    :key="k.id"
                    size="small"
                    class="mr-4px"
                    :type="k.status === 0 ? 'primary' : 'info'"
                  >
                    {{ k.specName }} {{ fmtMoney(k.price, k.currency) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="70">
                <template #default="{ row }">{{
                  row.product.status === 0 ? '启用' : '停用'
                }}</template>
              </el-table-column>
              <el-table-column label="操作" width="70">
                <template #default="{ row }">
                  <el-button link type="primary" @click="openProduct(row)">编辑</el-button>
                </template>
              </el-table-column>
            </el-table>
          </el-col>
        </el-row>
      </el-tab-pane>

      <!-- 门店菜单：上下架、售罄、门店价 -->
      <el-tab-pane label="本店上架与价格" name="store">
        <el-empty v-if="!storeId" description="请先在顶栏选择门店" />
        <template v-else>
          <el-text type="info"
            >门店只存差异：没设置 =
            上架、用品牌价。下架后顾客与员工点单都看不到；售罄可点但会被拒绝。</el-text
          >
          <el-table :data="storeRows" size="small" class="mt-8px" data-testid="store-menu-table">
            <el-table-column label="分类" prop="categoryName" width="110" />
            <el-table-column label="商品" min-width="140">
              <template #default="{ row }">{{ row.productName }} · {{ row.specName }}</template>
            </el-table-column>
            <el-table-column label="品牌价" width="100">
              <template #default="{ row }">{{ fmtMoney(row.brandPrice, row.currency) }}</template>
            </el-table-column>
            <el-table-column label="本店价" width="100">
              <template #default="{ row }">
                <span
                  :class="{
                    'text-orange-500 font-bold': row.onShelf && row.price !== row.brandPrice
                  }"
                >
                  {{ row.onShelf ? fmtMoney(row.price, row.currency) : '-' }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="110">
              <template #default="{ row }">
                <el-tag v-if="!row.onShelf" size="small" type="info">已下架</el-tag>
                <el-tag v-else-if="row.soldOut" size="small" type="danger">售罄</el-tag>
                <el-tag v-else size="small" type="success">在售</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="260">
              <template #default="{ row }">
                <el-button
                  link
                  :type="row.onShelf ? 'danger' : 'success'"
                  :data-testid="'shelf-' + row.skuId"
                  @click="setSku(row, { onShelf: !row.onShelf })"
                >
                  {{ row.onShelf ? '下架' : '上架' }}
                </el-button>
                <el-button
                  v-if="row.onShelf"
                  link
                  type="warning"
                  @click="setSku(row, { soldOut: !row.soldOut })"
                >
                  {{ row.soldOut ? '恢复供应' : '售罄' }}
                </el-button>
                <el-button v-if="row.onShelf" link type="primary" @click="setPrice(row)"
                  >门店价</el-button
                >
                <el-button
                  v-if="row.onShelf && row.price !== row.brandPrice"
                  link
                  @click="setSku(row, { clearPrice: true })"
                >
                  恢复品牌价
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </template>
      </el-tab-pane>
    </el-tabs>
  </ContentWrap>

  <el-dialog v-model="cat.visible" title="分类" width="400px">
    <el-form label-width="70px" @submit.prevent>
      <el-form-item label="名称">
        <el-input v-model="cat.name" data-testid="category-name" />
      </el-form-item>
      <el-form-item label="排序">
        <el-input-number v-model="cat.sort" :min="0" />
      </el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="cat.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="cat.visible = false">取消</el-button>
      <el-button type="primary" data-testid="category-save" @click="saveCategory">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="prod.visible" title="商品" width="640px">
    <el-form label-width="80px" @submit.prevent>
      <el-row>
        <el-col :span="12">
          <el-form-item label="分类">
            <el-select v-model="prod.categoryId">
              <el-option
                v-for="c in categories"
                :key="c.id"
                :value="String(c.id)"
                :label="c.name"
              />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="编码">
            <el-input v-model="prod.code" data-testid="product-code" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="名称">
            <el-input v-model="prod.name" data-testid="product-name" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="单位">
            <el-input v-model="prod.unit" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="出品档口">
            <el-select v-model="prod.station">
              <el-option v-for="(v, k) in STATIONS" :key="k" :value="k" :label="v" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="状态">
            <el-radio-group v-model="prod.status">
              <el-radio :value="0">启用</el-radio>
              <el-radio :value="1">停用</el-radio>
            </el-radio-group>
          </el-form-item>
        </el-col>
      </el-row>
      <el-form-item label="说明">
        <el-input v-model="prod.description" />
      </el-form-item>
      <el-form-item label="规格">
        <div class="w-full">
          <div v-for="(sp, i) in prod.specs" :key="i" class="flex gap-6px mb-6px items-center">
            <el-input
              v-model="sp.specName"
              placeholder="规格名（如 标准 / 打）"
              style="width: 160px"
              :data-testid="'spec-name-' + i"
            />
            <el-input
              v-model="sp.price"
              placeholder="价格（元）"
              style="width: 110px"
              :data-testid="'spec-price-' + i"
            />
            <el-switch v-model="sp.enabled" active-text="启用" />
            <el-button link type="danger" @click="prod.specs.splice(i, 1)">删除</el-button>
          </div>
          <el-button
            size="small"
            @click="prod.specs.push({ specName: '', price: '', enabled: true })"
            >加规格</el-button
          >
          <div class="text-12px text-gray-500"
            >按规格名对齐：已有的更新价格 / 状态，删掉的会停用</div
          >
        </div>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="prod.visible = false">取消</el-button>
      <el-button type="primary" data-testid="product-save" @click="saveProduct">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as SvcApi from '@/api/moozu/service'
import type { SvcCategoryVO, SvcProductViewVO, MenuCategoryVO } from '@/api/moozu/service'
import { fmtMoney, toMinorUnits } from '@/views/moozu/common'
import { useStorePage } from '@/views/moozu/backoffice/useStorePage'

defineOptions({ name: 'SvcMenu' })

const STATIONS: Record<string, string> = { BAR: '吧台', KITCHEN: '厨房', NONE: '无需出品' }

const tab = ref('brand')
const categories = ref<SvcCategoryVO[]>([])
const products = ref<SvcProductViewVO[]>([])
const storeMenu = ref<MenuCategoryVO[]>([])
const categoryFilter = ref('')

const categoryName = (id: string) =>
  categories.value.find((c) => String(c.id) === String(id))?.name || id
const filteredProducts = computed(() =>
  categoryFilter.value
    ? products.value.filter((p) => String(p.product.categoryId) === categoryFilter.value)
    : products.value
)

/** 本店视图：品牌启用的全部规格，在门店可售菜单里出现 = 上架 */
const storeRows = computed(() => {
  const sellable = new Map<string, any>()
  for (const c of storeMenu.value) for (const i of c.items) sellable.set(String(i.skuId), i)
  const rows: any[] = []
  for (const p of products.value) {
    if (p.product.status !== 0) continue
    for (const k of p.skus) {
      if (k.status !== 0) continue
      const s = sellable.get(String(k.id))
      rows.push({
        skuId: String(k.id),
        categoryName: categoryName(p.product.categoryId),
        productName: p.product.name,
        specName: k.specName,
        brandPrice: k.price,
        price: s ? s.price : k.price,
        currency: k.currency,
        onShelf: !!s,
        soldOut: s ? s.soldOut : false
      })
    }
  }
  return rows
})

const { storeId, reload } = useStorePage(async () => {
  storeMenu.value = await SvcApi.getStoreMenu()
})

const loadBrand = async () => {
  const [c, p] = await Promise.all([SvcApi.listSvcCategories(), SvcApi.listSvcProducts()])
  categories.value = c
  products.value = p
}
loadBrand()

// ==================== 分类 ====================
const cat = reactive({
  visible: false,
  id: undefined as string | undefined,
  name: '',
  sort: 0,
  status: 0
})
const openCategory = (c?: SvcCategoryVO) =>
  Object.assign(cat, {
    visible: true,
    id: c?.id,
    name: c?.name || '',
    sort: c?.sort ?? 0,
    status: c?.status ?? 0
  })
const saveCategory = async () => {
  if (!cat.name.trim()) return ElMessage.error('请填写名称')
  await SvcApi.saveSvcCategory({
    id: cat.id,
    name: cat.name.trim(),
    sort: cat.sort,
    status: cat.status
  })
  cat.visible = false
  ElMessage.success('已保存')
  await loadBrand()
}

// ==================== 商品 ====================
const prod = reactive({
  visible: false,
  id: undefined as string | undefined,
  categoryId: '',
  code: '',
  name: '',
  unit: '份',
  station: 'BAR',
  description: '',
  status: 0,
  specs: [] as { specName: string; price: string; enabled: boolean }[]
})

const openProduct = (p?: SvcProductViewVO) => {
  Object.assign(prod, {
    visible: true,
    id: p?.product.id,
    categoryId: p
      ? String(p.product.categoryId)
      : categoryFilter.value || String(categories.value[0]?.id || ''),
    code: p?.product.code || '',
    name: p?.product.name || '',
    unit: p?.product.unit || '份',
    station: p?.product.station || 'BAR',
    description: p?.product.description || '',
    status: p?.product.status ?? 0,
    specs: p
      ? p.skus.map((k) => ({
          specName: k.specName,
          price: fmtMoney(k.price, 'X').replace('X ', ''),
          enabled: k.status === 0
        }))
      : [{ specName: '标准', price: '', enabled: true }]
  })
}

const saveProduct = async () => {
  if (!prod.code.trim() || !prod.name.trim()) return ElMessage.error('请填写编码和名称')
  if (!prod.specs.length) return ElMessage.error('至少一个规格')
  let specs: SvcApi.SvcSpecInput[]
  try {
    specs = prod.specs.map((s, i) => {
      if (!s.specName.trim()) throw new Error('规格名不能为空')
      return {
        specName: s.specName.trim(),
        price: toMinorUnits(s.price),
        sort: i,
        status: s.enabled ? 0 : 1
      }
    })
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  await SvcApi.saveSvcProduct({
    id: prod.id,
    categoryId: prod.categoryId,
    code: prod.code.trim(),
    name: prod.name.trim(),
    unit: prod.unit,
    station: prod.station,
    description: prod.description || undefined,
    sort: 0,
    status: prod.status,
    currency: 'CNY',
    specs
  })
  prod.visible = false
  ElMessage.success('已保存')
  await loadBrand()
  await reload()
}

// ==================== 门店设置 ====================
const setSku = async (
  row: any,
  change: { onShelf?: boolean; soldOut?: boolean; clearPrice?: boolean }
) => {
  await SvcApi.setStoreSku({ skuId: row.skuId, ...change })
  ElMessage.success('已更新')
  await reload()
}

const setPrice = async (row: any) => {
  const { value } = await ElMessageBox.prompt(
    `品牌价 ${fmtMoney(row.brandPrice)}，本店价（元）`,
    row.productName,
    {
      inputValue: fmtMoney(row.price, 'X').replace('X ', '')
    }
  )
  let v: number
  try {
    v = toMinorUnits(value)
  } catch (e: any) {
    return ElMessage.error(e.message)
  }
  await SvcApi.setStoreSku({ skuId: row.skuId, priceOverride: v })
  ElMessage.success('已设置门店价')
  await reload()
}
</script>

<style scoped>
.cat {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  margin-bottom: 4px;
  cursor: pointer;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}

.cat.active {
  background: var(--el-color-primary-light-9);
  border-color: var(--el-color-primary);
}
</style>
