<template>
  <ContentWrap>
    <div class="flex flex-wrap items-center gap-8px mb-12px">
      <span class="font-bold">配置项</span>
      <span class="text-12px text-gray-500">
        生效值 = 门店覆盖值 → 品牌值 → 平台默认值；
        {{ storeId ? '当前门店：' + (moozuStore.currentStore?.name || storeId) : '未选门店，只显示品牌层' }}
      </span>
      <el-input v-model="keyword" clearable placeholder="按键名 / 说明筛选" class="ml-auto" style="width: 220px" />
      <el-select v-model="owner" clearable placeholder="全部模块" style="width: 130px">
        <el-option v-for="o in owners" :key="o" :label="o" :value="o" />
      </el-select>
    </div>
    <el-table v-loading="loading" :data="shown" row-key="key" data-testid="config-table">
      <el-table-column label="配置项" min-width="230">
        <template #default="{ row }">
          <div class="font-mono text-13px">{{ row.key }}</div>
          <div class="text-12px text-gray-500">{{ row.description }}</div>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="150">
        <template #default="{ row }">
          {{ row.type }}
          <div v-if="row.enumValues?.length" class="text-12px text-gray-500">{{ row.enumValues.join(' / ') }}</div>
          <div v-else-if="row.min != null || row.max != null" class="text-12px text-gray-500">
            {{ row.min ?? '-∞' }} ~ {{ row.max ?? '∞' }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="默认值" prop="defaultValue" width="140" />
      <el-table-column label="品牌值" width="140">
        <template #default="{ row }">
          <span v-if="row.brandValue != null" class="text-primary">{{ row.brandValue }}</span>
          <span v-else class="text-gray-400">未设置</span>
        </template>
      </el-table-column>
      <el-table-column label="门店值" width="140">
        <template #default="{ row }">
          <span v-if="!row.overridableAt.includes('STORE')" class="text-gray-400">不可门店覆盖</span>
          <span v-else-if="row.storeValue != null" class="text-warning">{{ row.storeValue }}</span>
          <span v-else class="text-gray-400">未覆盖</span>
        </template>
      </el-table-column>
      <el-table-column label="生效值" width="160">
        <template #default="{ row }">
          <span class="font-bold">{{ row.effectiveValue }}</span>
          <el-tag size="small" class="ml-4px" :type="SOURCE_TAG[row.source]?.type">{{ SOURCE_TAG[row.source]?.label || row.source }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" :data-testid="'config-edit-' + row.key" @click="openEdit(row)">修改</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="editVisible" :title="'修改 ' + (editing?.key || '')" width="520px">
    <template v-if="editing">
      <div class="text-13px text-gray-500 mb-12px">{{ editing.description }}（默认 {{ editing.defaultValue }}）</div>
      <el-form label-width="80px">
        <el-form-item label="层级">
          <el-radio-group v-model="level" data-testid="config-level">
            <el-radio value="BRAND" :disabled="!editing.overridableAt.includes('BRAND')">品牌（所有门店）</el-radio>
            <el-radio value="STORE" :disabled="!storeId || !editing.overridableAt.includes('STORE')">当前门店</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="值">
          <el-select v-if="editing.enumValues?.length" v-model="value" data-testid="config-value">
            <el-option v-for="e in editing.enumValues" :key="e" :label="e" :value="e" />
          </el-select>
          <el-switch
            v-else-if="editing.type === 'BOOL'"
            v-model="value"
            active-value="true"
            inactive-value="false"
            data-testid="config-value"
          />
          <el-input v-else v-model="value" data-testid="config-value" />
        </el-form-item>
        <el-form-item label="当前">
          <span class="text-13px">
            品牌 {{ editing.brandValue ?? '未设置' }}
            <template v-if="editing.overridableAt.includes('STORE')"> · 门店 {{ editing.storeValue ?? '未覆盖' }}</template>
          </span>
        </el-form-item>
      </el-form>
    </template>
    <template #footer>
      <el-button
        v-if="editing && (level === 'BRAND' ? editing.brandValue != null : editing.storeValue != null)"
        type="danger"
        plain
        @click="removeOverride"
      >
        删除本层设置（回落上一层）
      </el-button>
      <el-button @click="editVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="config-save" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { computed, onMounted, ref, watch } from 'vue'
import * as StoreApi from '@/api/moozu/storeBase'
import type { ConfigItemVO } from '@/api/moozu/storeBase'
import { useMoozuStore } from '@/store/modules/moozuStore'
import { runSafe } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'StoreConfig' })

const SOURCE_TAG: Record<string, { label: string; type: 'info' | 'primary' | 'warning' }> = {
  PLATFORM: { label: '默认', type: 'info' },
  BRAND: { label: '品牌', type: 'primary' },
  STORE: { label: '门店', type: 'warning' }
}

const moozuStore = useMoozuStore()
const storeId = computed(() => moozuStore.currentStoreId)
const loading = ref(false)
const saving = ref(false)
const list = ref<ConfigItemVO[]>([])
const keyword = ref('')
const owner = ref<string>()
const owners = computed(() => [...new Set(list.value.map((i) => i.owner).filter(Boolean))])
const shown = computed(() =>
  list.value.filter(
    (i) =>
      (!owner.value || i.owner === owner.value) &&
      (!keyword.value || i.key.includes(keyword.value) || (i.description || '').includes(keyword.value))
  )
)

const load = async () => {
  loading.value = true
  try {
    list.value = await StoreApi.getConfigList()
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

const editVisible = ref(false)
const editing = ref<ConfigItemVO>()
const level = ref<'BRAND' | 'STORE'>('BRAND')
const value = ref('')
const openEdit = (row: ConfigItemVO) => {
  editing.value = row
  level.value = storeId.value && row.overridableAt.includes('STORE') && !row.overridableAt.includes('BRAND') ? 'STORE' : 'BRAND'
  if (!row.overridableAt.includes('BRAND') && !storeId.value) level.value = 'BRAND'
  editVisible.value = true
}
watch([level, editing], () => {
  const row = editing.value
  if (!row) return
  value.value = (level.value === 'STORE' ? row.storeValue : row.brandValue) ?? row.effectiveValue
})

const save = async () => {
  if (!editing.value) return
  saving.value = true
  const ok = await runSafe(
    () => StoreApi.setConfig({ key: editing.value!.key, level: level.value, value: String(value.value) }),
    '已保存'
  )
  saving.value = false
  if (ok !== undefined) {
    editVisible.value = false
    await load()
  }
}
const removeOverride = async () => {
  if (!editing.value) return
  const ok = await runSafe(() => StoreApi.deleteConfig(editing.value!.key, level.value), '已删除，回落到上一层')
  if (ok !== undefined) {
    editVisible.value = false
    await load()
  }
}

onMounted(load)
</script>
