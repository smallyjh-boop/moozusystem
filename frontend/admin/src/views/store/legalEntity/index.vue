<template>
  <ContentWrap>
    <div class="flex items-center mb-12px">
      <span class="font-bold">经营主体</span>
      <span class="ml-8px text-12px text-gray-500">
        门店开在经营主体名下；收款子商户号、发票抬头跟主体走。有门店在用的主体不能删除，只能停用（停用后不能再开新店）
      </span>
      <el-button
        class="ml-auto"
        type="primary"
        v-hasPermi="['store:legal-entity:create']"
        data-testid="entity-add"
        @click="openForm()"
      >
        新增主体
      </el-button>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="entity-table">
      <el-table-column label="名称" prop="name" min-width="200" />
      <el-table-column label="类型" width="120">
        <template #default="{ row }">{{ ENTITY_TYPES[row.entityType] || row.entityType }}</template>
      </el-table-column>
      <el-table-column label="统一社会信用代码" prop="creditCode" min-width="180" />
      <el-table-column label="国家" prop="countryCode" width="80" />
      <el-table-column label="收款商户号" prop="merchantNo" min-width="140" />
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag :type="row.status === 0 || row.status == null ? 'success' : 'info'" size="small">
            {{ row.status === 0 || row.status == null ? '正常' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="170">
        <template #default="{ row }">
          <el-button link type="primary" v-hasPermi="['store:legal-entity:update']" @click="openForm(row)">
            修改
          </el-button>
          <el-button
            link
            :type="row.status === 1 ? 'success' : 'warning'"
            v-hasPermi="['store:legal-entity:update']"
            data-testid="entity-toggle"
            @click="toggleStatus(row)"
          >
            {{ row.status === 1 ? '启用' : '停用' }}
          </el-button>
          <el-button link type="danger" v-hasPermi="['store:legal-entity:delete']" data-testid="entity-delete" @click="remove(row)">
            删除
          </el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="formVisible" :title="form.id ? '修改主体' : '新增主体'" width="520px">
    <el-form :model="form" label-width="120px">
      <el-form-item label="名称" required>
        <el-input v-model="form.name" data-testid="entity-name" />
      </el-form-item>
      <el-form-item label="类型" required>
        <el-radio-group v-model="form.entityType">
          <el-radio v-for="(l, v) in ENTITY_TYPES" :key="v" :value="Number(v)">{{ l }}</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="信用代码">
        <el-input v-model="form.creditCode" />
      </el-form-item>
      <el-form-item label="国家代码">
        <el-input v-model="form.countryCode" placeholder="ISO 两位大写，如 CN / TH" maxlength="2" />
      </el-form-item>
      <el-form-item label="收款商户号">
        <el-input v-model="form.merchantNo" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="entity-save" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import * as StoreApi from '@/api/moozu/storeBase'
import type { LegalEntityVO } from '@/api/moozu/storeBase'
import { FormError, runSafe } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'StoreLegalEntity' })

const ENTITY_TYPES: Record<number, string> = { 1: '企业', 2: '个体工商户' }

const loading = ref(false)
const list = ref<LegalEntityVO[]>([])
const formVisible = ref(false)
const saving = ref(false)
const form = ref<LegalEntityVO>({ name: '', entityType: 1, countryCode: 'CN' })

const load = async () => {
  loading.value = true
  try {
    list.value = await StoreApi.getLegalEntityList()
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

const openForm = (row?: LegalEntityVO) => {
  form.value = row ? { ...row } : { name: '', entityType: 1, countryCode: 'CN' }
  formVisible.value = true
}

const save = async () => {
  saving.value = true
  const ok = await runSafe(async () => {
    if (!form.value.name.trim()) throw new FormError('请填写主体名称')
    return StoreApi.saveLegalEntity({ ...form.value, countryCode: form.value.countryCode || 'CN' })
  }, '已保存')
  saving.value = false
  if (ok !== undefined) {
    formVisible.value = false
    await load()
  }
}

const toggleStatus = async (row: LegalEntityVO) => {
  const status = row.status === 1 ? 0 : 1
  const ok = await runSafe(async () => {
    if (status === 1) {
      await ElMessageBox.confirm(`停用「${row.name}」？停用后不能再用它开新店，已有门店照常营业`, '确认')
    }
    return StoreApi.updateLegalEntityStatus(row.id!, status)
  }, status === 1 ? '已停用' : '已启用')
  if (ok !== undefined) await load()
}

const remove = async (row: LegalEntityVO) => {
  const ok = await runSafe(async () => {
    await ElMessageBox.confirm(`删除「${row.name}」？有门店在用时不能删除，只能停用`, '确认')
    return StoreApi.deleteLegalEntity(row.id!)
  }, '已删除')
  if (ok !== undefined) await load()
}

onMounted(load)
</script>
