<template>
  <ContentWrap>
    <div class="flex items-center mb-12px gap-8px">
      <span class="font-bold">服务项目</span>
      <span class="text-12px text-gray-500">品牌统一维护；下钟按项目价 ×（1 + 已确认加钟）写账单，按提成规则算提成</span>
      <el-button class="ml-auto" type="primary" v-hasPermi="['clock:item:save']" data-testid="item-add" @click="openForm()">
        新增项目
      </el-button>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="item-table">
      <el-table-column label="编码" prop="code" width="110" />
      <el-table-column label="名称" prop="name" min-width="150" />
      <el-table-column label="类别" width="100">
        <template #default="{ row }">{{ CATEGORIES[row.category] || row.category }}</template>
      </el-table-column>
      <el-table-column label="时长" width="90">
        <template #default="{ row }">{{ row.durationMinutes }} 分钟</template>
      </el-table-column>
      <el-table-column label="价格" width="110">
        <template #default="{ row }">{{ fmtMoney(row.price, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="提成规则" prop="commissionRuleId" min-width="140" />
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.status === 0 ? 'success' : 'info'">{{ row.status === 0 ? '启用' : '停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="排序" prop="sort" width="70" />
      <el-table-column label="操作" width="80">
        <template #default="{ row }">
          <el-button link type="primary" v-hasPermi="['clock:item:save']" @click="openForm(row)">修改</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="formVisible" :title="form.id ? '修改项目' : '新增项目'" width="500px">
    <el-form :model="form" label-width="90px">
      <el-form-item label="编码" required><el-input v-model="form.code" maxlength="32" data-testid="item-code" /></el-form-item>
      <el-form-item label="名称" required><el-input v-model="form.name" maxlength="64" data-testid="item-name" /></el-form-item>
      <el-form-item label="类别" required>
        <el-select v-model="form.category" filterable allow-create data-testid="item-category">
          <el-option v-for="(l, v) in CATEGORIES" :key="v" :label="l" :value="v" />
        </el-select>
      </el-form-item>
      <el-form-item label="时长（分）" required>
        <el-input-number v-model="form.durationMinutes" :min="1" :max="1440" data-testid="item-duration" />
      </el-form-item>
      <el-form-item label="价格（元）" required>
        <el-input v-model="priceYuan" style="width: 140px" data-testid="item-price" />
        <el-select v-model="form.currency" class="ml-8px" style="width: 90px">
          <el-option v-for="c in ['CNY', 'HKD', 'THB', 'SGD', 'MYR', 'USD']" :key="c" :label="c" :value="c" />
        </el-select>
      </el-form-item>
      <el-form-item label="提成规则">
        <el-input v-model="form.commissionRuleId" placeholder="规则编号（COMMISSION 规则），空则不算提成" />
      </el-form-item>
      <el-form-item label="排序"><el-input-number v-model="form.sort" :min="0" /></el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="item-save" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue'
import * as ClockApi from '@/api/moozu/clock'
import type { ServiceItemVO } from '@/api/moozu/clock'
import { FormError, fmtMoney, money, runSafe } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'ClockItem' })

const CATEGORIES: Record<string, string> = { FOOT: '足疗', MASSAGE: '按摩', EAR: '采耳', SPA: '水疗', OTHER: '其他' }

const loading = ref(false)
const saving = ref(false)
const list = ref<ServiceItemVO[]>([])
const formVisible = ref(false)
const form = ref<ServiceItemVO>({ code: '', name: '', category: 'FOOT', durationMinutes: 60, price: 0, currency: 'CNY', status: 0, sort: 0 })
const priceYuan = ref('')

const load = async () => {
  loading.value = true
  try {
    list.value = await ClockApi.getItemList()
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

const openForm = (row?: ServiceItemVO) => {
  form.value = row
    ? { ...row }
    : { code: '', name: '', category: 'FOOT', durationMinutes: 60, price: 0, currency: 'CNY', status: 0, sort: 0 }
  priceYuan.value = row ? String(row.price / 100) : ''
  formVisible.value = true
}

const save = async () => {
  saving.value = true
  const ok = await runSafe(async () => {
    if (!form.value.code.trim() || !form.value.name.trim()) throw new FormError('编码和名称必填')
    return ClockApi.saveItem({
      ...form.value,
      price: money(priceYuan.value, '价格'),
      commissionRuleId: form.value.commissionRuleId || undefined
    })
  }, '已保存')
  saving.value = false
  if (ok !== undefined) {
    formVisible.value = false
    await load()
  }
}

onMounted(load)
</script>
