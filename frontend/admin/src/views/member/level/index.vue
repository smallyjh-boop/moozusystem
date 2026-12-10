<template>
  <ContentWrap>
    <div class="flex items-center gap-8px mb-12px">
      <span class="font-bold">会员等级</span>
      <span class="text-12px text-gray-500">累计消费达到门槛自动升级；折扣经房费规则的 discountBps 表达式生效</span>
      <el-button class="ml-auto" @click="showExpression">折扣表达式</el-button>
      <el-button type="primary" v-hasPermi="['member:level:update']" data-testid="level-add" @click="openForm()">新增等级</el-button>
    </div>
    <el-table v-loading="loading" :data="list" data-testid="level-table">
      <el-table-column label="排序" prop="levelRank" width="70" />
      <el-table-column label="编码" prop="levelCode" width="120" />
      <el-table-column label="名称" prop="name" min-width="120" />
      <el-table-column label="升级门槛（累计消费）" width="170">
        <template #default="{ row }">{{ fmtMoney(row.thresholdSpend, row.currency) }}</template>
      </el-table-column>
      <el-table-column label="折扣" width="110">
        <template #default="{ row }">{{ row.discountBps >= 10000 ? '不打折' : row.discountBps / 1000 + ' 折' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="row.status === 0 || row.status == null ? 'success' : 'info'">
            {{ row.status === 0 || row.status == null ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="80">
        <template #default="{ row }">
          <el-button link type="primary" v-hasPermi="['member:level:update']" @click="openForm(row)">修改</el-button>
        </template>
      </el-table-column>
    </el-table>
  </ContentWrap>

  <el-dialog v-model="formVisible" :title="form.id ? '修改等级' : '新增等级'" width="480px">
    <el-form :model="form" label-width="100px">
      <el-form-item label="编码" required>
        <el-input v-model="form.levelCode" :disabled="!!form.id" placeholder="如 GOLD" maxlength="32" data-testid="level-code" />
      </el-form-item>
      <el-form-item label="名称" required><el-input v-model="form.name" maxlength="64" data-testid="level-name" /></el-form-item>
      <el-form-item label="排序" required>
        <el-input-number v-model="form.levelRank" :min="1" />
        <span class="ml-8px text-12px text-gray-500">数字越大等级越高</span>
      </el-form-item>
      <el-form-item label="门槛（元）" required>
        <el-input v-model="thresholdYuan" style="width: 140px" data-testid="level-threshold" />
        <el-select v-model="form.currency" class="ml-8px" style="width: 90px">
          <el-option v-for="c in ['CNY', 'HKD', 'THB', 'SGD', 'MYR', 'USD']" :key="c" :label="c" :value="c" />
        </el-select>
      </el-form-item>
      <el-form-item label="折扣万分比" required>
        <el-input-number v-model="form.discountBps" :min="1" :max="10000" :step="100" data-testid="level-discount" />
        <span class="ml-8px text-12px text-gray-500">10000 不打折、9000 九折</span>
      </el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="form.status">
          <el-radio :value="0">启用</el-radio>
          <el-radio :value="1">停用</el-radio>
        </el-radio-group>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="formVisible = false">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="level-save" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script lang="ts" setup>
import { onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import * as MemberApi from '@/api/moozu/member'
import type { LevelVO } from '@/api/moozu/member'
import { FormError, fmtMoney, money, runSafe } from '@/views/moozu/adminHelpers'

defineOptions({ name: 'MoozuMemberLevel' })

const loading = ref(false)
const saving = ref(false)
const list = ref<LevelVO[]>([])
const formVisible = ref(false)
const form = ref<LevelVO>({ levelCode: '', name: '', levelRank: 1, thresholdSpend: 0, currency: 'CNY', discountBps: 10000, status: 0 })
const thresholdYuan = ref('0')

const load = async () => {
  loading.value = true
  try {
    list.value = await MemberApi.getLevelList()
  } catch {
    list.value = []
  } finally {
    loading.value = false
  }
}

const openForm = (row?: LevelVO) => {
  form.value = row
    ? { ...row, status: row.status ?? 0 }
    : {
        levelCode: '',
        name: '',
        levelRank: list.value.reduce((m, l) => Math.max(m, l.levelRank), 0) + 1,
        thresholdSpend: 0,
        currency: 'CNY',
        discountBps: 10000,
        status: 0
      }
  thresholdYuan.value = String((form.value.thresholdSpend || 0) / 100)
  formVisible.value = true
}

const save = async () => {
  saving.value = true
  const ok = await runSafe(async () => {
    if (!form.value.levelCode.trim() || !form.value.name.trim()) throw new FormError('编码和名称必填')
    return MemberApi.saveLevel({ ...form.value, levelCode: form.value.levelCode.trim(), thresholdSpend: money(thresholdYuan.value, '门槛') })
  }, '已保存')
  saving.value = false
  if (ok) {
    formVisible.value = false
    await load()
  }
}

const showExpression = async () => {
  const exp = await runSafe(() => MemberApi.getLevelDiscountExpression())
  if (exp !== undefined) {
    await runSafe(() => ElMessageBox.alert(exp || '（无等级）', '发布房费规则时填入 expressions.discountBps'))
  }
}

onMounted(load)
</script>
